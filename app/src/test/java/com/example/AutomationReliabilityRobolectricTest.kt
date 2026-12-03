package com.example

import android.content.Context
import android.os.Looper
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.example.auth.AuthenticatedUser
import com.example.automation.AutomationFlowState
import com.example.automation.BrowserProfileCatalog
import com.example.automation.DeviceProfileCatalog
import com.example.automation.TabThreadPool
import com.example.automation.TempMailClient
import com.example.automation.ViewportConfig
import com.example.automation.WebViewLifecycleManager
import com.example.automation.WebViewStateDetector
import com.example.data.CloudActivationResult
import com.example.data.CloudLicenseState
import com.example.data.LicenseRepository
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.extensions.ExtensionManager
import com.example.license.LicenseDuration
import com.example.model.Country2Fa
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutomationReliabilityRobolectricTest {

    private class FakeLicenseRepository : LicenseRepository(db = null) {
        val statusFlow = MutableSharedFlow<CloudLicenseState>(replay = 1)
        var nextActivationResult: CloudActivationResult = CloudActivationResult.CloudUnavailable("offline")

        override fun observeLicenseStatus(
            keyCode: String,
            deviceId: String,
            uid: String
        ): Flow<CloudLicenseState> = statusFlow

        override suspend fun activateCloudLicense(
            normalizedKey: String,
            deviceId: String,
            uid: String,
            email: String,
            duration: LicenseDuration,
            nowMs: Long
        ): CloudActivationResult = nextActivationResult
    }

    @Test
    fun `realtime admin delete and revoke immediately stop running tabs and clear license`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeRepo = FakeLicenseRepository()
        val adminUser = AuthenticatedUser(
            uid = "admin-rt-001",
            email = "rkantitalukder@gmail.com",
            emailVerified = true,
            displayName = "Admin RT"
        )
        val vm = MainViewModel(
            deviceId = "DEV-RT-DELETE",
            telegramConfigRepository = TelegramConfigRepository(context),
            localAccountStore = LocalAccountStore(context),
            extensionManager = ExtensionManager.getInstance(context),
            currentUser = adminUser,
            licenseRepository = fakeRepo
        )
        val webViews = List(4) { WebView(context) }
        try {
            webViews.forEachIndexed { idx, wv ->
                WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
                vm.attachWebView(idx, wv)
            }

            val key = vm.generateLicenseKey(LicenseDuration.DAYS_7)
            assertTrue(vm.activateLicenseKey(key))
            assertTrue(vm.currentLicenseStatus().isValid)

            vm.startAllTabs("MetaPass123", Country2Fa.BD)
            repeat(20) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (vm.tabStates.value.all { it.isRunning }) return@repeat
                delay(100L)
            }
            assertTrue("All 4 tabs should be running before key deletion", vm.tabStates.value.all { it.isRunning })

            // Admin deletes the key in Firestore -> user must auto-stop immediately
            fakeRepo.statusFlow.emit(CloudLicenseState.Deleted)
            repeat(30) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (!vm.anyTabRunning.value &&
                    !vm.currentLicenseStatus().isValid &&
                    vm.licenseNotice.value?.second == true
                ) {
                    return@repeat
                }
                delay(60L)
            }

            assertFalse("Tabs must stop when admin deletes license key", vm.anyTabRunning.value)
            assertTrue("Every tab must be stopped", vm.tabStates.value.none { it.isRunning })
            assertFalse("Local license record must be cleared", vm.currentLicenseStatus().isValid)
            assertEquals(true, vm.licenseNotice.value?.second)

            // Re-activating a deleted key (NotFoundInCloud) must reject and keep license invalid
            val deletedKey = vm.generateLicenseKey(LicenseDuration.DAYS_15)
            fakeRepo.nextActivationResult = CloudActivationResult.NotFoundInCloud
            vm.activateLicenseKey(deletedKey)
            repeat(20) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (!vm.currentLicenseStatus().isValid && vm.licenseNotice.value?.second == true) return@repeat
                delay(50L)
            }
            assertFalse("Deleted cloud key must not stay active", vm.currentLicenseStatus().isValid)
            assertEquals(true, vm.licenseNotice.value?.second)
        } finally {
            vm.stopAllTabs()
            webViews.forEachIndexed { idx, wv ->
                vm.detachWebView(idx, wv)
                WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = true)
            }
        }
    }

    @Test
    fun `grabmail client strictly isolates Muse AI OTP from Meta AI OTP in shared inbox`() = runBlocking {
        var pollStep = 0
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val json = when {
                    url.contains("/api/v1/message/202") -> JSONObject().apply {
                        put("id", "202")
                        put("from", "Meta AI <noreply@accountscenter.meta.com>")
                        put("subject", "111222 is your Meta confirmation code")
                        put("text", "Enter this code on Meta AI: 111222")
                    }.toString()
                    url.contains("/api/v1/message/203") -> JSONObject().apply {
                        put("id", "203")
                        put("from", "Muse AI <noreply@muse.ai>")
                        put("subject", "Your Muse verification code")
                        put("text", "<html><body style='color:#123456'>Sign in to Muse AI with passcode: 889977</body></html>")
                    }.toString()
                    url.contains("/api/v1/mailbox") -> {
                        pollStep++
                        val arr = JSONArray()
                        // Always include Meta's email so a naive poll would return 111222
                        arr.put(JSONObject().apply {
                            put("id", "202")
                            put("from", "Meta AI <noreply@accountscenter.meta.com>")
                            put("subject", "111222 is your Meta confirmation code")
                        })
                        if (pollStep >= 2) {
                            arr.put(JSONObject().apply {
                                put("id", "203")
                                put("from", "Muse AI <noreply@muse.ai>")
                                put("subject", "Your Muse verification code")
                            })
                        }
                        JSONObject()
                            .put("address", "testuser@grabmail.io")
                            .put("count", arr.length())
                            .put("messages", arr)
                            .toString()
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = TempMailClient(mockClient)
        assertFalse("Fake llsz.xyz must be rejected", client.isTempMailDomain("user@llsz.xyz"))
        assertFalse("Legacy mailto.plus must be rejected", client.isTempMailDomain("user@mailto.plus"))
        assertFalse("Legacy fexbox.org must be rejected", client.isTempMailDomain("user@fexbox.org"))
        assertTrue(client.isTempMailDomain("user@grabmail.io"))
        assertTrue(client.isTempMailDomain("user@mixozia.com"))
        assertFalse(client.isTempMailDomain("user@hotmail.com"))
        assertFalse(client.isTempMailDomain("+14165550100"))

        // Even though mail 202 (Meta) is present on poll #1, MUSE_ONLY must wait for mail 203 (Muse) and return 889977
        val museOtp = client.waitForCode(
            email = "testuser@grabmail.io",
            token = "",
            timeoutMs = 5_000L,
            excludeIds = emptySet(),
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("889977", museOtp)

        // META_ONLY must return Meta's 111222 even when both Meta and Muse exist in the same inbox
        val metaOtp = client.waitForCode(
            email = "testuser@grabmail.io",
            token = "",
            timeoutMs = 5_000L,
            excludeIds = emptySet(),
            serviceFilter = TempMailClient.MailServiceFilter.META_ONLY
        )
        assertEquals("111222", metaOtp)

        // Contextual passcode in HTML body wins over hex colors & plain numbers in subject
        val htmlMail = JSONObject().apply {
            put("subject", "Order 999888 Muse login notice")
            put("html", "<div style='background:#654321'>Your one-time passcode is 445566</div>")
        }
        assertEquals("445566", client.extractSixDigitCode(htmlMail))

        // Strict filter unit checks
        val metaMail = JSONObject().apply {
            put("from", "Meta <security@facebookmail.com>")
            put("subject", "Confirm your code 111222")
        }
        assertFalse(client.matchesServiceFilter(metaMail, TempMailClient.MailServiceFilter.MUSE_ONLY))
        assertTrue(client.matchesServiceFilter(metaMail, TempMailClient.MailServiceFilter.META_ONLY))
    }

    @Test
    fun `browser pools, viewport settings, and state detector classify Muse OTP and Tab 1-4 cleanly`() {
        val forbiddenLegacyTokens = listOf("Whale/", "DuckDuckGo/", "Ecosia", "OPX/")
        for (tabIdx in 0..3) {
            val seenIds = mutableSetOf<String>()
            for (rot in 0..2) {
                val bundle = DeviceProfileCatalog.allocateFreshFingerprint(tabIdx, rot)
                val browser = BrowserProfileCatalog.browserFor(tabIdx, rot)
                seenIds.add(browser.id)
                val ua = bundle.deviceProfile.buildUserAgent("134.0.6998.135", browser)
                forbiddenLegacyTokens.forEach { bad ->
                    assertFalse("Tab ${tabIdx + 1} UA must not use $bad", ua.contains(bad))
                }
                assertTrue("Tab ${tabIdx + 1} UA must include Mobile Safari/537.36", ua.contains("Mobile Safari/537.36"))
            }
            assertEquals("Tab ${tabIdx + 1} must have 3 distinct browsers", 3, seenIds.size)
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val wv = WebView(context)
        try {
            WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
            assertFalse("loadWithOverviewMode must be disabled to prevent zoom jumps", wv.settings.loadWithOverviewMode)
            assertTrue("useWideViewPort must be enabled", wv.settings.useWideViewPort)
            WebViewLifecycleManager.applyViewportReset(wv)
            assertFalse(wv.settings.loadWithOverviewMode)
        } finally {
            WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = true)
        }

        assertTrue(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS.contains("overflow-x: clip !important"))
        assertTrue(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS.contains("max-width: 100vw !important"))
        assertEquals(180L, TabThreadPool.STAGGERED_TAB_LAUNCH_DELAY_MS)
        assertEquals(2_200L, WebViewStateDetector.DEFAULT_POLL_INTERVAL_MS)

        assertEquals(
            AutomationFlowState.MUSE_AI_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/login",
                lowerBody = "we emailed you a 6-digit passcode",
                hasOtpInput = false
            )
        )
        assertEquals(
            AutomationFlowState.HUMAN_VERIFICATION_CAPTCHA,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/checkpoint",
                lowerBody = "verify you are not a robot",
                hasCaptchaChallenge = true
            )
        )
        assertEquals(
            AutomationFlowState.META_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/",
                lowerBody = "edit mobile number or email",
                hasOtpInput = true
            )
        )
    }

    @Test
    fun `grabmail API discovers free domains, passes mailbox param on message detail, prefers login code over signup confirm, rotates on 429, and supports proxy ON OFF toggle`() = runBlocking {
        var mailboxPolls = 0
        var injected429 = false
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("/api/v1/mailbox") && !injected429 && url.contains("address=")) {
                    // Trigger a single 429 on the first message fetch after inbox creation
                    if (mailboxPolls == 1) {
                        injected429 = true
                        return@Interceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(429)
                            .message("Too Many Requests")
                            .body("{\"error\":\"rate limit\"}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                }

                // Enforce real GrabMail.io contract: /api/v1/message/{id} returns 400 without ?mailbox=
                if (url.startsWith(TempMailClient.MESSAGE_URL) && !url.contains("mailbox=")) {
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body("{\"error\":\"invalid_address\"}".toResponseBody("application/json".toMediaType()))
                        .build()
                }

                val json = when {
                    url.startsWith(TempMailClient.PICKER_URL) -> JSONObject().apply {
                        put("free", JSONArray().put("grabmail.io").put("linqmail.com").put("mixozia.com"))
                    }.toString()
                    url.startsWith("${TempMailClient.MESSAGE_URL}/gm_signup") -> JSONObject().apply {
                        put("id", "gm_signup")
                        put("from", "notification@email.meta.com")
                        put("from_name", "Meta")
                        put("subject", "Confirm your email address for your new Meta account")
                        put("text", "Please confirm your email address for your new Meta account.\nConfirmation code\n877102")
                    }.toString()
                    url.startsWith("${TempMailClient.MESSAGE_URL}/gm_login") -> JSONObject().apply {
                        put("id", "gm_login")
                        put("from", "notification@email.meta.com")
                        put("from_name", "Meta")
                        put("subject", "Use code 320684 to log in")
                        put("text", "Hi Logan Foster, You can log in to your Meta account by entering the following code. Login code 320684")
                    }.toString()
                    url.startsWith(TempMailClient.MAILBOX_URL) -> {
                        mailboxPolls++
                        if (mailboxPolls <= 1) {
                            // Initial empty inbox verification
                            JSONObject()
                                .put("address", "lucaswalker@grabmail.io")
                                .put("count", 0)
                                .put("messages", JSONArray())
                                .toString()
                        } else {
                            // Mirrors real GrabMail inbox: signup confirmation arrived earlier, then Meta/Muse login code arrived
                            val arr = JSONArray()
                                .put(JSONObject().apply {
                                    put("id", "gm_login")
                                    put("from", "notification@email.meta.com")
                                    put("from_name", "Meta")
                                    put("subject", "Use code 320684 to log in")
                                    put("preview", "Hi Logan Foster, You can log in to your Meta account by entering the following code. Login code 320684")
                                })
                                .put(JSONObject().apply {
                                    put("id", "gm_signup")
                                    put("from", "notification@email.meta.com")
                                    put("from_name", "Meta")
                                    put("subject", "Confirm your email address for your new Meta account")
                                    put("preview", "Please confirm your email address. Hi Logan Foster...")
                                })
                            JSONObject()
                                .put("address", "lucaswalker@grabmail.io")
                                .put("count", 2)
                                .put("messages", arr)
                                .toString()
                        }
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = TempMailClient(mockClient)
        assertEquals(26, client.proxyCount())
        assertTrue(client.isProxyEnabled())

        // 1. Create real GrabMail session via /api/v1/picker ("free") + /api/v1/mailbox
        val session = client.generateRealTempMailForAttempt(attempt = 0)
        assertFalse(session.email.endsWith("@llsz.xyz"))
        assertFalse(session.email.startsWith("meta"))
        assertTrue(client.isTempMailDomain(session.email))

        // 2. Sticky proxy binds cleanly for this mailbox while Proxy is ON
        val stickyBefore429 = client.proxyPool.currentStickyProxy(session.email)
        assertNotNull(stickyBefore429)
        val (proxiedOkHttp, boundEntry) = client.proxyPool.clientForRequest(mockClient, session.email)
        assertEquals(stickyBefore429, boundEntry)
        assertNotNull(proxiedOkHttp.proxy)

        // 3. Polling encounters HTTP 429 -> rotates proxy, passes ?mailbox= on /api/v1/message, and returns 320684 (not 877102)
        val otp = client.waitForCode(
            email = session.email,
            timeoutMs = 8_000L,
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("320684", otp)
        assertTrue("Expected 429 to be encountered and retried", injected429)
        val stickyAfter429 = client.proxyPool.currentStickyProxy(session.email)
        assertNotNull(stickyAfter429)
        assertTrue(
            "Sticky proxy must auto-rotate after 429 rate limit",
            stickyBefore429 != stickyAfter429
        )

        // 4. Toggling Proxy OFF switches mail client to direct connection (no proxy)
        client.setProxyEnabled(false)
        assertFalse(client.isProxyEnabled())
        assertNull(client.proxyPool.currentStickyProxy(session.email))
        val (directClient, directEntry) = client.proxyPool.clientForRequest(mockClient, session.email)
        assertNull(directEntry)
        assertNull(directClient.proxy)

        // 5. Toggling Proxy ON restores proxy routing
        client.setProxyEnabled(true)
        assertTrue(client.isProxyEnabled())
        assertNotNull(client.proxyPool.currentStickyProxy(session.email))
    }
}
