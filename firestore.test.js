const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ADMIN_UID = "admin_001";
const ADMIN_EMAIL = "rkantitalukder@gmail.com";
const SECOND_ADMIN_UID = "admin_002";
const SECOND_ADMIN_EMAIL = "sarkershraboni28@gmail.com";
const ALICE_UID = "alice_123";
const ALICE_EMAIL = "alice@example.com";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function adminContext(emailVerified = true, email = ADMIN_EMAIL, uid = ADMIN_UID) {
  return testEnv.authenticatedContext(uid, {
    email,
    email_verified: emailVerified,
  });
}

function makeUnusedLicensePayload(keyCode, overrides = {}) {
  const now = new Date(Date.now() - 1000);
  return {
    keyCode,
    plan: "30D",
    durationDays: 30,
    status: "unused",
    maxDevices: 2,
    boundDeviceIds: [],
    ownerUid: "",
    ownerEmail: "",
    createdByUid: ADMIN_UID,
    expiresAtEpochMs: 0,
    note: "VIP batch",
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("licenses").doc("AUTO-AAAA-1111").get());
  await assertFails(unauthDb.collection("licenses").get());
  await assertFails(
    unauthDb
      .collection("licenses")
      .doc("AUTO-AAAA-1111")
      .set(makeUnusedLicensePayload("AUTO-AAAA-1111"))
  );
});

test("Email spoofing test: unverified admin emails are rejected", async () => {
  const spoofDb1 = adminContext(false, ADMIN_EMAIL, ADMIN_UID).firestore();
  const spoofDb2 = adminContext(false, SECOND_ADMIN_EMAIL, SECOND_ADMIN_UID).firestore();
  await assertFails(
    spoofDb1
      .collection("licenses")
      .doc("AUTO-SPOOF-9999")
      .set(makeUnusedLicensePayload("AUTO-SPOOF-9999"))
  );
  await assertFails(spoofDb1.collection("licenses").get());
  await assertFails(
    spoofDb2
      .collection("licenses")
      .doc("AUTO-SPOOF-8888")
      .set(makeUnusedLicensePayload("AUTO-SPOOF-8888", { createdByUid: SECOND_ADMIN_UID }))
  );
  await assertFails(spoofDb2.collection("licenses").get());
});

test("Verified admins: both authorized emails can create all 6 plans, list, update, and delete license keys", async () => {
  const admDb = adminContext(true, ADMIN_EMAIL, ADMIN_UID).firestore();
  const secondAdmDb = adminContext(true, SECOND_ADMIN_EMAIL, SECOND_ADMIN_UID).firestore();
  const key = "AUTO-ADMN-1234";

  await assertSucceeds(
    admDb.collection("licenses").doc(key).set(makeUnusedLicensePayload(key, { plan: "10M", durationDays: 0 }))
  );
  await assertSucceeds(
    secondAdmDb.collection("licenses").doc("AUTO-ADMN-5678").set(
      makeUnusedLicensePayload("AUTO-ADMN-5678", { plan: "LT", durationDays: 0, createdByUid: SECOND_ADMIN_UID })
    )
  );

  await assertSucceeds(admDb.collection("licenses").get());
  await assertSucceeds(secondAdmDb.collection("licenses").get());

  await assertSucceeds(
    admDb.collection("licenses").doc(key).update({
      status: "revoked",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(admDb.collection("licenses").doc(key).delete());
});

test("Non-admin user cannot mint or delete license keys or inject ghost fields", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: ALICE_EMAIL,
    email_verified: true,
  }).firestore();

  await assertFails(
    aliceDb
      .collection("licenses")
      .doc("AUTO-FAKE-0001")
      .set(makeUnusedLicensePayload("AUTO-FAKE-0001", { createdByUid: ALICE_UID }))
  );

  await assertFails(
    adminContext(true)
      .firestore()
      .collection("licenses")
      .doc("AUTO-GHOST-0001")
      .set({
        ...makeUnusedLicensePayload("AUTO-GHOST-0001"),
        isSuperUser: true,
      })
  );
});

test("License activation, device binding limit, and cross-user isolation", async () => {
  const key = "AUTO-USER-5555";
  const admDb = adminContext(true).firestore();
  await assertSucceeds(
    admDb.collection("licenses").doc(key).set(makeUnusedLicensePayload(key, { maxDevices: 2 }))
  );

  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: ALICE_EMAIL,
    email_verified: true,
  }).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID, {
    email: "bob@example.com",
    email_verified: true,
  }).firestore();

  // Alice reads unused key before activation
  await assertSucceeds(aliceDb.collection("licenses").doc(key).get());

  // Non-existent key read succeeds cleanly with exists=false
  const missingSnap = await assertSucceeds(
    aliceDb.collection("licenses").doc("AUTO-NONE-0000").get()
  );
  if (missingSnap.exists) {
    throw new Error("Expected missing license doc not to exist");
  }

  // Alice activates unused key on device 1
  const futureExpiry = Date.now() + 30 * 24 * 60 * 60 * 1000;
  await assertSucceeds(
    aliceDb.collection("licenses").doc(key).update({
      status: "active",
      ownerUid: ALICE_UID,
      ownerEmail: ALICE_EMAIL,
      boundDeviceIds: ["device_android_1"],
      expiresAtEpochMs: futureExpiry,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob cannot read or hijack Alice's active license
  await assertFails(bobDb.collection("licenses").doc(key).get());
  await assertFails(
    bobDb.collection("licenses").doc(key).update({
      ownerUid: BOB_UID,
      boundDeviceIds: ["device_bob_1"],
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Alice cannot tamper with plan or expiresAtEpochMs after activation
  await assertFails(
    aliceDb.collection("licenses").doc(key).update({
      plan: "LIFETIME",
      expiresAtEpochMs: 0,
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Alice can bind device 2 (within maxDevices = 2)
  await assertSucceeds(
    aliceDb.collection("licenses").doc(key).update({
      boundDeviceIds: ["device_android_1", "device_android_2"],
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Alice cannot bind device 3 (exceeds maxDevices = 2)
  await assertFails(
    aliceDb.collection("licenses").doc(key).update({
      boundDeviceIds: ["device_android_1", "device_android_2", "device_android_3"],
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Filtered query by ownerUid succeeds; unfiltered list fails for non-admin
  await assertSucceeds(
    aliceDb.collection("licenses").where("ownerUid", "==", ALICE_UID).get()
  );
  await assertFails(aliceDb.collection("licenses").get());
});

test("Telegram config: admin writes, signed-in users get, non-admins & unauth cannot write or list", async () => {
  const admDb = adminContext(true).firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: ALICE_EMAIL,
    email_verified: true,
  }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const payload = {
    channelTitle: "AutoTask Official",
    channelUrl: "https://t.me/autotask_official",
    description: "Join for updates and keys.",
    requireJoinBeforeRun: false,
    updatedByUid: ADMIN_UID,
    updatedAt: new Date(Date.now() - 1000),
  };

  await assertFails(unauthDb.collection("app_config").doc("telegram").get());
  await assertFails(aliceDb.collection("app_config").doc("telegram").set({ ...payload, updatedByUid: ALICE_UID }));
  await assertFails(aliceDb.collection("app_config").get());

  await assertSucceeds(admDb.collection("app_config").doc("telegram").set(payload));
  await assertSucceeds(aliceDb.collection("app_config").doc("telegram").get());

  // Reject ghost fields and unverified admin spoofing
  await assertFails(
    admDb.collection("app_config").doc("telegram").set({ ...payload, extraField: "hack" })
  );
  await assertFails(
    adminContext(false).firestore().collection("app_config").doc("telegram").set(payload)
  );
});
