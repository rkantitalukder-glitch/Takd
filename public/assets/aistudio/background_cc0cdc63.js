importScripts("mail.js", "helpers.js");

const WAITS = {
  short: 220,
  medium: 450,
  long: 1800,
  pageLoad: 1500,
  inputSettle: 450,
  stepPause: 500,
  pollElement: 15000,
  longPoll: 20000,
  mailPoll: 30000,
  codeTimeout: 120000,
  cooldownMinMs: 4000,
  cooldownMaxMs: 8000,
  rateLimitBaseCooldownMs: 30000,
  rateLimitMaxCooldownMs: 120000,
  jitterMinMs: 90,
  jitterMaxMs: 260,
  navStaggerMinMs: 1200,
  navStaggerMaxMs: 1800,
  passwordHideWaitMs: 3600,
  sessionWarmupMs: 800,
};

const MAX_STEP_RETRIES = 2;
const MAX_PASSWORD_HIDE_RESETS = 3;

const globalState = {
  isRunning: false,
  taskCount: 0,
  currentStep: "idle",
};

let currentTabId = null;
let currentEmail = "";
let currentEmailToken = "";
let currentAccountPassword = "";
let currentUsername = "";
let currentDob = { month: 6, day: 15, year: 1999 };
let currentPhone2fa = "";
let currentCountryCode = "BD";

const COUNTRY_2FA_CONFIGS = {
  BD: {
    code: "BD",
    name: "Bangladesh",
    dialCode: "+880",
    searchTerm: "Bangladesh",
  },
  US: {
    code: "US",
    name: "United States",
    dialCode: "+1",
    searchTerm: "United States",
  },
  CA: {
    code: "CA",
    name: "Canada",
    dialCode: "+1",
    searchTerm: "Canada",
  },
  JP: {
    code: "JP",
    name: "Japan",
    dialCode: "+81",
    searchTerm: "Japan",
  },
};

function normalizeCountryCode(code) {
  const upper = String(code || "").trim().toUpperCase();
  return COUNTRY_2FA_CONFIGS[upper] ? upper : "BD";
}

async function resolveConfiguredCountry(ctx) {
  try {
    const stored = await chrome.storage.local.get(["selectedCountry"]);
    if (stored && typeof stored.selectedCountry === "string" && stored.selectedCountry.trim()) {
      currentCountryCode = normalizeCountryCode(stored.selectedCountry);
    }
  } catch {}
  const resolved = normalizeCountryCode((ctx && ctx.countryCode) || currentCountryCode);
  currentCountryCode = resolved;
  if (ctx) ctx.countryCode = resolved;
  return resolved;
}

function generatePhoneNumberForCountry(countryCode) {
  const code = normalizeCountryCode(countryCode);
  if (code === "US") {
    const usAreaCodes = [
      "201", "202", "206", "212", "213", "214", "305", "310", "312", "347",
      "404", "415", "469", "512", "617", "646", "702", "713", "718", "818",
      "917", "929",
    ];
    const area = usAreaCodes[randomInt(0, usAreaCodes.length - 1)];
    let exchange = `${randomInt(2, 9)}${randomInt(0, 9)}${randomInt(0, 9)}`;
    if (exchange === "555" || exchange.endsWith("11")) {
      exchange = `${randomInt(2, 9)}${randomInt(2, 8)}${randomInt(2, 9)}`;
    }
    const subscriber = String(randomInt(1000, 9999));
    return `${area}${exchange}${subscriber}`;
  }
  if (code === "CA") {
    const caAreaCodes = [
      "416", "437", "647", "514", "438", "604", "778", "403", "587", "613",
      "905", "289", "519", "204", "306", "902",
    ];
    const area = caAreaCodes[randomInt(0, caAreaCodes.length - 1)];
    let exchange = `${randomInt(2, 9)}${randomInt(0, 9)}${randomInt(0, 9)}`;
    if (exchange === "555" || exchange.endsWith("11")) {
      exchange = `${randomInt(2, 9)}${randomInt(2, 8)}${randomInt(2, 9)}`;
    }
    const subscriber = String(randomInt(1000, 9999));
    return `${area}${exchange}${subscriber}`;
  }
  if (code === "JP") {
    const jpPrefixes = ["90", "80", "70"];
    const prefix = jpPrefixes[randomInt(0, jpPrefixes.length - 1)];
    return `${prefix}${randomInt(10000000, 99999999)}`;
  }
  return `019${randomInt(10000000, 99999999)}`;
}

const STEPS = [
  "open_meta",
  "click_login",
  "click_mobile_option",
  "fill_email",
  "click_continue_meta",
  "fill_dob_password",
  "click_continue_meta2",
  "fill_username",
  "click_continue_meta3",
  "confirm_account_check",
  "open_muse",
  "fill_muse_email",
  "click_continue_muse",
  "fill_muse_code",
  "waitlist_check",
  "open_2fa_url",
  "click_get_started",
  "click_sms_whatsapp",
  "click_continue_2fa",
  "fill_phone_2fa",
  "click_next_2fa",
  "open_contact_points",
  "click_add_contact",
  "click_add_mobile",
  "fill_phone_contact",
  "click_email_contact",
  "click_delete_email_option",
  "confirm_delete_email",
  "relogin_after_delete",
  "save_credentials",
  "clear_and_next",
];

const logHistory = [];
const MAX_LOGS = 100;
let logSeq = 0;
let activeRunToken = 0;

globalThis.__isAutomationAborted = () => !globalState.isRunning;

function formatTime() {
  return new Date().toLocaleTimeString([], {
    hour12: false,
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

function recordAndSendLog(message) {
  const text = String(message);
  console.log(`[Meta AI Auto Task] [${globalState.currentStep}] ${text}`);

  const entry = {
    id: ++logSeq,
    timestamp: formatTime(),
    msg: text,
    message: text,
  };

  logHistory.push(entry);
  if (logHistory.length > MAX_LOGS) {
    logHistory.shift();
  }

  chrome.storage.local
    .set({ recentLogs: logHistory.slice(-12) })
    .catch(() => {});

  const payload = {
    type: "log",
    id: entry.id,
    timestamp: entry.timestamp,
    msg: entry.msg,
    message: entry.message,
    state: { ...globalState },
  };

  chrome.runtime.sendMessage(payload).catch(() => {});

  if (currentTabId && chrome.tabs && typeof chrome.tabs.sendMessage === "function") {
    chrome.tabs.sendMessage(currentTabId, payload).catch(() => {});
  }
}

globalThis.__recordAndSendLog = recordAndSendLog;

let lastSessionSaveAt = 0;

function broadcastState(forceSessionPersist = false) {
  const snapshot = { ...globalState };
  chrome.storage.local.set({ state: snapshot }).catch(() => {});

  const now = Date.now();
  if (forceSessionPersist || (globalState.isRunning && now - lastSessionSaveAt >= 1200)) {
    lastSessionSaveAt = now;
    persistWorkerSession(globalState.isRunning, !globalState.isRunning).catch(() => {});
  }

  chrome.runtime
    .sendMessage({
      type: "step",
      name: snapshot.currentStep,
    })
    .catch(() => {});

  chrome.runtime
    .sendMessage({
      type: "count",
      val: snapshot.taskCount,
    })
    .catch(() => {});

  const statePayload = {
    type: "stateUpdate",
    state: snapshot,
  };

  chrome.runtime.sendMessage(statePayload).catch(() => {});

  if (currentTabId && chrome.tabs && typeof chrome.tabs.sendMessage === "function") {
    chrome.tabs.sendMessage(currentTabId, statePayload).catch(() => {});
  }
}

function waitTick(ms = WAITS.short) {
  if (typeof interruptibleDelay === "function") {
    return interruptibleDelay(ms);
  }
  return new Promise((resolve) => setTimeout(() => resolve(true), ms));
}

function randomInt(min, max) {
  return Math.floor(Math.random() * (max - min + 1)) + min;
}

async function interruptibleSleep(ms, runToken, countdownPrefix = "") {
  const total = Math.max(0, Number(ms) || 0);
  if (total === 0) return true;
  const endAt = Date.now() + total;
  let lastSecShown = -1;

  while (Date.now() < endAt) {
    if (!globalState.isRunning || activeRunToken !== runToken) {
      return false;
    }
    const remMs = endAt - Date.now();
    if (countdownPrefix) {
      const remSec = Math.max(1, Math.ceil(remMs / 1000));
      if (remSec !== lastSecShown) {
        lastSecShown = remSec;
        globalState.currentStep = `${countdownPrefix} (${remSec}s)`;
        broadcastState();
      }
    }
    await new Promise((resolve) => setTimeout(() => resolve(true), Math.min(400, remMs)));
  }
  return globalState.isRunning && activeRunToken === runToken;
}

async function ensureOverlayInjected(tabId) {
  if (!tabId || !chrome.scripting || typeof chrome.scripting.executeScript !== "function") {
    return;
  }
  try {
    await chrome.scripting.executeScript({
      target: { tabId },
      files: ["overlay.js"],
    });
  } catch {}
}

async function checkAndThrowIfAccessDenied(tabId) {
  if (!tabId || typeof detectRateLimitOrBlock !== "function") return;
  const status = await detectRateLimitOrBlock(tabId).catch(() => null);
  if (status && status.accessDenied) {
    throw new Error(`ACCESS_DENIED_RESET:${status.reason || "access denied"}`);
  }
}

async function syncAndWaitForScreen(ctx, targets, timeoutMs, errorMessage, syncOptions = {}) {
  await waitTick(120);
  if (ctx.runToken && activeRunToken !== ctx.runToken) throw new Error("Aborted");
  if (!globalState.isRunning && ctx.runToken) throw new Error("Aborted");

  const activeId = await syncActiveTabId(ctx.tabId, {
    stickToPreferred: syncOptions.stickToPreferred !== undefined ? syncOptions.stickToPreferred : true,
    ...syncOptions,
  });
  if (activeId) {
    ctx.tabId = activeId;
    currentTabId = activeId;
  }
  await waitForTabComplete(ctx.tabId, Math.min(timeoutMs, 10000));
  await checkAndThrowIfAccessDenied(ctx.tabId);

  const found = await waitForElement(ctx.tabId, targets, timeoutMs);
  if (!found) {
    await checkAndThrowIfAccessDenied(ctx.tabId);
    throw new Error(errorMessage);
  }
  return found;
}

async function waitForTransitionOrScreen(
  ctx,
  previousUrl,
  nextTargets,
  timeoutMs = 2200,
  syncOptions = {}
) {
  const deadline = Date.now() + Math.max(200, timeoutMs);
  while (Date.now() < deadline) {
    if (ctx.runToken && activeRunToken !== ctx.runToken) throw new Error("Aborted");
    if (!globalState.isRunning && ctx.runToken) throw new Error("Aborted");

    const activeId = await syncActiveTabId(ctx.tabId, {
      stickToPreferred: syncOptions.stickToPreferred !== undefined ? syncOptions.stickToPreferred : true,
      ...syncOptions,
    });
    if (activeId && activeId !== ctx.tabId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
      return { kind: "tab_switched", tabId: activeId, url: await getTabUrl(activeId) };
    }

    const curUrl = await getTabUrl(ctx.tabId);
    if (previousUrl && curUrl && curUrl !== previousUrl && !isPlainMetaLandingUrl(curUrl)) {
      await checkAndThrowIfAccessDenied(ctx.tabId);
      return { kind: "url_changed", tabId: ctx.tabId, url: curUrl };
    }

    const hit = await waitForElement(ctx.tabId, nextTargets, 140);
    if (hit) {
      return { kind: "screen_matched", matched: hit, tabId: ctx.tabId, url: curUrl };
    }

    await checkAndThrowIfAccessDenied(ctx.tabId);
    await waitTick(110);
  }
  return null;
}

function resetCycleContext(ctx, preservePasswordHideCount = false) {
  currentEmail = "";
  currentEmailToken = "";
  currentUsername = "";
  currentPhone2fa = "";
  if (ctx) {
    ctx.email = "";
    ctx.token = "";
    ctx.emailGeneratedInCycle = false;
    ctx.username = "";
    ctx.displayName = "";
    ctx.museOtpCode = "";
    ctx.phone2fa = "";
    ctx.phone2faNational = "";
    ctx.phone2faCountry = "";
    ctx.dob = null;
    ctx.preMuseMailIds = null;
    ctx.passwordFilledOnDob = false;
    ctx.sessionPrepared = false;
    if (!preservePasswordHideCount) {
      ctx.passwordHideResets = 0;
    }
  }
}

let lastMetaLaunchAt = 0;

async function waitMetaLaunchStagger() {
  if (lastMetaLaunchAt > 0 && WAITS.navStaggerMaxMs > 0) {
    const targetGap = randomInt(WAITS.navStaggerMinMs, WAITS.navStaggerMaxMs);
    const elapsed = Date.now() - lastMetaLaunchAt;
    if (elapsed < targetGap) {
      await waitTick(targetGap - elapsed);
    }
  }
  lastMetaLaunchAt = Date.now();
}

async function resetMetaCookiesAndStorage(ctx, triggerReload = false) {
  await clearBrowserSession(ctx, { silent: true });
  if (ctx) {
    ctx.email = "";
    ctx.token = "";
    ctx.emailGeneratedInCycle = false;
    ctx.preMuseMailIds = null;
    ctx.passwordFilledOnDob = false;
    ctx.isStandaloneDobPage = false;
    ctx.sessionPrepared = false;
  }
  currentEmail = "";
  currentEmailToken = "";

  if (triggerReload) {
    await prepareFreshBrowserSession(ctx);
    await waitMetaLaunchStagger();
    const nav = await navigateAndWait(
      "https://www.meta.ai/",
      WAITS.pageLoad,
      ctx ? ctx.tabId : null
    );
    currentTabId = nav.tabId;
    if (ctx) ctx.tabId = nav.tabId;
    ensureOverlayInjected(nav.tabId);
    await waitForElement(
      nav.tabId,
      ["Log in", "Login", "Sign in", 'a[href*="auth.meta.com"]', "Sign up"],
      WAITS.pollElement
    ).catch(() => null);
    if (typeof warmUpAndVerifySessionCookies === "function") {
      await warmUpAndVerifySessionCookies(nav.tabId, WAITS.sessionWarmupMs).catch(() => null);
    }
  }
}

async function prepareFreshBrowserSession(ctx) {
  if (typeof applySessionNetworkProfile === "function") {
    await applySessionNetworkProfile(true);
  }
  if (ctx) {
    ctx.sessionPrepared = true;
  }
  return true;
}

const META_ORIGIN_LIST = [
  "https://www.meta.ai",
  "https://meta.ai",
  "https://auth.meta.com",
  "https://accountscenter.meta.com",
  "https://meta.com",
  "https://www.meta.com",
  "https://muse.ai",
  "https://www.facebook.com",
  "https://m.facebook.com",
  "https://facebook.com",
  "https://www.instagram.com",
  "https://instagram.com",
];

async function clearBrowserSession(ctx, options = {}) {
  const silent = Boolean(options && options.silent);
  const raceTimeout = (promise, ms) =>
    Promise.race([
      Promise.resolve(promise),
      new Promise((_, reject) => setTimeout(() => reject(new Error("timeout")), ms)),
    ]);

  if (ctx && ctx.tabId && typeof clearPageStorage === "function") {
    await clearPageStorage(ctx.tabId).catch(() => {});
  }

  if (typeof clearCookiesForTargetDomains === "function") {
    try {
      await clearCookiesForTargetDomains();
    } catch {}
  }

  if (chrome.browsingData) {
    if (typeof chrome.browsingData.removeOrigins === "function") {
      try {
        await raceTimeout(
          chrome.browsingData.removeOrigins(
            { origins: META_ORIGIN_LIST },
            {
              cookies: true,
              cacheStorage: true,
              localStorage: true,
              indexedDB: true,
              serviceWorkers: true,
              webSQL: true,
              fileSystems: true,
            }
          ),
          3500
        );
      } catch {}
    }

    if (typeof chrome.browsingData.remove === "function") {
      try {
        await raceTimeout(
          chrome.browsingData.remove(
            { originTypes: { unprotectedWeb: true } },
            {
              cookies: true,
              cache: true,
              cacheStorage: true,
              localStorage: true,
              indexedDB: true,
              serviceWorkers: true,
              webSQL: true,
              fileSystems: true,
              formData: true,
            }
          ),
          4000
        );
        if (!silent) sendLog("Hard-wiped cookies, cache, IndexedDB, and service workers.");
      } catch {
        try {
          await raceTimeout(
            chrome.browsingData.remove(
              { originTypes: { unprotectedWeb: true } },
              {
                cookies: true,
                cache: true,
                cacheStorage: true,
                localStorage: true,
                indexedDB: true,
                serviceWorkers: true,
              }
            ),
            3500
          );
          if (!silent) sendLog("Cleared cookies, cache, and site storage via browsingData.");
        } catch {
          try {
            await raceTimeout(
              chrome.browsingData.remove(
                { originTypes: { unprotectedWeb: true } },
                { cookies: true, cache: true }
              ),
              3000
            );
            if (!silent) sendLog("Cleared cookies and cache via browsingData.");
          } catch {}
        }
      }
    }
  }

  if (typeof clearCookiesForTargetDomains === "function") {
    try {
      await clearCookiesForTargetDomains();
    } catch {}
  }

  if (ctx && ctx.tabId) {
    try {
      await withTimeout(chrome.tabs.update(ctx.tabId, { url: "about:blank" }), 2500, null);
      await waitTick(120);
    } catch {
      ctx.tabId = null;
      currentTabId = null;
    }
  }

  if (ctx) {
    ctx.sessionPrepared = false;
  }
}

async function snapshotTabIds() {
  try {
    const all = await withTimeout(chrome.tabs.query({}), 2000, []);
    if (Array.isArray(all)) {
      return new Set(all.map((t) => t && t.id).filter((id) => id !== undefined));
    }
  } catch {}
  return new Set();
}

// Step 1: open_meta
async function stepOpenMeta(ctx) {
  const prevTabId = ctx ? ctx.tabId : null;
  const preserveHideCount = Boolean(ctx && ctx.preservingPasswordHideCount);
  if (ctx) ctx.preservingPasswordHideCount = false;
  resetCycleContext(ctx, preserveHideCount);
  if (ctx) ctx.isStandaloneDobPage = false;
  if (prevTabId) ctx.tabId = prevTabId;

  await waitMetaLaunchStagger();
  if (ctx) ctx.hasOpenedMetaOnce = true;

  if (!ctx.sessionPrepared) {
    await clearBrowserSession(ctx, { silent: true });
    await prepareFreshBrowserSession(ctx);
  }

  console.log("[Step 1: open_meta] Navigating to https://www.meta.ai/");
  sendLog("Opening https://www.meta.ai/ (hard-wiped session)...");

  for (let loadTry = 0; loadTry < 2; loadTry++) {
    const { tabId, url } = await navigateAndWait(
      "https://www.meta.ai/",
      WAITS.pageLoad,
      ctx.tabId
    );
    currentTabId = tabId;
    ctx.tabId = tabId;

    ensureOverlayInjected(tabId);

    const ready = await waitForElement(
      ctx.tabId,
      [
        "Log in",
        "Login",
        "Sign in",
        'a[href*="auth.meta.com"]',
        'a[href*="login"]',
        "Sign up",
      ],
      loadTry === 0 ? 7000 : WAITS.pollElement
    );

    if (ready) {
      let cookieSummary = "";
      if (typeof warmUpAndVerifySessionCookies === "function") {
        const info = await warmUpAndVerifySessionCookies(ctx.tabId, WAITS.sessionWarmupMs);
        if (info && info.totalCookies > 0) {
          cookieSummary = ` • ${info.totalCookies} session cookies ready`;
        }
      }
      sendLog(`Loaded meta.ai in tab ${tabId} (${ready} ready${cookieSummary}).`);
      return;
    }

    if (loadTry === 0) {
      sendLog("Meta AI rendered without Log in control (possible stale session); hard-resetting session...");
      await clearBrowserSession(ctx, { silent: true });
      await prepareFreshBrowserSession(ctx);
      continue;
    }

    throw new Error(`meta.ai Log in / Sign up controls did not render (url: ${url})`);
  }
}

function isRealAuthHref(href) {
  if (!href || !/^https?:\/\//i.test(href)) return false;
  const lower = href.toLowerCase();
  if (/^https?:\/\/(www\.)?meta\.ai\/?(\?.*)?(#.*)?$/i.test(href)) {
    return false;
  }
  return (
    lower.includes("auth.meta.com") ||
    lower.includes("facebook.com/login") ||
    lower.includes("/login") ||
    lower.includes("oauth")
  );
}

function isPlainMetaLandingUrl(url) {
  if (!url) return false;
  try {
    const parsed = new URL(url);
    const host = parsed.hostname.toLowerCase();
    return (host === "meta.ai" || host === "www.meta.ai") && !parsed.pathname.includes("login");
  } catch {
    return /^https?:\/\/(www\.)?meta\.ai\/?(\?.*)?(#.*)?$/i.test(String(url));
  }
}

// Step 2: click_login
async function stepClickLogin(ctx) {
  console.log("[Step 2: click_login] Searching for visible Login button");
  sendLog("Waiting for visible Login button...");
  const loginTargets = [
    'a[href*="auth.meta.com"]',
    'button[data-testid*="login" i]',
    'button[aria-label*="Log in" i]',
    '[role="button"][aria-label*="Log in" i]',
    '[role="link"][aria-label*="Log in" i]',
    "Log in",
    "Login",
    "Sign in",
    'a[href*="login"]',
  ];

  const nextScreenTargets = [
    "Use mobile number or email address",
    "Use mobile number or email",
    "What's your mobile number or email address?",
    "Mobile number or email address",
    "Continue with mobile number or email",
    "Sign up with mobile number or email",
    "Continue with email",
    "Sign up with email",
    "Log in with email",
    "Sign in with email",
    "Use email address",
    "Use email",
    "Enter your email",
    "Email address",
    "Continue with Facebook",
    "Continue with Instagram",
    "Continue with Google",
    "Continue as",
    "Log in or sign up",
    "Log in to Meta AI",
    "Log in or create an account",
    "Create a Meta account",
    "Create an account",
    "Meta account",
    "Get started on Meta AI",
    "We'll create your Meta account",
    'input[type="email"]',
    'input[name="email"]',
    'input[autocomplete="email"]',
    'input[autocomplete="username"]',
    'input[aria-label*="mobile number or email" i]',
    'input[placeholder*="mobile number or email" i]',
    'input[aria-label*="email" i]',
    'input[placeholder*="email" i]',
  ];

  for (let loginAttempt = 0; loginAttempt < 3; loginAttempt++) {
    const preSyncId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (preSyncId) {
      ctx.tabId = preSyncId;
      currentTabId = preSyncId;
    }

    const alreadyOpen = await waitForElement(ctx.tabId, nextScreenTargets, 250);
    if (alreadyOpen) {
      sendLog(`Login screen detected (${alreadyOpen}).`);
      return;
    }

    const matched = await waitForElement(ctx.tabId, loginTargets, WAITS.pollElement);
    if (!matched) {
      throw new Error("Visible Login button not found on meta.ai");
    }

    const knownTabIdsBeforeClick = await snapshotTabIds();
    const preClickUrl = await getTabUrl(ctx.tabId);

    const clickInfo = await clickElement(ctx.tabId, [
      'a[href*="auth.meta.com"]',
      'button[data-testid*="login" i]',
      'button[aria-label*="Log in" i]',
      '[role="button"][aria-label*="Log in" i]',
      '[role="link"][aria-label*="Log in" i]',
      "Log in",
      matched,
      "Login",
      "Sign in",
      'a[href*="login"]',
    ]);
    sendLog(`Clicked Login button (${matched} -> ${clickInfo.tag} "${clickInfo.text}").`);

    let transition = await waitForTransitionOrScreen(
      ctx,
      preClickUrl,
      nextScreenTargets,
      2000,
      { allowChildAuthSwitch: true, knownTabIds: knownTabIdsBeforeClick }
    );

    if (transition && transition.kind === "screen_matched") {
      sendLog(`Login screen detected (${transition.matched}).`);
      return;
    }

    let afterUrl = await getTabUrl(ctx.tabId);

    if (isPlainMetaLandingUrl(afterUrl)) {
      const retryClick = await clickElement(
        ctx.tabId,
        [
          'a[href*="auth.meta.com"]',
          'button[aria-label*="Log in" i]',
          '[role="button"][aria-label*="Log in" i]',
          '[role="link"][aria-label*="Log in" i]',
          "Log in",
          matched,
        ],
        1500
      ).catch(() => null);

      if (retryClick) {
        transition = await waitForTransitionOrScreen(
          ctx,
          preClickUrl,
          nextScreenTargets,
          2000,
          { allowChildAuthSwitch: true, knownTabIds: knownTabIdsBeforeClick }
        );
        if (transition && transition.kind === "screen_matched") {
          sendLog(`Login screen detected (${transition.matched}).`);
          return;
        }
        afterUrl = await getTabUrl(ctx.tabId);
      }

      const fallbackHref = (retryClick && retryClick.href) || clickInfo.href;
      if (isRealAuthHref(fallbackHref) && isPlainMetaLandingUrl(afterUrl)) {
        sendLog(`Following auth login URL directly: ${fallbackHref}`);
        const nav = await navigateAndWait(fallbackHref, 800, ctx.tabId);
        ctx.tabId = nav.tabId;
        currentTabId = nav.tabId;
        afterUrl = await getTabUrl(ctx.tabId);
      }
    }

    await waitForTabComplete(ctx.tabId, WAITS.pollElement);
    const activeId = await syncActiveTabId(ctx.tabId, {
      allowChildAuthSwitch: true,
      knownTabIds: knownTabIdsBeforeClick,
    });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }
    afterUrl = await getTabUrl(ctx.tabId);

    const nextScreen = await waitForElement(ctx.tabId, nextScreenTargets, 4000);
    if (nextScreen) {
      sendLog(`Login screen detected (${nextScreen}).`);
      return;
    }

    if (isPlainMetaLandingUrl(afterUrl)) {
      if (loginAttempt < 2) {
        sendLog(
          `Login bounced back to meta.ai (${afterUrl}); hard-resetting Meta cookies & session (${loginAttempt + 1}/2)...`
        );
        await resetMetaCookiesAndStorage(ctx, true);
        continue;
      }
    } else if (/auth\.meta\.com|facebook\.com/i.test(afterUrl)) {
      const lateScreen = await waitForElement(ctx.tabId, nextScreenTargets, WAITS.pollElement);
      if (lateScreen) {
        sendLog(`Login screen detected (${lateScreen}).`);
        return;
      }
    }
  }

  throw new Error("Login click kept returning to meta.ai without opening auth screen");
}

// Step 3: click_mobile_option
async function stepClickMobileOption(ctx) {
  console.log("[Step 3: click_mobile_option] Waiting for mobile/email option");

  const alreadyOnInput = await waitForElement(
    ctx.tabId,
    [
      "What's your mobile number or email address?",
      'input[aria-label*="mobile number or email" i]',
      'input[placeholder*="mobile number or email" i]',
      'input[type="email"]',
      'input[name="email"]',
      'input[autocomplete="email"]',
    ],
    2000
  );
  if (alreadyOnInput) {
    sendLog(`Already on email input screen (${alreadyOnInput}).`);
    return;
  }

  const targets = [
    "Use mobile number or email address",
    "Use mobile number or email",
    "Continue with mobile number or email address",
    "Continue with mobile number or email",
    "Sign up with mobile number or email",
    "Sign up with email address",
    "Sign up with email",
    "Continue with email",
    "Log in with email",
    "Sign in with email",
    "Use email address",
    "Use email",
    "Use phone or email",
    "Continue with phone or email",
    "Email or mobile number",
    'a[href*="mobile" i]',
    'a[href*="email" i]',
  ];
  sendLog('Waiting for "Use mobile number or email address"...');
  const matched = await waitForElement(ctx.tabId, targets, WAITS.pollElement);
  if (!matched) {
    throw new Error('Option not found: "Use mobile number or email address"');
  }

  await clickElement(ctx.tabId, matched);
  await waitTick(WAITS.medium);

  await syncAndWaitForScreen(
    ctx,
    [
      "What's your mobile number or email address?",
      'input[aria-label*="mobile number or email" i]',
      'input[placeholder*="mobile number or email" i]',
      'input[type="email"]',
      'input[name="email"]',
      'input[autocomplete="email"]',
      'input[type="text"]',
      'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"])',
    ],
    WAITS.pollElement,
    "Email input screen did not open after clicking mobile/email option"
  );
  sendLog(`Selected "${matched}".`);
}

const EMAIL_INPUT_SELECTORS = [
  'input[aria-label*="mobile number or email" i]',
  'input[placeholder*="mobile number or email" i]',
  'input[aria-label*="mobile number" i]',
  'input[placeholder*="mobile number" i]',
  'input[type="email"]',
  'input[inputmode="email"]',
  'input[name="email"]',
  'input[aria-label*="email" i]',
  'input[placeholder*="email" i]',
  'input[name*="contact" i]',
  'input[autocomplete="email"]',
  'input[autocomplete="username"]',
  'textarea[placeholder*="mobile number or email" i]',
  '[role="textbox"][aria-label*="mobile" i]',
  '[role="textbox"][aria-label*="email" i]',
  'input[type="text"]:not([autocomplete="one-time-code"]):not([maxlength="1"]):not([maxlength="6"]):not([name*="code" i]):not([aria-label*="code" i]):not([placeholder*="code" i]):not([name*="otp" i]):not([aria-label*="otp" i]):not([placeholder*="otp" i]):not([inputmode="numeric"])',
  'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([autocomplete="one-time-code"]):not([maxlength="1"]):not([maxlength="6"]):not([name*="code" i]):not([aria-label*="code" i]):not([placeholder*="code" i]):not([name*="otp" i]):not([aria-label*="otp" i]):not([placeholder*="otp" i])',
];

const CODE_SCREEN_TARGETS = [
  "Enter your code to sign up",
  "Enter your code",
  "Enter confirmation code",
  "Enter the confirmation code",
  "Enter the 6-digit code",
  "Check your email",
  "We sent a code",
  "Security code",
  'input[autocomplete="one-time-code"]',
  'input[maxlength="1"]',
  'input[maxlength="6"]',
  'input[name*="code" i]',
  'input[aria-label*="code" i]',
  'input[placeholder*="code" i]',
  'input[name*="otp" i]',
  'input[aria-label*="otp" i]',
];

async function isOnEmailScreen(tabId) {
  const hasEmailInput = Boolean(await waitForElement(tabId, EMAIL_INPUT_SELECTORS, 500));
  if (!hasEmailInput) {
    return false;
  }

  const hasExplicitEmail = Boolean(
    await waitForElement(tabId, EMAIL_INPUT_SELECTORS.slice(0, -2), 200)
  );
  if (hasExplicitEmail) {
    return true;
  }

  const onCodeScreen = Boolean(await waitForElement(tabId, CODE_SCREEN_TARGETS, 200));
  return !onCodeScreen;
}

async function ensureEmailSeated(tabId, email, labelHint = "Mobile number or email") {
  const emailCombinedSelector = EMAIL_INPUT_SELECTORS.slice(0, -2).join(", ");
  const waitTimeoutMs = Math.min(WAITS.pollElement || 10000, 10000);
  for (let pass = 0; pass < 3; pass++) {
    const codeCheck = await waitForElement(tabId, CODE_SCREEN_TARGETS, 200);
    if (codeCheck && !(await isOnEmailScreen(tabId))) {
      sendLog(`Transitioned to "${codeCheck}" screen; skipping further email fill.`);
      return true;
    }

    let filledViaResilient = false;
    let resilientValue = "";
    const matchedSelector = await waitForElement(tabId, EMAIL_INPUT_SELECTORS, waitTimeoutMs);
    if (matchedSelector) {
      try {
        await fillInput(tabId, matchedSelector, email, {
          verifyDelayMs: 500,
          maxFillAttempts: 4,
        });
      } catch (fillErr) {
        if (typeof focusAndFillContactEmailInput === "function") {
          resilientValue = await focusAndFillContactEmailInput(tabId, email, [
            "Mobile number or email",
            "Mobile number or email address",
            labelHint,
          ]);
          filledViaResilient = true;
        } else {
          throw fillErr;
        }
      }
    } else if (await isOnEmailScreen(tabId)) {
      try {
        await fillInputNearLabel(tabId, labelHint, emailCombinedSelector, email, {
          verifyDelayMs: 500,
          maxFillAttempts: 4,
        });
      } catch (labelErr) {
        if (typeof focusAndFillContactEmailInput === "function") {
          resilientValue = await focusAndFillContactEmailInput(tabId, email, [
            "Mobile number or email",
            "Mobile number or email address",
            labelHint,
          ]);
          filledViaResilient = true;
        } else {
          throw labelErr;
        }
      }
    } else if (typeof focusAndFillContactEmailInput === "function") {
      try {
        resilientValue = await focusAndFillContactEmailInput(tabId, email, [
          "Mobile number or email",
          "Mobile number or email address",
          labelHint,
        ]);
        filledViaResilient = true;
      } catch {
        const lateCodeCheck = await waitForElement(tabId, CODE_SCREEN_TARGETS, 400);
        if (lateCodeCheck) {
          sendLog(`Detected "${lateCodeCheck}" screen; skipping email fill.`);
          return true;
        }
        throw new Error("Email input field disappeared before filling");
      }
    } else {
      const lateCodeCheck = await waitForElement(tabId, CODE_SCREEN_TARGETS, 400);
      if (lateCodeCheck) {
        sendLog(`Detected "${lateCodeCheck}" screen; skipping email fill.`);
        return true;
      }
      throw new Error("Email input field disappeared before filling");
    }

    await waitTick(350);
    const readValues = await readInputValues(tabId, EMAIL_INPUT_SELECTORS.join(", "));
    if (readValues.some((v) => v.trim() === String(email).trim())) {
      return true;
    }

    if (!filledViaResilient && typeof focusAndFillContactEmailInput === "function") {
      try {
        resilientValue = await focusAndFillContactEmailInput(tabId, email, [
          "Mobile number or email",
          "Mobile number or email address",
          labelHint,
        ]);
        filledViaResilient = true;
        await waitTick(350);
        const retryValues = await readInputValues(tabId, EMAIL_INPUT_SELECTORS.join(", "));
        if (retryValues.some((v) => v.trim() === String(email).trim())) {
          return true;
        }
      } catch {}
    }

    if (filledViaResilient && String(resilientValue || "").trim() === String(email).trim()) {
      return true;
    }

    const postCodeCheck = await waitForElement(tabId, CODE_SCREEN_TARGETS, 250);
    if (postCodeCheck && !(await isOnEmailScreen(tabId))) {
      return true;
    }
    sendLog("Page refreshed/cleared email input; re-filling email...");
  }
  throw new Error("Email input kept clearing after multiple fill attempts");
}

// Step 4: fill_email
async function stepFillEmail(ctx) {
  console.log("[Step 4: fill_email] Generating TempMail Plus email");
  if (!ctx.email || !ctx.emailGeneratedInCycle) {
    sendLog("Generating new random TempMail Plus email...");
    const { email, token } = await generateRandomEmail();
    currentEmail = email;
    currentEmailToken = token;
    ctx.email = email;
    ctx.token = token;
    ctx.emailGeneratedInCycle = true;
    sendLog(`Generated email: ${currentEmail}`);
  }

  const alreadyPastEmail = await waitForElement(
    ctx.tabId,
    ["Get started on Meta AI", 'input[type="password"]', ...CODE_SCREEN_TARGETS],
    600
  );
  if (alreadyPastEmail && !(await isOnEmailScreen(ctx.tabId))) {
    sendLog(`Already past email screen (${alreadyPastEmail}); skipping email fill.`);
    return;
  }

  const matchedSelector = await waitForElement(
    ctx.tabId,
    EMAIL_INPUT_SELECTORS,
    WAITS.pollElement
  );
  if (!matchedSelector) {
    throw new Error("Email input field not found on Meta screen");
  }

  await ensureEmailSeated(ctx.tabId, ctx.email, "Mobile number or email address");
  await waitTick(WAITS.inputSettle);
  sendLog("Filled and verified email input.");
}

const PASSWORD_INPUT_SELECTORS = [
  'input[type="password"]',
  'input[name="password"]',
  'input[name*="pass" i]',
  'input[autocomplete="new-password"]',
  'input[autocomplete="current-password"]',
  'input[aria-label*="Password" i]',
  'input[placeholder*="Password" i]',
  'input[id*="pass" i]',
];

const META_DETAILS_OR_CONFIRM_TARGETS = [
  "Edit your Meta AI details",
  'input[name*="username" i]',
  'input[autocomplete="username"]',
  'input[aria-label*="Username" i]',
  'input[placeholder*="Username" i]',
  "Choose your username",
  "Create a username",
  "Confirm Your account",
  "Confirm your account",
];

async function resolveConfiguredPassword(ctx) {
  try {
    const stored = await chrome.storage.local.get(["accountPassword"]);
    if (stored && typeof stored.accountPassword === "string" && stored.accountPassword) {
      currentAccountPassword = stored.accountPassword;
    }
  } catch {}

  const passwordToUse = (ctx && ctx.password) || currentAccountPassword;
  if (!passwordToUse) {
    throw new Error("No account password provided. Enter a password in the popup.");
  }

  currentAccountPassword = passwordToUse;
  if (ctx) ctx.password = passwordToUse;
  return passwordToUse;
}

async function fillPasswordFieldIfVisible(ctx, waitMs = WAITS.passwordHideWaitMs) {
  const passwordToUse = await resolveConfiguredPassword(ctx);

  if (typeof findAndFillPasswordReactSafe === "function") {
    const res = await findAndFillPasswordReactSafe(ctx.tabId, passwordToUse, waitMs);
    if (res && res.found && res.filled) {
      await waitTick(WAITS.inputSettle);
      return { filled: true, selector: "react-safe-password" };
    }
    return { filled: false, selector: null };
  }

  const matchedPassSelector = await waitForElement(
    ctx.tabId,
    PASSWORD_INPUT_SELECTORS,
    waitMs
  );
  if (matchedPassSelector) {
    await fillInput(ctx.tabId, matchedPassSelector, passwordToUse);
    await waitTick(WAITS.inputSettle);
    return { filled: true, selector: matchedPassSelector };
  }
  return { filled: false, selector: null };
}

// Step 5: click_continue_meta
async function stepClickContinueMeta(ctx) {
  console.log("[Step 5: click_continue_meta] Clicking Continue on Meta");
  const nextScreenTargets = [
    "Get started on Meta AI",
    "We'll create your Meta account",
    "What's your birthday?",
    'select[aria-label*="Year" i]',
    'select[name*="year" i]',
    '[role="combobox"][aria-label*="Year" i]',
    'input[type="password"]',
    'input[autocomplete="new-password"]',
    "Create a password",
  ];

  const alreadyNext = await waitForElement(ctx.tabId, nextScreenTargets, 600);
  if (alreadyNext) {
    sendLog(`Already on "${alreadyNext}" screen.`);
    return;
  }

  for (let submitTry = 0; submitTry < 2; submitTry++) {
    if (await isOnEmailScreen(ctx.tabId)) {
      const currentVals = await readInputValues(ctx.tabId, EMAIL_INPUT_SELECTORS.join(", "));
      if (!currentVals.some((v) => v.trim() === String(ctx.email || "").trim()) && ctx.email) {
        sendLog("Email cleared before Continue; re-filling email...");
        await ensureEmailSeated(ctx.tabId, ctx.email, "Mobile number or email address");
      }
    }

    sendLog('Clicking "Continue"...');
    const continueTargets = ["Continue", "Next", 'button[type="submit"]'];
    const continueBtn = await waitForElement(
      ctx.tabId,
      continueTargets,
      WAITS.pollElement
    );
    if (!continueBtn) {
      throw new Error('"Continue" button not found on email step');
    }
    await clickElement(ctx.tabId, continueTargets);

    await waitForTransitionOrScreen(ctx, await getTabUrl(ctx.tabId), nextScreenTargets, 1800);
    const activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }
    await waitForTabComplete(ctx.tabId, WAITS.pollElement);

    const ready = await waitForElement(
      ctx.tabId,
      nextScreenTargets,
      submitTry === 0 ? 5000 : WAITS.longPoll
    );
    if (ready) {
      sendLog(`Reached "${ready}" screen.`);
      return;
    }
  }

  throw new Error('Timed out waiting for "Get started on Meta AI"');
}

// Step 6: fill_dob_password
async function stepFillDobPassword(ctx) {
  console.log("[Step 6: fill_dob_password] Selecting DOB year (1996-2004) & checking Password");
  if (!ctx.dob) {
    ctx.dob = {
      day: 15,
      month: 6,
      year: randomInt(1996, 2004),
    };
  }
  currentDob = ctx.dob;

  const alreadyPastDob = await waitForElement(ctx.tabId, META_DETAILS_OR_CONFIRM_TARGETS, 500);
  if (alreadyPastDob) {
    sendLog(`Already past DOB/password screen (${alreadyPastDob}); skipping.`);
    return;
  }

  sendLog(
    `Detecting full-width DOB Year (1996-2004) & Password fields (target year ${ctx.dob.year})...`
  );

  const dobTargets = [
    "Get started on Meta AI",
    "We'll create your Meta account",
    'select[aria-label*="Year" i]',
    'select[name*="year" i]',
    'input[aria-label*="Year" i]',
    '[role="combobox"][aria-label*="Year" i]',
    "Year",
    '[role="combobox"]',
    "select",
  ];

  const dobReady = await waitForElement(ctx.tabId, dobTargets, 4000);
  if (!dobReady) {
    const standalonePass = await fillPasswordFieldIfVisible(ctx, WAITS.passwordHideWaitMs);
    if (standalonePass.filled) {
      ctx.passwordFilledOnDob = true;
      sendLog("Detected standalone Password screen; filled React-safe user password.");
      return;
    }
    const lateDob = await waitForElement(ctx.tabId, dobTargets, WAITS.pollElement);
    if (!lateDob) {
      throw new Error("Date of birth / account setup fields not found");
    }
  }

  const resolvedDob = await fillDobFields(ctx.tabId, ctx.dob, { yearOnly: false });
  if (resolvedDob && typeof resolvedDob.year === "number") {
    ctx.dob = resolvedDob;
    currentDob = resolvedDob;
  }
  await waitTick(randomInt(120, 240));
  sendLog(
    `Selected Year ${ctx.dob.year} (DOB ${String(ctx.dob.month).padStart(2, "0")}/${String(
      ctx.dob.day
    ).padStart(2, "0")}/${ctx.dob.year}).`
  );

  const passOutcome = await fillPasswordFieldIfVisible(ctx, WAITS.passwordHideWaitMs);
  if (passOutcome.filled) {
    ctx.passwordFilledOnDob = true;
    ctx.isStandaloneDobPage = false;
    sendLog("Filled DOB Year and user password (React-safe).");
    return;
  }

  const isCombinedAuthScreen = Boolean(
    await waitForElement(
      ctx.tabId,
      ["Get started on Meta AI", "We'll create your Meta account", "Create a Meta account"],
      300
    )
  );
  const isStandaloneBirthdayScreen =
    !isCombinedAuthScreen &&
    Boolean(await waitForElement(ctx.tabId, ["What's your birthday?"], 300));

  if (isStandaloneBirthdayScreen) {
    ctx.passwordFilledOnDob = false;
    ctx.isStandaloneDobPage = true;
    sendLog("Standalone birthday page detected; continuing to password step...");
    return;
  }

  ctx.passwordFilledOnDob = false;
  ctx.isStandaloneDobPage = false;
  const resetNum = (ctx.passwordHideResets || 0) + 1;
  ctx.passwordHideResets = resetNum;

  sendLog(
    `Password input hidden on DOB page after ${(WAITS.passwordHideWaitMs / 1000).toFixed(1)}s — resetting Meta cookies & storage and rotating TempMail (${resetNum}/${MAX_PASSWORD_HIDE_RESETS})...`
  );

  await resetMetaCookiesAndStorage(ctx, false);

  if (resetNum <= MAX_PASSWORD_HIDE_RESETS) {
    ctx.preservingPasswordHideCount = true;
    throw new Error(`PASSWORD_HIDE_RESET:${resetNum}`);
  }

  throw new Error(
    `Password input remained hidden on Meta DOB page after ${MAX_PASSWORD_HIDE_RESETS} session resets`
  );
}

// Step 7: click_continue_meta2
async function stepClickContinueMeta2(ctx) {
  console.log("[Step 7: click_continue_meta2] Verifying Year + Password + Continue enabled");
  const continueTargets = [
    "Continue",
    "Next",
    'button[type="submit"]',
    '[role="button"][aria-label*="Continue" i]',
  ];

  const alreadyDetails = await waitForElement(ctx.tabId, META_DETAILS_OR_CONFIRM_TARGETS, 500);
  if (alreadyDetails) {
    sendLog(`Already on "${alreadyDetails}" screen.`);
    return;
  }

  const passwordToUse = await resolveConfiguredPassword(ctx);
  if (typeof checkDobContinueConditions === "function") {
    const condDeadline = Date.now() + 6000;
    let lastCond = null;

    while (Date.now() < condDeadline) {
      if (ctx.runToken && activeRunToken !== ctx.runToken) throw new Error("Aborted");
      lastCond = await checkDobContinueConditions(ctx.tabId);
      if (lastCond.allReady) break;
      if (
        ctx.isStandaloneDobPage &&
        !lastCond.hasPwdInput &&
        lastCond.yearOk &&
        lastCond.continueEnabled
      ) {
        break;
      }

      if (!lastCond.yearOk && ctx.dob) {
        sendLog(
          `Year check failed (detected: ${lastCond.detectedYear}); re-selecting target year ${ctx.dob.year}...`
        );
        await fillDobFields(ctx.tabId, ctx.dob, { yearOnly: false }).catch(() => {});
      }

      if (lastCond.hasPwdInput && !lastCond.pwdOk) {
        ctx.isStandaloneDobPage = false;
        await findAndFillPasswordReactSafe(ctx.tabId, passwordToUse, 1500).catch(() => {});
      }

      await waitTick(350);
    }

    if (lastCond && !lastCond.hasPwdInput) {
      const movedCheck = await waitForElement(ctx.tabId, META_DETAILS_OR_CONFIRM_TARGETS, 300);
      if (movedCheck) {
        sendLog(`Already on "${movedCheck}" screen.`);
        return;
      }
    }

    const standaloneOk =
      ctx.isStandaloneDobPage &&
      lastCond &&
      !lastCond.hasPwdInput &&
      lastCond.yearOk &&
      lastCond.continueEnabled;

    if (lastCond && !standaloneOk && (!lastCond.yearOk || !lastCond.pwdOk || !lastCond.continueEnabled)) {
      if (lastCond.yearOk && lastCond.hasPwdInput && !lastCond.pwdOk) {
        await findAndFillPasswordReactSafe(ctx.tabId, passwordToUse, 2000).catch(() => {});
        lastCond = await checkDobContinueConditions(ctx.tabId);
      }
      const standaloneRecheck =
        ctx.isStandaloneDobPage &&
        !lastCond.hasPwdInput &&
        lastCond.yearOk &&
        lastCond.continueEnabled;
      if (!lastCond.allReady && !standaloneRecheck) {
        throw new Error(
          `Pre-Continue check not satisfied (yearOk=${lastCond.yearOk}[${lastCond.detectedYear}], pwdOk=${lastCond.pwdOk}[len=${lastCond.pwdLength}], continueEnabled=${lastCond.continueEnabled})`
        );
      }
    }
  }

  sendLog('All 3 DOB/Password conditions verified; clicking "Continue"...');
  const continueBtn = await waitForElement(ctx.tabId, continueTargets, WAITS.pollElement);
  if (!continueBtn) {
    throw new Error('"Continue" button not found on DOB/password step');
  }
  await clickElement(ctx.tabId, continueTargets);

  const nextOrPasswordTargets = [
    ...META_DETAILS_OR_CONFIRM_TARGETS,
    ...PASSWORD_INPUT_SELECTORS,
    "Create a password",
    "Enter a password",
    "Set a password",
  ];

  await waitForTransitionOrScreen(ctx, await getTabUrl(ctx.tabId), nextOrPasswordTargets, 1800);
  let activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
  ctx.tabId = activeId;
  currentTabId = activeId;
  await waitForTabComplete(ctx.tabId, WAITS.pollElement);

  let ready = await waitForElement(ctx.tabId, nextOrPasswordTargets, 4000);
  if (!ready) {
    sendLog('Next screen not open yet, re-clicking "Continue"...');
    await clickElement(ctx.tabId, continueTargets);
    ready = await syncAndWaitForScreen(
      ctx,
      nextOrPasswordTargets,
      WAITS.longPoll,
      'Timed out waiting for next signup screen ("Edit your Meta AI details" or password)'
    );
  }

  const detailsAlreadyVisible = await waitForElement(
    ctx.tabId,
    META_DETAILS_OR_CONFIRM_TARGETS,
    200
  );
  if (!detailsAlreadyVisible) {
    const splitPassOutcome = await fillPasswordFieldIfVisible(ctx, 2500);
    if (splitPassOutcome.filled) {
      ctx.passwordFilledOnDob = true;
      sendLog("Filled password on follow-up password screen; clicking Continue...");
      const nextContinue = await waitForElement(ctx.tabId, continueTargets, WAITS.pollElement);
      if (!nextContinue) {
        throw new Error('"Continue" button not found on follow-up password screen');
      }
      await clickElement(ctx.tabId, continueTargets);
      await waitForTransitionOrScreen(
        ctx,
        await getTabUrl(ctx.tabId),
        META_DETAILS_OR_CONFIRM_TARGETS,
        1800
      );
      activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
      if (activeId) {
        ctx.tabId = activeId;
        currentTabId = activeId;
      }
      await waitForTabComplete(ctx.tabId, WAITS.pollElement);

      ready = await syncAndWaitForScreen(
        ctx,
        META_DETAILS_OR_CONFIRM_TARGETS,
        WAITS.longPoll,
        'Timed out waiting for "Edit your Meta AI details" after password step'
      );
    }
  }

  sendLog(`Reached "${ready}" screen.`);
}

const RANDOM_FIRST_NAMES = [
  "Liam", "Noah", "Ethan", "Mason", "Logan", "Lucas", "Oliver", "Elijah",
  "Caleb", "Owen", "Julian", "Daniel", "Nathan", "Henry", "Leo", "Jack",
  "Maya", "Aria", "Nora", "Elena", "Clara", "Hannah", "Grace", "Chloe",
];

const RANDOM_LAST_NAMES = [
  "Carter", "Brooks", "Parker", "Miller", "Turner", "Reed", "Hayes", "Pierce",
  "Bennett", "Foster", "Morgan", "Cooper", "Howard", "Ward", "Gray", "Price",
];

function generateRandomHumanName() {
  const first = RANDOM_FIRST_NAMES[randomInt(0, RANDOM_FIRST_NAMES.length - 1)];
  const last = RANDOM_LAST_NAMES[randomInt(0, RANDOM_LAST_NAMES.length - 1)];
  return `${first} ${last}`;
}

// Step 8: fill_username
async function stepFillUsername(ctx) {
  console.log("[Step 8: fill_username] Keeping prefilled username and filling random Name");

  const alreadyConfirmed = await waitForElement(
    ctx.tabId,
    [
      "Confirm Your account",
      "Confirm your account",
      "Confirmation",
      "Enter the confirmation code",
      "Check your email",
    ],
    500
  );
  if (alreadyConfirmed) {
    sendLog(`Already past Meta details screen (${alreadyConfirmed}); skipping name fill.`);
    return;
  }

  sendLog("Waiting for Meta AI details fields (keeping prefilled Username)...");
  const fieldReady = await waitForElement(
    ctx.tabId,
    [
      "Edit your Meta AI details",
      'input[aria-label*="Name" i]',
      'input[placeholder*="Name" i]',
      'input[name*="name" i]',
      'input[type="text"]',
    ],
    WAITS.pollElement
  );
  if (!fieldReady) {
    throw new Error("Meta AI details fields not found");
  }

  const randomName = ctx.displayName || generateRandomHumanName();
  ctx.displayName = randomName;

  const result = await fillDetailsNameAndReadUsername(ctx.tabId, randomName, {
    verifyDelayMs: 450,
    maxFillAttempts: 3,
  });

  const resolvedUsername = result.username || ctx.username || "prefilled_user";
  currentUsername = resolvedUsername;
  ctx.username = resolvedUsername;

  await waitTick(WAITS.inputSettle);
  if (result.hasNameField) {
    sendLog(`Kept prefilled username (${resolvedUsername}); filled Name: ${randomName}`);
  } else {
    sendLog(`Kept prefilled username (${resolvedUsername}); Name field not shown.`);
  }
}

// Step 9: click_continue_meta3
async function stepClickContinueMeta3(ctx) {
  console.log("[Step 9: click_continue_meta3] Clicking Confirm/Continue on Meta details");
  const confirmNextTargets = [
    "Confirm Your account",
    "Confirm your account",
    "Confirmation",
    "Enter the confirmation code",
    "Check your email",
  ];

  const alreadyNext = await waitForElement(ctx.tabId, confirmNextTargets, 500);
  if (alreadyNext) {
    sendLog(`Already on "${alreadyNext}" screen.`);
    return;
  }

  sendLog('Clicking "Confirm" on Meta details...');
  const confirmTargets = [
    "Confirm",
    "Continue",
    "Next",
    "Finish",
    "Create account",
    '[role="button"][aria-label*="Confirm" i]',
    'button[aria-label*="Confirm" i]',
    '[role="button"][aria-label*="Continue" i]',
    'button[type="submit"]',
  ];
  const actionBtn = await waitForElement(ctx.tabId, confirmTargets, WAITS.pollElement);
  if (!actionBtn) {
    throw new Error('"Confirm" / "Continue" button not found on Meta details step');
  }
  await clickElement(ctx.tabId, confirmTargets);

  await waitForTransitionOrScreen(ctx, await getTabUrl(ctx.tabId), confirmNextTargets, 1800);
  let activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
  if (activeId) {
    ctx.tabId = activeId;
    currentTabId = activeId;
  }
  await waitForTabComplete(ctx.tabId, WAITS.pollElement);
  await checkAndThrowIfAccessDenied(ctx.tabId);

  const postConfirmTransition = await waitForTransitionOrScreen(
    ctx,
    await getTabUrl(ctx.tabId),
    confirmNextTargets,
    4500
  );
  let ready =
    (postConfirmTransition && postConfirmTransition.matched) ||
    (await waitForElement(ctx.tabId, confirmNextTargets, 500));
  if (!ready) {
    await checkAndThrowIfAccessDenied(ctx.tabId);
    const stillOnDetails = await waitForElement(
      ctx.tabId,
      ["Edit your Meta AI details", "Confirm", "Continue"],
      600
    );
    if (stillOnDetails) {
      sendLog('Account confirmation screen not open yet, re-clicking "Confirm"...');
      try {
        await clickElement(ctx.tabId, confirmTargets, 2500);
      } catch {}
      await waitTick(300);
      await checkAndThrowIfAccessDenied(ctx.tabId);
    }
    ready = await syncAndWaitForScreen(
      ctx,
      confirmNextTargets,
      WAITS.longPoll,
      'Timed out waiting for "Confirm Your account"'
    );
  }
  sendLog(`Reached "${ready}" screen.`);
}

// Step 10: confirm_account_check
async function stepConfirmAccountCheck(ctx) {
  console.log("[Step 10: confirm_account_check] Verifying account confirmation page");
  const detected = await waitForElement(
    ctx.tabId,
    [
      "Confirm Your account",
      "Confirm your account",
      "Confirmation",
      "Enter the confirmation code",
      "Check your email",
    ],
    WAITS.pollElement
  );
  if (!detected) {
    throw new Error('"Confirm Your account" page not detected');
  }

  sendLog("Meta account created successfully");
  broadcastState();
}

// Step 11: open_muse
async function stepOpenMuse(ctx) {
  console.log("[Step 11: open_muse] Navigating to https://muse.ai/#weblink");
  sendLog("Opening https://muse.ai/#weblink ...");
  const { tabId } = await navigateAndWait("https://muse.ai/#weblink", WAITS.long, ctx.tabId);
  currentTabId = tabId;
  ctx.tabId = tabId;
  ensureOverlayInjected(tabId);
  sendLog(`Loaded muse.ai in tab ${tabId}.`);
}

// Step 12: fill_muse_email
async function stepFillMuseEmail(ctx) {
  console.log("[Step 12: fill_muse_email] Filling Muse signup email");
  const emailToUse = ctx.email || currentEmail;
  if (!emailToUse) {
    throw new Error("No Meta email available for Muse signup");
  }

  sendLog("Waiting for Muse login/signup prompt...");
  const syncedTabId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
  if (syncedTabId) {
    ctx.tabId = syncedTabId;
    currentTabId = syncedTabId;
  }
  await waitForTabComplete(ctx.tabId, WAITS.pollElement);
  await waitTick(WAITS.short);

  const alreadyCodeScreen = await waitForElement(ctx.tabId, CODE_SCREEN_TARGETS, 800);
  if (alreadyCodeScreen && !(await isOnEmailScreen(ctx.tabId))) {
    sendLog(`Already on verification code screen (${alreadyCodeScreen}); skipping email fill.`);
    return;
  }

  const museReadyTargets = [
    "Mobile number or email",
    "Log in or create an account",
    "Mobile number or email address (required)",
    "Mobile number or email address",
    "Continue",
    ...EMAIL_INPUT_SELECTORS,
  ];

  let ready = await waitForElement(ctx.tabId, museReadyTargets, WAITS.pollElement);

  if (!ready) {
    const museGateway = await waitForElement(
      ctx.tabId,
      [
        "Use mobile number or email address",
        "Continue with email",
        "Log in",
        "Sign in",
        "Get started",
      ],
      3000
    );
    if (museGateway) {
      await clickElement(ctx.tabId, museGateway);
      await waitTick(WAITS.medium);
    }
    ready = await waitForElement(ctx.tabId, museReadyTargets, WAITS.pollElement);
  }

  if (!ready) {
    throw new Error("Muse email input screen not found");
  }

  if (ready === "Log in or create an account" || ready === "Continue") {
    await waitForElement(
      ctx.tabId,
      ["Mobile number or email", ...EMAIL_INPUT_SELECTORS],
      5000
    );
  }

  const lateCodeScreen = await waitForElement(ctx.tabId, CODE_SCREEN_TARGETS, 500);
  if (lateCodeScreen && !(await isOnEmailScreen(ctx.tabId))) {
    sendLog(`Detected verification code screen (${lateCodeScreen}); skipping email fill.`);
    return;
  }

  await ensureEmailSeated(
    ctx.tabId,
    emailToUse,
    "Mobile number or email"
  );
  await waitTick(WAITS.inputSettle);
  sendLog(`Filled and verified Muse email: ${emailToUse}`);
}

// Step 13: click_continue_muse
async function stepClickContinueMuse(ctx) {
  console.log("[Step 13: click_continue_muse] Clicking Continue on Muse");
  const emailToUse = ctx.email || currentEmail;

  if (!Array.isArray(ctx.preMuseMailIds) && typeof getInboxMailIds === "function" && emailToUse) {
    ctx.preMuseMailIds = await getInboxMailIds(emailToUse, ctx.token || currentEmailToken);
  }

  const preCodeScreen = await waitForElement(ctx.tabId, CODE_SCREEN_TARGETS, 700);
  if (preCodeScreen && !(await isOnEmailScreen(ctx.tabId))) {
    sendLog(`Already on "${preCodeScreen}" screen.`);
    return;
  }

  const continueTargets = [
    "Continue",
    "Next",
    'button[type="submit"]',
    '[role="button"][aria-label*="Continue" i]',
  ];

  for (let cycle = 0; cycle < 3; cycle++) {
    if (ctx.runToken && activeRunToken !== ctx.runToken) throw new Error("Aborted");

    const codeAppeared = await waitForElement(ctx.tabId, CODE_SCREEN_TARGETS, 600);
    if (codeAppeared && !(await isOnEmailScreen(ctx.tabId))) {
      sendLog(`Reached "${codeAppeared}" screen.`);
      return;
    }

    if (emailToUse && (await isOnEmailScreen(ctx.tabId))) {
      const currentVals = await readInputValues(ctx.tabId, EMAIL_INPUT_SELECTORS.join(", "));
      const isSeated = currentVals.some((v) => v.trim() === emailToUse.trim());
      if (!isSeated) {
        sendLog("Muse email got cleared by page refresh; re-filling email before Continue...");
        await ensureEmailSeated(
          ctx.tabId,
          emailToUse,
          "Mobile number or email"
        );
      }
    }

    sendLog(`Clicking "Continue" on Muse (attempt ${cycle + 1}/3)...`);
    const continueBtn = await waitForElement(ctx.tabId, continueTargets, WAITS.pollElement);
    if (!continueBtn) {
      throw new Error('"Continue" button not found on Muse');
    }
    await clickElement(ctx.tabId, continueTargets);

    await waitForTransitionOrScreen(ctx, await getTabUrl(ctx.tabId), CODE_SCREEN_TARGETS, 1800);
    const activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }
    await waitForTabComplete(ctx.tabId, WAITS.pollElement);

    const ready = await waitForElement(
      ctx.tabId,
      CODE_SCREEN_TARGETS,
      cycle < 2 ? 6000 : WAITS.mailPoll
    );
    if (ready && !(await isOnEmailScreen(ctx.tabId))) {
      sendLog(`Reached "${ready}" screen.`);
      return;
    }

    await waitTick(WAITS.short);
  }

  throw new Error('Timed out waiting for "Enter your code to sign up"');
}

const MUSE_WAITLIST_TARGETS = [
  "Join the waiting list for Muse",
  "Join waiting list",
  "Join the waitlist for Muse",
  "Join the waitlist",
  "You're on the waiting list",
  "You've joined the waiting list",
  "isn't available in your country",
  "Muse isn't available in your country",
];

// Step 14: fill_muse_code
async function stepFillMuseCode(ctx) {
  console.log("[Step 14: fill_muse_code] Polling TempMail Plus and confirming OTP code");
  const emailToUse = ctx.email || currentEmail;
  const tokenToUse = ctx.token || currentEmailToken;
  const shouldAbort = () =>
    !globalState.isRunning || (ctx.runToken && activeRunToken !== ctx.runToken);

  const preState = await getMuseVerificationState(ctx.tabId);
  if (preState.onWaitlist) {
    sendLog("Muse waitlist/access screen already reached.");
    return;
  }

  if (!preState.hasEnabledOtpInputs && preState.isLoading) {
    sendLog("Muse confirmation is already loading; waiting for result...");
  } else {
    let code = ctx.museOtpCode;
    if (!code) {
      sendLog(`Polling TempMail Plus for 6-digit verification code (${emailToUse})...`);
      code = await waitForCode(emailToUse, tokenToUse, WAITS.codeTimeout, {
        excludeIds: ctx.preMuseMailIds || [],
        shouldAbort,
      });
      if (shouldAbort()) {
        throw new Error("Aborted");
      }
      if (!code) {
        throw new Error(`Verification code not received within ${WAITS.codeTimeout}ms timeout`);
      }
      ctx.museOtpCode = code;
      sendLog(`Verification code received: ${code}`);
    } else {
      sendLog(`Using received verification code: ${code}`);
    }

    const beforeFillState = await getMuseVerificationState(ctx.tabId);
    if (beforeFillState.onWaitlist) {
      sendLog("Muse waitlist/access screen reached.");
      return;
    }

    if (beforeFillState.hasEnabledOtpInputs) {
      await fillOtpCode(ctx.tabId, code, { verifyDelayMs: 450, maxFillAttempts: 3 });
      await waitTick(600);
    }

    const afterFillState = await getMuseVerificationState(ctx.tabId);
    if (afterFillState.onWaitlist) {
      sendLog("Muse waitlist reached (auto-confirmed).");
      return;
    }

    const submitTargets = ["Confirm", "Verify", "Continue", "Next", 'button[type="submit"]'];
    if (afterFillState.hasEnabledSubmitBtn && !afterFillState.isLoading) {
      try {
        const clickInfo = await clickElement(ctx.tabId, submitTargets, 2000);
        sendLog(`Clicked "${clickInfo.text || "Confirm"}". Waiting for Muse confirmation...`);
      } catch {
        sendLog("Muse verification submitted; waiting for confirmation loading...");
      }
    } else {
      sendLog("Muse verification confirming (loading)... waiting for redirect.");
    }
  }

  const confirmDeadline = Date.now() + 35000;
  let lastClickAt = Date.now();
  let loggedLoading = false;
  let retriedSubmitOnIdle = false;

  while (Date.now() < confirmDeadline) {
    if (shouldAbort()) {
      throw new Error("Aborted");
    }

    const activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }

    const state = await getMuseVerificationState(ctx.tabId);
    if (state.onWaitlist) {
      sendLog("Muse waitlist/access screen detected.");
      return;
    }

    if (state.hasError) {
      ctx.museOtpCode = "";
      throw new Error(`Muse verification error: ${state.errorText || "confirmation failed"}`);
    }

    if (state.isLoading || !state.hasEnabledOtpInputs) {
      if (!loggedLoading) {
        sendLog("Waiting for Muse code confirmation to finish loading...");
        loggedLoading = true;
      }
    } else if (
      !retriedSubmitOnIdle &&
      Date.now() - lastClickAt >= 8000 &&
      state.hasEnabledOtpInputs
    ) {
      retriedSubmitOnIdle = true;
      lastClickAt = Date.now();
      const joinedVals = state.otpValues.join("");
      if (ctx.museOtpCode && !joinedVals.includes(ctx.museOtpCode)) {
        await fillOtpCode(ctx.tabId, ctx.museOtpCode, {
          verifyDelayMs: 350,
          maxFillAttempts: 2,
        });
      }
      if (state.hasEnabledSubmitBtn) {
        try {
          await clickElement(
            ctx.tabId,
            ["Confirm", "Verify", "Continue", "Next", 'button[type="submit"]'],
            2000
          );
          sendLog("Re-clicked Confirm button; waiting for Muse confirmation...");
        } catch {}
      }
    }

    await waitTick(500);
  }

  throw new Error("Timed out waiting for Muse confirmation / waitlist page");
}

// Step 15: waitlist_check
async function stepWaitlistCheck(ctx) {
  console.log("[Step 15: waitlist_check] Checking for Muse waitlist page");
  const fastState = await getMuseVerificationState(ctx.tabId);
  if (fastState.onWaitlist) {
    sendLog("Muse waitlist reached");
    return;
  }

  const matched = await waitForElement(ctx.tabId, MUSE_WAITLIST_TARGETS, WAITS.pollElement);
  if (!matched) {
    const fallbackState = await getMuseVerificationState(ctx.tabId);
    if (fallbackState.onWaitlist) {
      sendLog("Muse waitlist reached");
      return;
    }
    throw new Error("Muse waitlist confirmation text not detected");
  }

  sendLog("Muse waitlist reached");
}

// Step 16: open_2fa_url
async function stepOpen2faUrl(ctx) {
  console.log("[Step 16: open_2fa_url] Navigating to accountscenter.meta.com 2FA");
  const targetUrl = "https://accountscenter.meta.com/password_and_security/two_factor";
  sendLog(`Opening ${targetUrl} ...`);
  const { tabId } = await navigateAndWait(targetUrl, WAITS.long, ctx.tabId);
  currentTabId = tabId;
  ctx.tabId = tabId;
  ensureOverlayInjected(tabId);
  sendLog(`Loaded 2FA settings in tab ${tabId}.`);
}

// Step 17: click_get_started
async function stepClickGetStarted(ctx) {
  console.log("[Step 17: click_get_started] Waiting for Get started / Meta account option");
  const smsAlreadyVisible = await waitForElement(
    ctx.tabId,
    ["Text message (SMS) or WhatsApp", "Text message (SMS)", "SMS"],
    1000
  );
  if (smsAlreadyVisible) {
    sendLog(`Already on 2FA method selection screen ("${smsAlreadyVisible}").`);
    return;
  }

  sendLog('Waiting for "Get started" or Meta account profile...');
  const matched = await waitForElement(
    ctx.tabId,
    [
      "Get started",
      "Set up two-factor authentication",
      "Two-factor authentication",
      "Add extra security to your account",
      'div[role="button"]',
      "button",
    ],
    WAITS.pollElement
  );
  if (!matched) {
    throw new Error('"Get started" / Meta account item not found on 2FA page');
  }

  const label = matched === 'div[role="button"]' || matched === "button" ? "Get started" : matched;
  await clickElement(ctx.tabId, [label, "Get started", "Continue", matched]);
  await waitTick(WAITS.medium);

  const postTargets = [
    "Text message (SMS) or WhatsApp",
    "Text message (SMS)",
    "SMS",
    "Choose your security method",
    "Authentication app",
    "Get started",
  ];
  const postClick = await syncAndWaitForScreen(
    ctx,
    postTargets,
    WAITS.pollElement,
    "2FA security method screen did not load after clicking account/Get started"
  );
  if (postClick === "Get started") {
    await clickElement(ctx.tabId, "Get started");
    await syncAndWaitForScreen(
      ctx,
      ["Text message (SMS) or WhatsApp", "Text message (SMS)", "SMS", "Choose your security method"],
      WAITS.pollElement,
      "2FA security method screen did not load after clicking Get started"
    );
  }
  sendLog(`Progressed through "${matched}".`);
}

// Step 18: click_sms_whatsapp
async function stepClickSmsWhatsapp(ctx) {
  console.log("[Step 18: click_sms_whatsapp] Selecting Text message (SMS) or WhatsApp");
  const targets = [
    "Text message (SMS) or WhatsApp",
    "Text message (SMS)",
    "Text message or WhatsApp",
    "SMS or WhatsApp",
    "SMS",
  ];
  sendLog('Waiting for "Text message (SMS) or WhatsApp"...');
  const matched = await waitForElement(ctx.tabId, targets, WAITS.pollElement);
  if (!matched) {
    throw new Error('Option not found: "Text message (SMS) or WhatsApp"');
  }

  await clickElement(ctx.tabId, matched);
  await waitTick(WAITS.inputSettle);
  sendLog(`Selected "${matched}".`);
}

// Step 19: click_continue_2fa
async function stepClickContinue2fa(ctx) {
  console.log("[Step 19: click_continue_2fa] Clicking Continue on 2FA method");
  const phoneReadyTargets = [
    'input[type="tel"]',
    'input[name*="phone" i]',
    'input[name*="mobile" i]',
    'input[autocomplete="tel"]',
    'input[placeholder*="phone" i]',
    'input[placeholder*="mobile" i]',
    'input[aria-label*="phone" i]',
    'input[aria-label*="mobile" i]',
    "Enter your phone number",
    "Add a phone number",
    "Mobile number",
  ];

  const alreadyPhone = await waitForElement(ctx.tabId, phoneReadyTargets, 600);
  if (alreadyPhone) {
    sendLog(`Phone input already visible (${alreadyPhone}).`);
    return;
  }

  sendLog('Clicking "Continue" on 2FA method...');
  const continueBtn = await waitForElement(
    ctx.tabId,
    ["Continue", "Next", 'button[type="submit"]'],
    WAITS.pollElement
  );
  if (!continueBtn) {
    throw new Error('"Continue" button not found on 2FA method screen');
  }

  await clickElement(ctx.tabId, ["Continue", "Next", 'button[type="submit"]']);
  await waitTick(WAITS.medium);

  const phoneReady = await syncAndWaitForScreen(
    ctx,
    phoneReadyTargets,
    WAITS.pollElement,
    "Phone number entry screen did not load after 2FA method Continue"
  );
  sendLog(`Phone number screen loaded (${phoneReady}).`);
}

// Step 20: fill_phone_2fa
async function stepFillPhone2fa(ctx) {
  console.log("[Step 20: fill_phone_2fa] Generating and filling international 2FA phone number");
  const countryCode = await resolveConfiguredCountry(ctx);
  const countryConfig = COUNTRY_2FA_CONFIGS[countryCode] || COUNTRY_2FA_CONFIGS.BD;
  const nationalPhone = ctx.phone2faNational || generatePhoneNumberForCountry(countryCode);

  const phoneSelectors = [
    'input[type="tel"]',
    'input[name*="phone" i]',
    'input[name*="mobile" i]',
    'input[autocomplete="tel"]',
    'input[placeholder*="phone" i]',
    'input[placeholder*="mobile" i]',
    'input[aria-label*="phone" i]',
    'input[aria-label*="mobile" i]',
    'input[inputmode="tel"]',
    'input[inputmode="numeric"]',
    'input[type="text"]',
  ];

  const matchedSelector = await waitForElement(ctx.tabId, phoneSelectors, WAITS.pollElement);
  if (!matchedSelector) {
    throw new Error("2FA phone number input field not found");
  }

  let pickerRes = { hasPicker: false, selected: false };
  if (countryCode !== "BD" && typeof selectPhoneCountryOnPage === "function") {
    try {
      pickerRes = await selectPhoneCountryOnPage(ctx.tabId, countryConfig);
      if (pickerRes && pickerRes.selected) {
        sendLog(`Selected 2FA country on page: ${countryConfig.name} (${countryConfig.dialCode}).`);
      } else if (pickerRes && pickerRes.hasPicker) {
        sendLog(
          `Country picker detected for ${countryConfig.name} (${countryConfig.dialCode}); continuing with phone fill.`
        );
      }
    } catch (err) {
      sendLog(`Country picker check note: ${err && err.message ? err.message : String(err)}`);
    }
  }

  const phoneToFill =
    countryCode === "BD"
      ? nationalPhone
      : pickerRes && pickerRes.hasPicker
      ? nationalPhone
      : `${countryConfig.dialCode}${nationalPhone}`;

  currentPhone2fa = phoneToFill;
  ctx.phone2fa = phoneToFill;
  ctx.phone2faNational = nationalPhone;
  ctx.phone2faCountry = countryCode;

  sendLog(
    `Generated 2FA number (${countryConfig.code} ${countryConfig.dialCode}): ${phoneToFill}`
  );

  await fillInput(
    ctx.tabId,
    matchedSelector,
    phoneToFill,
    countryCode === "BD" ? undefined : { matchDigitsOnly: true }
  );
  await waitTick(WAITS.inputSettle);
  sendLog(`Filled 2FA phone (${countryConfig.code}): ${phoneToFill}`);

  const nextTargets = ["Next", "Continue", 'button[type="submit"]'];
  const nextBtn = await waitForElement(ctx.tabId, nextTargets, WAITS.pollElement);
  if (!nextBtn) {
    throw new Error('"Next" button not found on 2FA phone screen');
  }

  await clickElement(ctx.tabId, nextTargets);
  await waitTick(WAITS.medium);

  const confirmOrNextTargets = [
    "Enter confirmation code",
    "Enter the 6-digit code",
    "Enter the code",
    "Confirmation code",
    "Check your messages",
    "We sent a code",
    'input[autocomplete="one-time-code"]',
    'input[name*="code" i]',
  ];
  await syncAndWaitForScreen(
    ctx,
    confirmOrNextTargets,
    WAITS.pollElement,
    "2FA SMS code confirmation screen did not appear after clicking Next"
  );
  sendLog("2FA confirmation screen reached.");
}

// Step 21: click_next_2fa
async function stepNext(ctx) {
  console.log("[Step 21: click_next_2fa] Checking for Next / Continue on 2FA confirmation");
  await waitTick(WAITS.short);
  const matched = await waitForElement(
    ctx.tabId,
    ["Next", "Continue", "Done"],
    1500
  );
  if (matched) {
    await clickElement(ctx.tabId, matched).catch(() => {});
    await waitTick(WAITS.medium);
    sendLog(`Clicked "${matched}" on 2FA confirmation.`);
  } else {
    sendLog("2FA number submitted; proceeding to Contact Points.");
  }
}

// Step 22: open_contact_points
async function stepOpenContactPoints(ctx) {
  console.log("[Step 22: open_contact_points] Navigating to Contact Information");
  const targetUrl = "https://accountscenter.meta.com/personal_info/contact_points";
  sendLog(`Opening ${targetUrl} ...`);
  const { tabId } = await navigateAndWait(targetUrl, WAITS.long, ctx.tabId);
  currentTabId = tabId;
  ctx.tabId = tabId;
  ensureOverlayInjected(tabId);
  sendLog(`Loaded Contact Points in tab ${tabId}.`);
}

// Step 23: click_add_contact
async function stepClickAddContact(ctx) {
  console.log("[Step 23: click_add_contact] Clicking Add new contact");
  const addMobileAlreadyVisible = await waitForElement(
    ctx.tabId,
    ["Add mobile number", "Add a mobile number", "Add phone number"],
    800
  );
  if (addMobileAlreadyVisible) {
    sendLog(`Already on contact type selection ("${addMobileAlreadyVisible}").`);
    return;
  }

  const targets = [
    "Add new contact",
    "Add a new contact",
    "Add contact",
    "Add phone number or email",
  ];
  sendLog('Waiting for "Add new contact"...');
  const matched = await waitForElement(ctx.tabId, targets, WAITS.pollElement);
  if (!matched) {
    throw new Error('Button not found: "Add new contact"');
  }

  await clickElement(ctx.tabId, matched);
  await waitTick(WAITS.medium);

  await syncAndWaitForScreen(
    ctx,
    ["Add mobile number", "Add a mobile number", "Add phone number", "Add email"],
    WAITS.pollElement,
    '"Add mobile number" option did not appear after clicking "Add new contact"'
  );
  sendLog(`Clicked "${matched}".`);
}

// Step 24: click_add_mobile
async function stepClickAddMobile(ctx) {
  console.log("[Step 24: click_add_mobile] Clicking Add mobile number");
  const targets = [
    "Add mobile number",
    "Add a mobile number",
    "Add phone number",
    "Mobile number",
  ];
  sendLog('Waiting for "Add mobile number"...');
  const matched = await waitForElement(ctx.tabId, targets, WAITS.pollElement);
  if (!matched) {
    throw new Error('Option not found: "Add mobile number"');
  }

  await clickElement(ctx.tabId, matched);
  await waitTick(WAITS.medium);

  const phoneReadyTargets = [
    "Add a mobile number",
    "Enter mobile number",
    "Enter a mobile number",
    'input[type="tel"]',
    'input[name*="phone" i]',
    'input[name*="mobile" i]',
    'input[autocomplete="tel"]',
    'input[placeholder*="mobile" i]',
    'input[placeholder*="phone" i]',
    'input[aria-label*="mobile" i]',
    'input[aria-label*="phone" i]',
    'input[type="text"]',
  ];
  await syncAndWaitForScreen(
    ctx,
    phoneReadyTargets,
    WAITS.pollElement,
    "Mobile number input screen did not appear"
  );
  sendLog(`Selected "${matched}".`);
}

// Step 25: fill_phone_contact
async function stepFillPhoneContact(ctx) {
  console.log("[Step 25: fill_phone_contact] Re-entering phone number and clicking Next");
  const countryCode = await resolveConfiguredCountry(ctx);
  const countryConfig = COUNTRY_2FA_CONFIGS[countryCode] || COUNTRY_2FA_CONFIGS.BD;
  const rawStoredPhone =
    ctx.phone2faNational || ctx.phone2fa || currentPhone2fa || "";
  if (!rawStoredPhone) {
    throw new Error("No 2FA phone number saved to fill into Contact Points");
  }

  const shouldAbort = () =>
    !globalState.isRunning || (ctx.runToken && activeRunToken !== ctx.runToken);

  const phoneSelectors = [
    'input[type="tel"]',
    'input[name*="phone" i]',
    'input[name*="mobile" i]',
    'input[autocomplete="tel"]',
    'input[placeholder*="mobile" i]',
    'input[placeholder*="phone" i]',
    'input[aria-label*="mobile" i]',
    'input[aria-label*="phone" i]',
    'input[inputmode="tel"]',
    'input[inputmode="numeric"]',
    'input[type="text"]',
  ];

  const combinedSelector = phoneSelectors.slice(0, 10).join(", ");
  const labelTargets = [
    "Enter mobile number",
    "Enter a mobile number",
    "Mobile number",
    "Phone number",
  ];

  const matchedTarget = await waitForElement(
    ctx.tabId,
    [...phoneSelectors, ...labelTargets],
    WAITS.pollElement
  );
  if (!matchedTarget) {
    throw new Error("Contact Point phone input field not found");
  }

  let pickerRes = { hasPicker: false, selected: false };
  if (countryCode !== "BD" && typeof selectPhoneCountryOnPage === "function") {
    try {
      pickerRes = await selectPhoneCountryOnPage(ctx.tabId, countryConfig);
      if (pickerRes && pickerRes.selected) {
        sendLog(
          `Selected Contact Point country: ${countryConfig.name} (${countryConfig.dialCode}).`
        );
      }
    } catch (err) {
      sendLog(`Contact country picker note: ${err && err.message ? err.message : String(err)}`);
    }
  }

  const nationalDigits = String(ctx.phone2faNational || rawStoredPhone).replace(/\D/g, "");
  const phone =
    countryCode === "BD"
      ? String(rawStoredPhone)
      : pickerRes && pickerRes.hasPicker
      ? String(ctx.phone2faNational || rawStoredPhone)
      : String(rawStoredPhone).startsWith("+")
      ? String(rawStoredPhone)
      : `${countryConfig.dialCode}${ctx.phone2faNational || rawStoredPhone}`;

  const fillOpts = countryCode === "BD" ? undefined : { matchDigitsOnly: true };

  if (phoneSelectors.includes(matchedTarget)) {
    await fillInput(ctx.tabId, matchedTarget, phone, fillOpts);
  } else {
    await fillInputNearLabel(ctx.tabId, matchedTarget, combinedSelector, phone, fillOpts);
  }

  const isPhoneMatchesVal = (val) => {
    const trimmed = String(val || "").trim();
    if (trimmed === phone) return true;
    if (countryCode !== "BD" && nationalDigits) {
      return trimmed.replace(/\D/g, "").endsWith(nationalDigits);
    }
    return false;
  };

  let vals = await readInputValues(ctx.tabId, `${combinedSelector}, input[type="text"]`);
  if (!vals.some(isPhoneMatchesVal)) {
    await fillInputNearLabel(ctx.tabId, "Enter mobile number", combinedSelector, phone, fillOpts);
  }
  await waitTick(WAITS.inputSettle);
  sendLog(`Filled Contact Point phone (${countryConfig.code}): ${phone}`);

  const initialUrl = await getTabUrl(ctx.tabId);
  const nextTargets = ["Next", "Continue", "Save", 'button[type="submit"]'];
  const nextBtn = await waitForElement(ctx.tabId, nextTargets, WAITS.pollElement);
  if (!nextBtn) {
    throw new Error('"Next" button not found on Contact Point phone screen');
  }

  const verifyVals = await readInputValues(ctx.tabId, `${combinedSelector}, input[type="text"]`);
  if (!verifyVals.some(isPhoneMatchesVal)) {
    sendLog("Contact phone field cleared before Next; re-filling...");
    await fillInputNearLabel(ctx.tabId, "Enter mobile number", combinedSelector, phone, fillOpts);
    await waitTick(250);
  }

  await clickElement(ctx.tabId, nextTargets);
  sendLog('Clicked "Next" on Contact Point phone; verifying submission...');

  const confirmDeadline = Date.now() + 25000;
  let lastClickAt = Date.now();
  let retriedNext = false;
  let loggedLoading = false;

  while (Date.now() < confirmDeadline) {
    if (shouldAbort()) {
      throw new Error("Aborted");
    }

    const activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }

    const state = await getContactPhoneSubmitState(ctx.tabId, initialUrl);
    if (state.onConfirmScreen || state.movedOff) {
      sendLog(
        state.onConfirmScreen
          ? "Contact Point SMS confirmation screen reached."
          : "Contact Point phone submitted and page transitioned."
      );
      return;
    }

    if (state.hasError) {
      throw new Error(`Contact phone submission error: ${state.errorText || "rejected by Meta"}`);
    }

    if (state.isLoading || (state.hasTelInput && !state.hasEnabledNextBtn)) {
      if (!loggedLoading) {
        sendLog("Contact Point submission loading...");
        loggedLoading = true;
      }
    } else if (!retriedNext && Date.now() - lastClickAt >= 7000 && state.hasTelInput) {
      retriedNext = true;
      lastClickAt = Date.now();
      const postVals = await readInputValues(ctx.tabId, `${combinedSelector}, input[type="text"]`);
      if (!postVals.some(isPhoneMatchesVal)) {
        await fillInputNearLabel(ctx.tabId, "Enter mobile number", combinedSelector, phone, fillOpts);
        await waitTick(250);
      }
      if (state.hasEnabledNextBtn) {
        try {
          await clickElement(ctx.tabId, nextTargets, 2000);
          sendLog('Re-clicked "Next" on Contact Point phone; waiting...');
        } catch {}
      }
    }

    await waitTick(450);
  }

  throw new Error("Timed out waiting for Contact Point phone confirmation after clicking Next");
}

async function ensureOnContactInfoPageForDelete(ctx) {
  const curUrl = await getTabUrl(ctx.tabId);
  const alreadyOnContactInfo =
    /accountscenter\.meta\.com\/personal_info\/contact_points/i.test(curUrl || "") ||
    Boolean(
      await waitForElement(
        ctx.tabId,
        ["Contact info", "Add new contact"],
        800
      )
    );

  if (!alreadyOnContactInfo) {
    const targetUrl = "https://accountscenter.meta.com/personal_info/contact_points";
    sendLog(`Navigating to ${targetUrl} to delete email address...`);
    const { tabId } = await navigateAndWait(targetUrl, WAITS.long, ctx.tabId);
    currentTabId = tabId;
    ctx.tabId = tabId;
    ensureOverlayInjected(tabId);
  }
}

const DELETE_EMAIL_OPTION_TARGETS = [
  "Delete email",
  "Delete email address",
  "Remove email",
  "Remove email address",
];

// Step 26a: click_email_contact
async function stepClickEmailContact(ctx) {
  console.log("[Step 26a: click_email_contact] Opening email entry in Contact info");
  const emailToDelete = (ctx.email || currentEmail || "").trim();
  if (!emailToDelete) {
    sendLog("No email address recorded in context; skipping email deletion.");
    return;
  }

  await ensureOnContactInfoPageForDelete(ctx);

  const alreadyOnDeleteOption = await waitForElement(
    ctx.tabId,
    [...DELETE_EMAIL_OPTION_TARGETS, "Manage visibility"],
    900
  );
  if (alreadyOnDeleteOption) {
    sendLog(`Already on email management screen ("${alreadyOnDeleteOption}").`);
    return;
  }

  const emailTargets = [
    emailToDelete,
    emailToDelete.toLowerCase(),
    "@",
  ];
  sendLog(`Waiting for email "${emailToDelete}" in Contact info...`);
  const matched = await waitForElement(ctx.tabId, emailTargets, WAITS.pollElement);
  if (!matched) {
    throw new Error(`Email "${emailToDelete}" not found on Contact info page`);
  }

  await clickElement(ctx.tabId, matched);
  await waitTick(WAITS.medium);

  await syncAndWaitForScreen(
    ctx,
    [...DELETE_EMAIL_OPTION_TARGETS, "Manage visibility"],
    WAITS.pollElement,
    '"Delete email" / "Delete email address" option did not appear after clicking email'
  );
  sendLog(`Selected email "${emailToDelete}" in Contact info.`);
}

// Step 26b: click_delete_email_option
async function stepClickDeleteEmailOption(ctx) {
  console.log("[Step 26b: click_delete_email_option] Clicking Delete email / Delete email address");
  const emailToDelete = (ctx.email || currentEmail || "").trim();
  if (!emailToDelete) {
    return;
  }

  const alreadyModal = await waitForElement(
    ctx.tabId,
    [
      "Delete email?",
      "Delete email address?",
      "For your security, please re-enter your password",
      "Email address deleted",
      "Email deleted",
    ],
    800
  );
  if (alreadyModal) {
    sendLog(`Already on "${alreadyModal}" prompt.`);
    return;
  }

  sendLog('Waiting for "Delete email" / "Delete email address"...');
  const matched = await waitForElement(ctx.tabId, DELETE_EMAIL_OPTION_TARGETS, WAITS.pollElement);
  if (!matched) {
    throw new Error('"Delete email" / "Delete email address" option not found');
  }

  await clickElement(ctx.tabId, [matched, ...DELETE_EMAIL_OPTION_TARGETS]);
  await waitTick(WAITS.medium);

  await syncAndWaitForScreen(
    ctx,
    [
      "Delete email?",
      "Delete email address?",
      "Delete",
      "For your security, please re-enter your password",
      'input[type="password"]',
      "Email address deleted",
      "Email deleted",
    ],
    WAITS.pollElement,
    "Delete email confirmation prompt did not appear"
  );
  sendLog(`Clicked "${matched}".`);
}

// Step 26c: confirm_delete_email
async function stepConfirmDeleteEmail(ctx) {
  console.log("[Step 26c: confirm_delete_email] Confirming email deletion & re-entering password if prompted");
  const emailToDelete = (ctx.email || currentEmail || "").trim();
  if (!emailToDelete) {
    return;
  }

  const passwordToUse = await resolveConfiguredPassword(ctx);
  const shouldAbort = () =>
    !globalState.isRunning || (ctx.runToken && activeRunToken !== ctx.runToken);

  let clickedInitialDelete = false;
  let enteredSecurityPassword = false;
  let clickedFinalDelete = false;
  const deadline = Date.now() + 30000;

  while (Date.now() < deadline) {
    if (shouldAbort()) {
      throw new Error("Aborted");
    }

    const activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }

    const deletedBanner = await waitForElement(
      ctx.tabId,
      ["Email address deleted", "Email deleted"],
      350
    ).catch(() => null);
    if (deletedBanner) {
      ctx.emailDeleted = true;
      sendLog(`Deleted email address (${emailToDelete}) from Meta account.`);
      return;
    }

    const hasSecurityPrompt = await waitForElement(
      ctx.tabId,
      [
        "For your security, please re-enter your password",
        'input[type="password"]',
        'input[name="password"]',
      ],
      350
    ).catch(() => null);

    if (hasSecurityPrompt && !enteredSecurityPassword) {
      sendLog("Re-entering account password for security verification...");
      const passFilled = await fillPasswordFieldIfVisible(ctx, 3000);
      if (!passFilled.filled) {
        await fillInput(ctx.tabId, PASSWORD_INPUT_SELECTORS.join(", "), passwordToUse, {
          verifyDelayMs: 400,
          maxFillAttempts: 3,
        });
      }
      await waitTick(WAITS.inputSettle);
      await clickElement(ctx.tabId, ["Continue", "Next", 'button[type="submit"]'], 2500);
      enteredSecurityPassword = true;
      await waitTick(WAITS.medium);
      continue;
    }

    const hasDeleteModal = await waitForElement(
      ctx.tabId,
      ["Delete email?", "Delete email address?"],
      350
    ).catch(() => null);

    if (hasDeleteModal) {
      if (!clickedInitialDelete) {
        sendLog('Confirming email deletion ("Delete")...');
        await clickElement(ctx.tabId, ["Delete"], 2500);
        clickedInitialDelete = true;
        await waitTick(WAITS.medium);
        continue;
      }
      if (enteredSecurityPassword && !clickedFinalDelete) {
        sendLog('Clicking final "Delete" after password verification...');
        await clickElement(ctx.tabId, ["Delete"], 2500);
        clickedFinalDelete = true;
        await waitTick(WAITS.medium);
        continue;
      }
    }

    await waitTick(450);
  }

  if (clickedInitialDelete || clickedFinalDelete) {
    ctx.emailDeleted = true;
    sendLog(`Email deletion submitted for ${emailToDelete}; proceeding to post-delete login.`);
    return;
  }

  throw new Error("Timed out confirming email deletion on Contact info");
}

async function clickAccountPickerCardInTab(tabId, phoneHint = "") {
  if (!tabId || !chrome.scripting || typeof chrome.scripting.executeScript !== "function") {
    return false;
  }
  const results = await chrome.scripting
    .executeScript({
      target: { tabId },
      func: (hintDigits) => {
        const isVisible = (el) => {
          if (!el) return false;
          const style = window.getComputedStyle(el);
          if (!style || style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity) === 0) {
            return false;
          }
          const rect = el.getBoundingClientRect();
          return rect.width > 40 && rect.height > 24;
        };

        const fireClickSequence = (el) => {
          const rect = el.getBoundingClientRect();
          const cx = rect.left + rect.width / 2;
          const cy = rect.top + rect.height / 2;
          const opts = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0 };
          try {
            el.dispatchEvent(new PointerEvent("pointerdown", opts));
          } catch {}
          el.dispatchEvent(new MouseEvent("mousedown", opts));
          try {
            el.dispatchEvent(new PointerEvent("pointerup", opts));
          } catch {}
          el.dispatchEvent(new MouseEvent("mouseup", opts));
          el.click();
        };

        const heading = Array.from(document.querySelectorAll("h1, h2, h3, div, span")).find(
          (el) => isVisible(el) && /Log in with your Meta Account/i.test((el.innerText || "").trim())
        );
        const headingRect = heading ? heading.getBoundingClientRect() : null;

        const candidates = Array.from(
          document.querySelectorAll('[role="button"], button, a, div')
        ).filter((el) => {
          if (!isVisible(el)) return false;
          const rect = el.getBoundingClientRect();
          if (rect.width < 160 || rect.width > window.innerWidth * 0.98) return false;
          if (rect.height < 42 || rect.height > 170) return false;
          if (headingRect && rect.top <= headingRect.bottom) return false;
          const txt = (el.innerText || "").trim();
          if (!txt) return false;
          if (/Use another account|Log in with your Meta Account|^Meta$/i.test(txt)) return false;
          return (
            /\+\d/.test(txt) ||
            /\*{2,}/.test(txt) ||
            (hintDigits && txt.replace(/\D/g, "").includes(hintDigits)) ||
            Boolean(el.querySelector("svg"))
          );
        });

        candidates.sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
        const target = candidates[0];
        if (!target) return false;

        fireClickSequence(target);
        return true;
      },
      args: [phoneHint],
    })
    .catch(() => []);

  return Boolean(results && results[0] && results[0].result);
}

// Step 26d: relogin_after_delete
async function stepReloginAfterDelete(ctx) {
  console.log("[Step 26d: relogin_after_delete] Handling post-delete reload, profile select, Enter password instead & Log in");
  const emailToDelete = (ctx.email || currentEmail || "").trim();
  if (!emailToDelete && !ctx.emailDeleted) {
    return;
  }

  const passwordToUse = await resolveConfiguredPassword(ctx);
  const shouldAbort = () =>
    !globalState.isRunning || (ctx.runToken && activeRunToken !== ctx.runToken);

  let clickedProfileCard = false;
  let profileCardClicks = 0;
  let clickedEnterPasswordInstead = false;
  let submittedPasswordLogin = false;
  const deadline = Date.now() + 45000;

  while (Date.now() < deadline) {
    if (shouldAbort()) {
      throw new Error("Aborted");
    }

    const activeId = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
    if (activeId) {
      ctx.tabId = activeId;
      currentTabId = activeId;
    }

    const curUrl = await getTabUrl(ctx.tabId);
    const onAccountHome =
      /accountscenter\.meta\.com\/home/i.test(curUrl || "") ||
      Boolean(
        await waitForElement(
          ctx.tabId,
          ["Manage your settings across your profiles", "1 profile", "More from Meta"],
          300
        ).catch(() => null)
      );

    if (onAccountHome && submittedPasswordLogin) {
      ctx.email = "";
      currentEmail = "";
      sendLog("Logged back into Meta account after email deletion; account home reached.");
      return;
    }

    // 1. If error/unavailable page shows after email deletion, click Reload page
    const errorPage = await waitForElement(
      ctx.tabId,
      [
        "This page isn't available right now",
        "Reload page",
        "Try reloading this page",
      ],
      300
    ).catch(() => null);

    if (errorPage) {
      const reloadBtn = await waitForElement(ctx.tabId, ["Reload page", "Reload"], 600).catch(
        () => null
      );
      if (reloadBtn) {
        sendLog('Error page after email deletion; clicking "Reload page"...');
        await clickElement(ctx.tabId, ["Reload page", "Reload"], 2000).catch(() => {});
      } else {
        sendLog("Error page after email deletion; reloading tab...");
        if (ctx.tabId && chrome.tabs && typeof chrome.tabs.reload === "function") {
          await withTimeout(chrome.tabs.reload(ctx.tabId), 2500, null).catch(() => {});
        }
      }
      await waitTick(1200);
      continue;
    }

    // 2. On "Enter your password" screen: fill password & click "Log in"
    const hasPasswordInput = await waitForElement(
      ctx.tabId,
      [
        "Enter your password",
        'input[type="password"]',
        'input[name="password"]',
      ],
      300
    ).catch(() => null);

    if (hasPasswordInput && !submittedPasswordLogin) {
      sendLog('On "Enter your password" screen; filling password and clicking "Log in"...');
      const passRes = await fillPasswordFieldIfVisible(ctx, 2500).catch(() => ({ filled: false }));
      if (!passRes.filled) {
        await fillInput(ctx.tabId, PASSWORD_INPUT_SELECTORS.join(", "), passwordToUse, {
          verifyDelayMs: 350,
          maxFillAttempts: 3,
        });
      }
      await waitTick(WAITS.inputSettle);
      await clickElement(
        ctx.tabId,
        ["Log in", "Login", "Continue", 'button[type="submit"]'],
        2500
      );
      submittedPasswordLogin = true;
      await waitTick(1500);
      continue;
    }

    // 3. On "Check your mobile phone" code screen: click "Enter password instead"
    const hasEnterPasswordInstead = await waitForElement(
      ctx.tabId,
      ["Enter password instead"],
      300
    ).catch(() => null);

    if (hasEnterPasswordInstead && !clickedEnterPasswordInstead) {
      sendLog('Clicking "Enter password instead"...');
      await clickElement(ctx.tabId, ["Enter password instead"], 2000);
      clickedEnterPasswordInstead = true;
      await waitTick(WAITS.medium);
      continue;
    }

    // 4. On "Log in with your Meta Account" screen: click the phone/account profile card
    const hasAccountPicker = await waitForElement(
      ctx.tabId,
      ["Log in with your Meta Account", "Use another account"],
      300
    ).catch(() => null);

    if (hasAccountPicker && profileCardClicks < 3) {
      const nationalPhone = String(ctx.phone2faNational || "").replace(/\D/g, "");
      const phoneHint = nationalPhone ? nationalPhone.slice(-2) : "";
      sendLog('Selecting Meta account profile card on "Log in with your Meta Account"...');
      const directClicked = await clickAccountPickerCardInTab(ctx.tabId, phoneHint);
      if (!directClicked) {
        const profileTargets = [
          ...(phoneHint ? [phoneHint] : []),
          "+",
          "*",
          "1 profile",
          "Meta AI",
          'div[role="button"]',
        ];
        await clickElement(ctx.tabId, profileTargets, 2000).catch(() => {});
      }
      clickedProfileCard = true;
      profileCardClicks += 1;
      await waitTick(1200);
      continue;
    }

    if (onAccountHome && !submittedPasswordLogin && !hasAccountPicker && !hasEnterPasswordInstead) {
      ctx.email = "";
      currentEmail = "";
      sendLog("Account home active after email deletion; continuing to save & clear.");
      return;
    }

    await waitTick(450);
  }

  if (submittedPasswordLogin || clickedEnterPasswordInstead || clickedProfileCard) {
    ctx.email = "";
    currentEmail = "";
    sendLog("Completed post-delete login flow; proceeding to save & clear session.");
    return;
  }

  throw new Error("Timed out on post-delete Meta login flow");
}

// Step 27: save_credentials
async function stepSaveCredentials(ctx) {
  console.log("[Step 27: save_credentials] Saving credentials to chrome.storage.local");
  const countryCode = normalizeCountryCode(
    ctx.phone2faCountry || ctx.countryCode || currentCountryCode
  );
  const countryConfig = COUNTRY_2FA_CONFIGS[countryCode] || COUNTRY_2FA_CONFIGS.BD;
  const savedPhone =
    countryCode === "BD"
      ? ctx.phone2fa || currentPhone2fa || ""
      : ctx.phone2faNational
      ? `${countryConfig.dialCode}${ctx.phone2faNational}`
      : ctx.phone2fa || currentPhone2fa || "";

  const record = {
    email: ctx.emailDeleted ? "" : ctx.email || currentEmail || "",
    password: ctx.password || currentAccountPassword || "",
    username: ctx.username || currentUsername || "",
    dob: ctx.dob || currentDob || { month: 6, day: 15, year: 1999 },
    phone: savedPhone,
    country: countryCode,
    createdAt: new Date().toISOString(),
  };

  if (!record.phone && !record.email) {
    throw new Error("Cannot save credentials: account identifier is missing");
  }

  const stored = await chrome.storage.local.get(["savedAccounts", "savedCredentials"]);
  const baseList =
    Array.isArray(stored.savedAccounts) && stored.savedAccounts.length > 0
      ? stored.savedAccounts
      : Array.isArray(stored.savedCredentials)
        ? stored.savedCredentials
        : [];
  const existingList = baseList.slice();
  const existingIdx = existingList.findIndex(
    (item) =>
      item &&
      ((record.email && item.email && item.email === record.email) ||
        (record.phone && item.phone && item.phone === record.phone))
  );
  if (existingIdx >= 0) {
    existingList[existingIdx] = record;
  } else {
    existingList.push(record);
  }

  await chrome.storage.local.set({
    savedAccounts: existingList,
    savedCredentials: existingList,
    latestCredentials: record,
  });

  const credPayload = {
    type: "credentialsUpdated",
    savedCount: existingList.length,
    latestCredentials: record,
  };
  chrome.runtime.sendMessage(credPayload).catch(() => {});
  if (currentTabId && chrome.tabs && typeof chrome.tabs.sendMessage === "function") {
    chrome.tabs.sendMessage(currentTabId, credPayload).catch(() => {});
  }

  sendLog(
    `Credentials saved (#${existingList.length}): ${record.email || "email-deleted"} | ${record.username} | ${record.country} ${record.phone}`
  );
  broadcastState();
}

// Step 28: clear_and_next
async function stepClearAndNext(ctx) {
  console.log("[Step 28: clear_and_next] Clearing browser, cookies, and opening fresh tab/session");
  sendLog("Clearing browser data & cookies and resetting session...");

  const oldTabId = ctx.tabId;

  await clearBrowserSession(ctx, { silent: false }).catch(() => {});
  await applySessionNetworkProfile(false).catch(() => false);

  if (chrome.tabs && typeof chrome.tabs.create === "function") {
    try {
      const freshTab = await withTimeout(
        chrome.tabs.create({ url: "about:blank", active: true }),
        2500,
        null
      );
      if (freshTab && freshTab.id) {
        ctx.tabId = freshTab.id;
        currentTabId = freshTab.id;
        if (oldTabId && oldTabId !== freshTab.id && typeof chrome.tabs.remove === "function") {
          await withTimeout(chrome.tabs.remove(oldTabId), 1500, null).catch(() => {});
        }
      }
    } catch {}
  }

  await prepareFreshBrowserSession(ctx).catch(() => {});

  currentEmail = "";
  currentEmailToken = "";
  currentUsername = "";
  currentDob = { month: 6, day: 15, year: 1999 };
  currentPhone2fa = "";

  globalState.taskCount += 1;
  broadcastState(true);
  sendLog(
    `Cycle #${globalState.taskCount} completed — browser & cookies wiped, fresh browser tab ready!`
  );

  const cooldownMs = randomInt(WAITS.cooldownMinMs, WAITS.cooldownMaxMs);
  await interruptibleSleep(cooldownMs, ctx.runToken, "Cooling down before next cycle");
}

const stepHandlers = {
  open_meta: stepOpenMeta,
  click_login: stepClickLogin,
  click_mobile_option: stepClickMobileOption,
  fill_email: stepFillEmail,
  click_continue_meta: stepClickContinueMeta,
  fill_dob_password: stepFillDobPassword,
  click_continue_meta2: stepClickContinueMeta2,
  fill_username: stepFillUsername,
  click_continue_meta3: stepClickContinueMeta3,
  confirm_account_check: stepConfirmAccountCheck,
  open_muse: stepOpenMuse,
  fill_muse_email: stepFillMuseEmail,
  click_continue_muse: stepClickContinueMuse,
  fill_muse_code: stepFillMuseCode,
  waitlist_check: stepWaitlistCheck,
  open_2fa_url: stepOpen2faUrl,
  click_get_started: stepClickGetStarted,
  click_sms_whatsapp: stepClickSmsWhatsapp,
  click_continue_2fa: stepClickContinue2fa,
  fill_phone_2fa: stepFillPhone2fa,
  click_next_2fa: stepNext,
  open_contact_points: stepOpenContactPoints,
  click_add_contact: stepClickAddContact,
  click_add_mobile: stepClickAddMobile,
  fill_phone_contact: stepFillPhoneContact,
  click_email_contact: stepClickEmailContact,
  click_delete_email_option: stepClickDeleteEmailOption,
  confirm_delete_email: stepConfirmDeleteEmail,
  relogin_after_delete: stepReloginAfterDelete,
  save_credentials: stepSaveCredentials,
  clear_and_next: stepClearAndNext,
};

let keepAlivePort = null;
let keepAliveInterval = null;
const KEEP_ALIVE_ALARM = "meta-ai-auto-task-keepalive";
let consecutiveRateLimits = 0;

function startKeepAlive() {
  if (keepAliveInterval) return;

  keepAliveInterval = setInterval(() => {
    if (!globalState.isRunning) return;
    chrome.runtime.getPlatformInfo(() => {});
  }, 20000);

  if (chrome.alarms && typeof chrome.alarms.create === "function") {
    chrome.alarms.create(KEEP_ALIVE_ALARM, { periodInMinutes: 0.5 });
  }
}

function stopKeepAlive() {
  if (keepAliveInterval) {
    clearInterval(keepAliveInterval);
    keepAliveInterval = null;
  }
  if (chrome.alarms && typeof chrome.alarms.clear === "function") {
    chrome.alarms.clear(KEEP_ALIVE_ALARM).catch(() => {});
  }
}

async function persistWorkerSession(isRunning, resetStartTime = false) {
  try {
    const data = {
      workerState: { ...globalState, isRunning: Boolean(isRunning) },
      currentTabId,
    };
    if (resetStartTime) {
      data.workerStartTime = null;
    } else if (isRunning) {
      const existing = await chrome.storage.local.get(["workerStartTime"]);
      if (!existing.workerStartTime) {
        data.workerStartTime = Date.now();
      }
    }
    await chrome.storage.local.set(data);
  } catch {}
}

function isRateLimitErrorMessage(errMsg) {
  return /rate limit|429|temporarily blocked|too many requests|action blocked/i.test(
    String(errMsg || "")
  );
}

async function executeStepWithRetry(stepName, ctx) {
  const handler = stepHandlers[stepName];
  if (!handler) {
    throw new Error(`No handler defined for step: ${stepName}`);
  }

  let lastError = null;
  for (let attempt = 0; attempt <= MAX_STEP_RETRIES; attempt++) {
    if (!globalState.isRunning || activeRunToken !== ctx.runToken) {
      throw new Error("Aborted");
    }

    try {
      if (attempt > 0) {
        const delayMs = 600 * attempt + randomInt(100, 350);
        sendLog(`Retrying step "${stepName}" (${attempt}/${MAX_STEP_RETRIES}) in ${delayMs}ms...`);
        await waitTick(delayMs);
        if (!globalState.isRunning || activeRunToken !== ctx.runToken) {
          throw new Error("Aborted");
        }
        const refreshedTab = await syncActiveTabId(ctx.tabId, { stickToPreferred: true });
        if (refreshedTab) {
          ctx.tabId = refreshedTab;
          currentTabId = refreshedTab;
        }
      }

      if (ctx.tabId && stepName !== "open_meta" && stepName !== "clear_and_next") {
        const rateStatus = await detectRateLimitOrBlock(ctx.tabId);
        if (rateStatus && rateStatus.accessDenied) {
          throw new Error(`ACCESS_DENIED_RESET:${rateStatus.reason || "access denied"}`);
        }
        if (rateStatus && rateStatus.limited) {
          throw new Error(`Rate limit detected on Meta (${rateStatus.reason})`);
        }
      }

      await handler(ctx);
      consecutiveRateLimits = 0;
      return;
    } catch (err) {
      lastError = err;
      const msg = err && err.message ? err.message : String(err);

      if (
        !globalState.isRunning ||
        activeRunToken !== ctx.runToken ||
        msg === "Aborted" ||
        msg.startsWith("PASSWORD_HIDE_RESET:") ||
        msg.startsWith("ACCESS_DENIED_RESET:")
      ) {
        throw err;
      }

      if (isRateLimitErrorMessage(msg)) {
        throw err;
      }

      sendLog(`Step "${stepName}" attempt ${attempt + 1} issue: ${msg}`);

      if (attempt < MAX_STEP_RETRIES && ctx.tabId && !stepName.startsWith("open_")) {
        const pageState = await detectRateLimitOrBlock(ctx.tabId);
        if (pageState && pageState.accessDenied) {
          throw new Error(`ACCESS_DENIED_RESET:${pageState.reason || "access denied"}`);
        }
        if (pageState && pageState.limited) {
          throw new Error(`Rate limit detected on Meta (${pageState.reason})`);
        }
      }
    }
  }

  throw lastError || new Error(`Step ${stepName} failed`);
}

async function runStateMachine(runToken) {
  const context = {
    runToken,
    tabId: currentTabId,
    email: currentEmail,
    token: currentEmailToken,
    password: currentAccountPassword,
    countryCode: currentCountryCode,
    emailGeneratedInCycle: false,
    emailDeleted: false,
    dob: null,
    username: "",
    displayName: "",
    phone2fa: "",
    phone2faNational: "",
    phone2faCountry: "",
    passwordHideResets: 0,
    preservingPasswordHideCount: false,
  };

  while (globalState.isRunning && activeRunToken === runToken) {
    resetCycleContext(context);
    context.emailDeleted = false;

    try {
      for (const stepName of STEPS) {
        if (!globalState.isRunning || activeRunToken !== runToken) {
          return;
        }

        globalState.currentStep = stepName;
        broadcastState();
        console.log(`[StateMachine] Entering step: ${stepName}`);

        await executeStepWithRetry(stepName, context);

        if (!globalState.isRunning || activeRunToken !== runToken) {
          return;
        }

        await waitTick(WAITS.stepPause);
      }
    } catch (err) {
      const errorMessage = err && err.message ? err.message : String(err);
      if (
        !globalState.isRunning ||
        activeRunToken !== runToken ||
        errorMessage === "Aborted"
      ) {
        sendLog("Automation stopped.");
        return;
      }

      if (errorMessage.startsWith("PASSWORD_HIDE_RESET:")) {
        sendLog(
          "Password input was hidden on DOB page; cookies/storage reset — restarting cycle immediately with fresh TempMail..."
        );
        await interruptibleSleep(900, runToken, "Restarting clean session");
        continue;
      }

      if (errorMessage.startsWith("ACCESS_DENIED_RESET:")) {
        sendLog(
          "Meta showed Access Denied — immediately clearing cookies & browser and reloading Meta..."
        );
        const oldTabId = context.tabId;
        await clearBrowserSession(context, { silent: false }).catch(() => {});
        await applySessionNetworkProfile(false).catch(() => false);
        if (chrome.tabs && typeof chrome.tabs.create === "function") {
          try {
            const freshTab = await withTimeout(
              chrome.tabs.create({ url: "about:blank", active: true }),
              2500,
              null
            );
            if (freshTab && freshTab.id) {
              context.tabId = freshTab.id;
              currentTabId = freshTab.id;
              if (oldTabId && oldTabId !== freshTab.id && typeof chrome.tabs.remove === "function") {
                await withTimeout(chrome.tabs.remove(oldTabId), 1500, null).catch(() => {});
              }
            }
          } catch {}
        }
        await prepareFreshBrowserSession(context).catch(() => {});
        await interruptibleSleep(400, runToken, "Reloading fresh Meta session");
        continue;
      }

      console.error(`[StateMachine] Error in step ${globalState.currentStep}:`, err);
      sendLog(`Error at [${globalState.currentStep}]: ${errorMessage}`);

      if (isRateLimitErrorMessage(errorMessage)) {
        consecutiveRateLimits += 1;
        const rateDelay = Math.min(
          WAITS.rateLimitMaxCooldownMs,
          WAITS.rateLimitBaseCooldownMs * consecutiveRateLimits
        );
        sendLog(`Clearing session and backing off for ${Math.round(rateDelay / 1000)}s due to rate limit...`);
        await clearCookiesForTargetDomains().catch(() => {});
        await clearPageStorage(context.tabId).catch(() => {});
        await applySessionNetworkProfile(false).catch(() => {});
        await interruptibleSleep(rateDelay, runToken, "Rate-limit backoff");
      } else {
        sendLog("Clearing site cookies and restarting cycle after brief pause...");
        await clearCookiesForTargetDomains().catch(() => {});
        await clearPageStorage(context.tabId).catch(() => {});
        await applySessionNetworkProfile(false).catch(() => {});
        await interruptibleSleep(3000, runToken, "Recovering & restarting");
      }
    }
  }
}

async function startWorker(passwordFromPopup, countryFromPopup) {
  if (globalState.isRunning) {
    return;
  }

  let passwordToUse = typeof passwordFromPopup === "string" ? passwordFromPopup : "";
  if (!passwordToUse) {
    try {
      const stored = await chrome.storage.local.get(["accountPassword"]);
      if (stored && typeof stored.accountPassword === "string") {
        passwordToUse = stored.accountPassword;
      }
    } catch {}
  }

  if (passwordToUse.length < 6) {
    throw new Error("Please enter an account password (at least 6 characters).");
  }

  let countryToUse = typeof countryFromPopup === "string" ? countryFromPopup : "";
  if (!countryToUse) {
    try {
      const storedCountry = await chrome.storage.local.get(["selectedCountry"]);
      if (storedCountry && typeof storedCountry.selectedCountry === "string") {
        countryToUse = storedCountry.selectedCountry;
      }
    } catch {}
  }
  currentCountryCode = normalizeCountryCode(countryToUse || currentCountryCode);

  currentAccountPassword = passwordToUse;
  await chrome.storage.local
    .set({
      accountPassword: passwordToUse,
      selectedCountry: currentCountryCode,
    })
    .catch(() => {});

  activeRunToken += 1;
  const runToken = activeRunToken;

  globalState.isRunning = true;
  globalState.currentStep = "starting";
  consecutiveRateLimits = 0;

  startKeepAlive();
  await persistWorkerSession(true, false);

  sendLog(
    `Worker started (2FA Country: ${COUNTRY_2FA_CONFIGS[currentCountryCode].name} ${COUNTRY_2FA_CONFIGS[currentCountryCode].dialCode}).`
  );
  broadcastState(true);

  if (typeof findTargetWebTab === "function") {
    const initialTab = await findTargetWebTab(currentTabId).catch(() => null);
    if (initialTab && initialTab.id) {
      currentTabId = initialTab.id;
      ensureOverlayInjected(currentTabId);
    }
  }

  runStateMachine(runToken).catch((err) => {
    console.error("[Worker] Unhandled state machine error:", err);
  });
}

async function stopWorker() {
  activeRunToken += 1;
  globalState.isRunning = false;
  globalState.currentStep = "idle";
  stopKeepAlive();
  await persistWorkerSession(false, true);
  sendLog("Worker stopped by user.");
  broadcastState(true);
}

async function getSavedCredentialsCount() {
  const stored = await chrome.storage.local.get(["savedAccounts", "savedCredentials"]);
  const list =
    Array.isArray(stored.savedAccounts) && stored.savedAccounts.length > 0
      ? stored.savedAccounts
      : Array.isArray(stored.savedCredentials)
        ? stored.savedCredentials
        : [];
  return list.length;
}

function buildAccountsXlsxBytes(accounts) {
  const encoder = new TextEncoder();
  const escapeXml = (str) =>
    String(str ?? "")
      .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&apos;");

  const rows = [
    ["Number", "Password", "Name"],
    ...accounts.map((acc) => [
      String((acc && acc.phone) || ""),
      String((acc && acc.password) || ""),
      String((acc && (acc.username || acc.name || acc.displayName)) || ""),
    ]),
  ];

  const stringIndexMap = new Map();
  const sharedStrings = [];
  let totalStringCount = 0;

  const internString = (value) => {
    const str = String(value ?? "");
    totalStringCount += 1;
    if (stringIndexMap.has(str)) {
      return stringIndexMap.get(str);
    }
    const idx = sharedStrings.length;
    sharedStrings.push(str);
    stringIndexMap.set(str, idx);
    return idx;
  };

  const colLetters = ["A", "B", "C"];
  const sheetRowsXml = rows
    .map((row, rIdx) => {
      const styleIdx = rIdx === 0 ? 2 : 1;
      const cellsXml = row
        .map((cellVal, cIdx) => {
          const sIdx = internString(cellVal);
          const ref = `${colLetters[cIdx]}${rIdx + 1}`;
          return `<c r="${ref}" t="s" s="${styleIdx}"><v>${sIdx}</v></c>`;
        })
        .join("");
      return `<row r="${rIdx + 1}">${cellsXml}</row>`;
    })
    .join("");

  const sharedStringsXml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${totalStringCount}" uniqueCount="${sharedStrings.length}">` +
    sharedStrings.map((s) => `<si><t xml:space="preserve">${escapeXml(s)}</t></si>`).join("") +
    `</sst>`;

  const sheet1Xml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">` +
    `<dimension ref="A1:C${rows.length}"/>` +
    `<sheetViews><sheetView workbookViewId="0"/></sheetViews>` +
    `<sheetFormatPr defaultRowHeight="15"/>` +
    `<cols>` +
    `<col min="1" max="1" width="22" customWidth="1"/>` +
    `<col min="2" max="2" width="22" customWidth="1"/>` +
    `<col min="3" max="3" width="26" customWidth="1"/>` +
    `</cols>` +
    `<sheetData>${sheetRowsXml}</sheetData>` +
    `</worksheet>`;

  const stylesXml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">` +
    `<fonts count="2">` +
    `<font><sz val="11"/><name val="Calibri"/></font>` +
    `<font><b/><sz val="11"/><name val="Calibri"/></font>` +
    `</fonts>` +
    `<fills count="2">` +
    `<fill><patternFill patternType="none"/></fill>` +
    `<fill><patternFill patternType="gray125"/></fill>` +
    `</fills>` +
    `<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>` +
    `<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>` +
    `<cellXfs count="3">` +
    `<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>` +
    `<xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>` +
    `<xf numFmtId="49" fontId="1" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyFont="1"/>` +
    `</cellXfs>` +
    `<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>` +
    `</styleSheet>`;

  const workbookXml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">` +
    `<sheets><sheet name="Accounts" sheetId="1" r:id="rId1"/></sheets>` +
    `</workbook>`;

  const workbookRelsXml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">` +
    `<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>` +
    `<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>` +
    `<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>` +
    `</Relationships>`;

  const rootRelsXml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">` +
    `<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>` +
    `</Relationships>`;

  const contentTypesXml =
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">` +
    `<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>` +
    `<Default Extension="xml" ContentType="application/xml"/>` +
    `<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>` +
    `<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>` +
    `<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>` +
    `<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>` +
    `</Types>`;

  const files = [
    { name: "[Content_Types].xml", data: encoder.encode(contentTypesXml) },
    { name: "_rels/.rels", data: encoder.encode(rootRelsXml) },
    { name: "xl/workbook.xml", data: encoder.encode(workbookXml) },
    { name: "xl/_rels/workbook.xml.rels", data: encoder.encode(workbookRelsXml) },
    { name: "xl/styles.xml", data: encoder.encode(stylesXml) },
    { name: "xl/sharedStrings.xml", data: encoder.encode(sharedStringsXml) },
    { name: "xl/worksheets/sheet1.xml", data: encoder.encode(sheet1Xml) },
  ];

  const crcTable = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    }
    crcTable[i] = c >>> 0;
  }

  const crc32 = (bytes) => {
    let crc = 0xffffffff;
    for (let i = 0; i < bytes.length; i++) {
      crc = crcTable[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8);
    }
    return (crc ^ 0xffffffff) >>> 0;
  };

  const now = new Date();
  const dosTime =
    ((now.getHours() & 0x1f) << 11) |
    ((now.getMinutes() & 0x3f) << 5) |
    ((now.getSeconds() >> 1) & 0x1f);
  const dosDate =
    ((Math.max(1980, now.getFullYear()) - 1980) << 9) |
    (((now.getMonth() + 1) & 0x0f) << 5) |
    (now.getDate() & 0x1f);

  const localParts = [];
  const centralParts = [];
  let offset = 0;

  for (const file of files) {
    const nameBytes = encoder.encode(file.name);
    const dataBytes = file.data;
    const crc = crc32(dataBytes);

    const localHeader = new Uint8Array(30 + nameBytes.length);
    const lv = new DataView(localHeader.buffer);
    lv.setUint32(0, 0x04034b50, true);
    lv.setUint16(4, 20, true);
    lv.setUint16(6, 0x0800, true);
    lv.setUint16(8, 0, true);
    lv.setUint16(10, dosTime, true);
    lv.setUint16(12, dosDate, true);
    lv.setUint32(14, crc, true);
    lv.setUint32(18, dataBytes.length, true);
    lv.setUint32(22, dataBytes.length, true);
    lv.setUint16(26, nameBytes.length, true);
    lv.setUint16(28, 0, true);
    localHeader.set(nameBytes, 30);

    localParts.push(localHeader, dataBytes);

    const centralHeader = new Uint8Array(46 + nameBytes.length);
    const cv = new DataView(centralHeader.buffer);
    cv.setUint32(0, 0x02014b50, true);
    cv.setUint16(4, 20, true);
    cv.setUint16(6, 20, true);
    cv.setUint16(8, 0x0800, true);
    cv.setUint16(10, 0, true);
    cv.setUint16(12, dosTime, true);
    cv.setUint16(14, dosDate, true);
    cv.setUint32(16, crc, true);
    cv.setUint32(20, dataBytes.length, true);
    cv.setUint32(24, dataBytes.length, true);
    cv.setUint16(28, nameBytes.length, true);
    cv.setUint16(30, 0, true);
    cv.setUint16(32, 0, true);
    cv.setUint16(34, 0, true);
    cv.setUint16(36, 0, true);
    cv.setUint32(38, 0, true);
    cv.setUint32(42, offset, true);
    centralHeader.set(nameBytes, 46);

    centralParts.push(centralHeader);
    offset += localHeader.length + dataBytes.length;
  }

  let centralSize = 0;
  for (const part of centralParts) {
    centralSize += part.length;
  }

  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(4, 0, true);
  ev.setUint16(6, 0, true);
  ev.setUint16(8, files.length, true);
  ev.setUint16(10, files.length, true);
  ev.setUint32(12, centralSize, true);
  ev.setUint32(16, offset, true);
  ev.setUint16(20, 0, true);

  const totalSize = offset + centralSize + eocd.length;
  const output = new Uint8Array(totalSize);
  let pos = 0;
  for (const part of localParts) {
    output.set(part, pos);
    pos += part.length;
  }
  for (const part of centralParts) {
    output.set(part, pos);
    pos += part.length;
  }
  output.set(eocd, pos);
  return output;
}

function uint8ToBase64(bytes) {
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

async function downloadCredentialsFile() {
  const stored = await chrome.storage.local.get(["savedAccounts", "savedCredentials"]);
  const accounts =
    Array.isArray(stored.savedAccounts) && stored.savedAccounts.length > 0
      ? stored.savedAccounts
      : Array.isArray(stored.savedCredentials)
        ? stored.savedCredentials
        : [];

  if (accounts.length === 0) {
    return { ok: false, error: "No saved accounts available to download." };
  }

  const xlsxBytes = buildAccountsXlsxBytes(accounts);
  const base64 = uint8ToBase64(xlsxBytes);
  const dataUrl = `data:application/vnd.openxmlformats-officedocument.spreadsheetml.sheet;base64,${base64}`;

  try {
    const downloadId = await chrome.downloads.download({
      url: dataUrl,
      filename: "meta_ai_accounts.xlsx",
      saveAs: true,
    });
    sendLog(`Triggered XLSX download for ${accounts.length} saved account(s) (ID: ${downloadId}).`);
    return { ok: true, count: accounts.length, downloadId };
  } catch (err) {
    const downloadId = await chrome.downloads.download({
      url: dataUrl,
      filename: "meta_ai_accounts.xlsx",
      saveAs: false,
    });
    sendLog(`Downloaded meta_ai_accounts.xlsx (${accounts.length} saved account(s), ID: ${downloadId}).`);
    return { ok: true, count: accounts.length, downloadId };
  }
}

async function resumeWorkerIfInterrupted() {
  try {
    const stored = await chrome.storage.local.get([
      "workerState",
      "accountPassword",
      "selectedCountry",
      "currentTabId",
    ]);
    if (stored.selectedCountry) {
      currentCountryCode = normalizeCountryCode(stored.selectedCountry);
    }
    if (stored.workerState && stored.workerState.isRunning) {
      if (typeof stored.workerState.taskCount === "number") {
        globalState.taskCount = stored.workerState.taskCount;
      }
      if (stored.currentTabId) {
        currentTabId = stored.currentTabId;
      }
      if (stored.accountPassword && stored.accountPassword.length >= 6) {
        sendLog("Service worker woke up; resuming active automation...");
        await startWorker(stored.accountPassword, currentCountryCode);
      } else {
        globalState.isRunning = false;
        globalState.currentStep = "idle";
        await persistWorkerSession(false, true);
      }
    }
  } catch {}
}

chrome.runtime.onStartup.addListener(() => {
  resumeWorkerIfInterrupted().catch(() => {});
});

if (chrome.alarms && typeof chrome.alarms.onAlarm?.addListener === "function") {
  chrome.alarms.onAlarm.addListener((alarm) => {
    if (alarm && alarm.name === KEEP_ALIVE_ALARM) {
      if (globalState.isRunning) {
        chrome.runtime.getPlatformInfo(() => {});
      } else {
        resumeWorkerIfInterrupted().catch(() => {});
      }
    }
  });
}

chrome.runtime.onConnect.addListener((port) => {
  if (port.name === "popup-keepalive") {
    keepAlivePort = port;
    port.onDisconnect.addListener(() => {
      if (keepAlivePort === port) {
        keepAlivePort = null;
      }
    });
  }
});

if (chrome.tabs && chrome.tabs.onUpdated) {
  chrome.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
    if (changeInfo.status === "complete" && tab && isSupportedOverlayUrl(tab.url)) {
      ensureOverlayInjected(tabId);
    }
  });
}

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (!message || typeof message !== "object") {
    return false;
  }

  if (message.action === "setCountry") {
    currentCountryCode = normalizeCountryCode(message.country);
    chrome.storage.local.set({ selectedCountry: currentCountryCode }).catch(() => {});
    sendResponse({ ok: true, country: currentCountryCode });
    return true;
  }

  if (message.action === "start") {
    startWorker(message.password, message.country)
      .then(() => {
        sendResponse({
          ok: true,
          state: { ...globalState },
          country: currentCountryCode,
        });
      })
      .catch((err) => {
        sendResponse({
          ok: false,
          error: err && err.message ? err.message : String(err),
          state: { ...globalState },
          country: currentCountryCode,
        });
      });
    return true;
  }

  if (message.action === "stop") {
    stopWorker()
      .then(() => {
        sendResponse({
          ok: true,
          state: { ...globalState },
          country: currentCountryCode,
        });
      })
      .catch(() => {
        sendResponse({
          ok: false,
          state: { ...globalState },
          country: currentCountryCode,
        });
      });
    return true;
  }

  if (message.action === "getState") {
    (async () => {
      try {
        const stored = await chrome.storage.local.get(["selectedCountry"]);
        if (stored && typeof stored.selectedCountry === "string") {
          currentCountryCode = normalizeCountryCode(stored.selectedCountry);
        }
      } catch {}
      const count = await getSavedCredentialsCount().catch(() => 0);
      sendResponse({
        ok: true,
        state: { ...globalState },
        logs: logHistory,
        savedCount: count,
        country: currentCountryCode,
      });
    })();
    return true;
  }

  if (message.action === "downloadCredentials") {
    downloadCredentialsFile()
      .then((res) => sendResponse(res))
      .catch((err) =>
        sendResponse({ ok: false, error: err && err.message ? err.message : String(err) })
      );
    return true;
  }

  if (message.action === "deleteCredentials") {
    chrome.storage.local
      .remove(["savedAccounts", "savedCredentials", "latestCredentials"])
      .then(() => {
        const payload = { type: "credentialsUpdated", savedCount: 0 };
        chrome.runtime.sendMessage(payload).catch(() => {});
        if (currentTabId && chrome.tabs && typeof chrome.tabs.sendMessage === "function") {
          chrome.tabs.sendMessage(currentTabId, payload).catch(() => {});
        }
        sendLog("Deleted all saved credentials.");
        sendResponse({ ok: true, savedCount: 0 });
      })
      .catch((err) =>
        sendResponse({ ok: false, error: err && err.message ? err.message : String(err) })
      );
    return true;
  }

  return false;
});

chrome.runtime.onInstalled.addListener(() => {
  console.log("[Meta AI Auto Task] Extension installed / initialized.");
  chrome.storage.local.set({
    state: { ...globalState },
  });
});
