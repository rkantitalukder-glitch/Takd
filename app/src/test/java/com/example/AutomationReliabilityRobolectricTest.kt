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
    fun `tempmail client strictly isolates Muse AI OTP from Meta AI OTP in shared inbox`() = runBlocking {
        var pollStep = 0
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val json = when {
                    url.contains("/api/mails/202?") -> JSONObject().apply {
                        put("mail_id", "202")
                        put("from", "Meta AI <noreply@accountscenter.meta.com>")
                        put("subject", "111222 is your Meta confirmation code")
                        put("text", "Enter this code on Meta AI: 111222")
                    }.toString()
                    url.contains("/api/mails/203?") -> JSONObject().apply {
                        put("mail_id", "203")
                        put("from", "Muse AI <noreply@muse.ai>")
                        put("subject", "Your Muse verification code")
                        put("text", "<html><body style='color:#123456'>Sign in to Muse AI with passcode: 889977</body></html>")
                    }.toString()
                    url.contains("/api/mails?") -> {
                        pollStep++
                        val arr = JSONArray()
                        // Always include Meta's email so a naive poll would return 111222
                        arr.put(JSONObject().apply {
                            put("mail_id", "202")
                            put("from", "Meta AI <noreply@accountscenter.meta.com>")
                            put("subject", "111222 is your Meta confirmation code")
                        })
                        if (pollStep >= 2) {
                            arr.put(JSONObject().apply {
                                put("mail_id", "203")
                                put("from", "Muse AI <noreply@muse.ai>")
                                put("subject", "Your Muse verification code")
                            })
                        }
                        JSONObject().put("mail_list", arr).toString()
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
        assertTrue(client.isTempMailDomain("user@fexbox.org"))
        assertTrue(client.isTempMailDomain("user@mailto.plus"))
        assertFalse(client.isTempMailDomain("user@hotmail.com"))
        assertFalse(client.isTempMailDomain("+14165550100"))

        // Even though mail 202 (Meta) is present on poll #1, MUSE_ONLY must wait for mail 203 (Muse) and return 889977
        val museOtp = client.waitForCode(
            email = "testuser@fexbox.org",
            token = "",
            timeoutMs = 5_000L,
            excludeIds = emptySet(),
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("889977", museOtp)

        // META_ONLY must return Meta's 111222 even when both Meta and Muse exist in the same inbox
        val metaOtp = client.waitForCode(
            email = "testuser@fexbox.org",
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
    fun `real tempmail API generates non-llsz human emails and polls MailTm bearer messages cleanly`() = runBlocking {
        var createdAccountEmail = ""
        val seenAuthHeaders = mutableListOf<String>()
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                req.header("Authorization")?.let { seenAuthHeaders.add(it) }
                val json = when {
                    url.contains("api.mail.tm/domains") -> JSONObject().apply {
                        put("hydra:member", JSONArray().put(JSONObject().apply {
                            put("domain", "exelica.com")
                            put("isActive", true)
                            put("isPrivate", false)
                        }))
                    }.toString()
                    url.contains("api.mail.tm/accounts") -> {
                        createdAccountEmail = "alexmiller@exelica.com"
                        JSONObject().put("id", "acc_1").put("address", createdAccountEmail).toString()
                    }
                    url.contains("api.mail.tm/token") -> JSONObject().put("token", "jwt-mailtm-abc").toString()
                    url.contains("api.mail.tm/messages/msg_901") -> JSONObject().apply {
                        put("id", "msg_901")
                        put("from", JSONObject().put("address", "noreply@muse.ai").put("name", "Muse AI"))
                        put("subject", "Sign in to Muse AI")
                        put("html", JSONArray().put("<p>Your Muse verification code is <strong>776655</strong></p>"))
                    }.toString()
                    url.contains("api.mail.tm/messages") -> JSONObject().apply {
                        put("hydra:member", JSONArray().put(JSONObject().apply {
                            put("id", "msg_901")
                            put("from", JSONObject().put("address", "noreply@muse.ai").put("name", "Muse AI"))
                            put("subject", "Sign in to Muse AI")
                            put("intro", "Your Muse verification code")
                        }))
                    }.toString()
                    url.contains("api.mail.gw/domains") -> JSONObject().apply {
                        put("hydra:member", JSONArray().put(JSONObject().apply {
                            put("domain", "mailgw-fresh.com")
                            put("isActive", true)
                            put("isPrivate", false)
                        }))
                    }.toString()
                    url.contains("api.mail.gw/accounts") -> JSONObject()
                        .put("id", "gw_acc_1")
                        .put("address", "sarahclark@mailgw-fresh.com")
                        .toString()
                    url.contains("api.mail.gw/token") -> JSONObject().put("token", "jwt-mailgw-xyz").toString()
                    url.contains("api.mail.gw/messages/gw_902") -> JSONObject().apply {
                        put("id", "gw_902")
                        put("from", JSONObject().put("address", "noreply@muse.ai").put("name", "Muse"))
                        put("subject", "554433 is your confirmation code")
                        put("text", "To confirm your account, enter the 6-digit code: 554433")
                    }.toString()
                    url.contains("api.mail.gw/messages") -> JSONObject().apply {
                        put("hydra:member", JSONArray().put(JSONObject().apply {
                            put("id", "gw_902")
                            put("from", JSONObject().put("address", "noreply@muse.ai").put("name", "Muse"))
                            put("subject", "554433 is your confirmation code")
                        }))
                    }.toString()
                    url.contains("tempmail.plus/api/mails") -> JSONObject().apply {
                        put("result", true)
                        put("mail_list", JSONArray())
                    }.toString()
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

        // 1. Default real TempMail Plus session uses a real domain (never @llsz.xyz) and human username
        val plusSession = client.generateRealTempMail(preferMailTm = false)
        assertFalse(plusSession.email.endsWith("@llsz.xyz"))
        assertFalse(plusSession.email.startsWith("meta"))
        assertTrue(client.isTempMailDomain(plusSession.email))

        // 2. Mail.tm API session discovers domain, registers account, obtains Bearer token, and extracts OTP from html array
        val mailTmSession = client.generateRealTempMail(preferMailTm = true)
        assertTrue(mailTmSession.email.endsWith("@exelica.com"))
        assertFalse(mailTmSession.email.startsWith("meta"))
        assertTrue(mailTmSession.token.startsWith("mailtm:"))
        assertTrue(client.isTempMailDomain(mailTmSession.email))

        val otp = client.waitForCode(
            email = mailTmSession.email,
            token = mailTmSession.token,
            timeoutMs = 3_000L,
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("776655", otp)
        assertTrue(seenAuthHeaders.contains("Bearer jwt-mailtm-abc"))

        // 3. Attempt 1 rotates to Mail.gw API cleanly and extracts prefix confirmation OTP
        val mailGwSession = client.generateRealTempMailForAttempt(attempt = 1)
        assertTrue(mailGwSession.email.endsWith("@mailgw-fresh.com"))
        assertTrue(mailGwSession.token.startsWith("mailgw:"))
        assertTrue(client.isTempMailDomain(mailGwSession.email))

        val gwOtp = client.waitForCode(
            email = mailGwSession.email,
            token = mailGwSession.token,
            timeoutMs = 3_000L,
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("554433", gwOtp)
        assertTrue(seenAuthHeaders.contains("Bearer jwt-mailgw-xyz"))
    }
}
