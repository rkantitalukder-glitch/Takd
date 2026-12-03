package com.example

import android.content.Context
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.auth.AdminAccessPolicy
import com.example.auth.AuthenticatedUser
import com.example.automation.RecoveryAction
import com.example.automation.TabThreadPool
import com.example.automation.TempMailClient
import com.example.automation.WebViewAutomationEngine
import com.example.automation.WebViewHealthState
import com.example.automation.WebViewLifecycleManager
import com.example.automation.WebViewStateDetector
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.extensions.ExtensionManager
import com.example.license.LicenseDuration
import com.example.license.LicenseManager
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDownAuthOverride() {
        testAuthUserOverride.value = null
    }

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("AutoTask", appName)
    }

    @Test
    fun `unauthenticated user sees google sign-in gate and zero admin or runner controls`() {
        testAuthUserOverride.value = null
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("auth_gate_card").assertIsDisplayed()
        composeRule.onNodeWithTag("sign_in_with_google_button").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("nav_tab_admin").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("nav_tab_runner").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("generate_license_button").fetchSemanticsNodes().size)
    }

    @Test
    fun `regular user sees 4 tabs with admin panel completely hidden while verified admin unlocks key generator`() {
        // 1. Regular user signed in -> NO Admin tab, NO key generator on License tab
        testAuthUserOverride.value = AuthenticatedUser(
            uid = "user-001",
            email = "buyer@example.com",
            emailVerified = true,
            displayName = "Regular User"
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_runner").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_extensions").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_vault").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_license").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("nav_tab_admin").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("nav_tab_license").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("license_status_card").assertIsDisplayed()
        composeRule.onNodeWithTag("signed_in_email_text").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("generate_license_button").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("open_admin_panel_button").fetchSemanticsNodes().size)

        // Regular user can activate an Admin-issued key cleanly
        val issuedKey = LicenseManager.generateKey(LicenseDuration.TEN_MINUTES)
        composeRule.onNodeWithTag("license_key_input").performScrollTo().performTextInput(issuedKey)
        composeRule.onNodeWithTag("activate_license_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("deactivate_license_button").performScrollTo().assertIsDisplayed()

        // 2. Spoofed / unverified admin email -> MUST STILL hide Admin panel
        testAuthUserOverride.value = AuthenticatedUser(
            uid = "spoof-001",
            email = "rkantitalukder@gmail.com",
            emailVerified = false,
            displayName = "Unverified"
        )
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("nav_tab_admin").fetchSemanticsNodes().size)

        // 3. Verified Admin email -> Admin Panel tab and 6-tier Key Generator unlock cleanly
        testAuthUserOverride.value = AuthenticatedUser(
            uid = "admin-001",
            email = "sarkershraboni28@gmail.com",
            emailVerified = true,
            displayName = "Admin User"
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_admin").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_panel_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("license_plan_10m").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("license_plan_lt").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("generate_license_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quick_activate_generated_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_extensions").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_extension_zip_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_vault").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_tab_runner").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("runner_tab_1").assertIsDisplayed()
    }

    @Test
    fun `viewmodel locks key generation to verified admin emails and enforces license gate`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val regularVm = MainViewModel(
            deviceId = "DEV-USER-001",
            telegramConfigRepository = TelegramConfigRepository(context),
            localAccountStore = LocalAccountStore(context),
            extensionManager = ExtensionManager.getInstance(context),
            currentUser = AuthenticatedUser(
                uid = "user-001",
                email = "regular@gmail.com",
                emailVerified = true,
                displayName = "Regular"
            )
        )
        assertFalse(regularVm.isAdmin.value)
        assertEquals("", regularVm.generateLicenseKey(LicenseDuration.DAYS_7))

        val adminUser = AuthenticatedUser(
            uid = "admin-001",
            email = "rkantitalukder@gmail.com",
            emailVerified = true,
            displayName = "Admin"
        )
        assertTrue(AdminAccessPolicy.isAuthorizedAdmin(adminUser))
        val vm = MainViewModel(
            deviceId = "DEV-TEST-001",
            telegramConfigRepository = TelegramConfigRepository(context),
            localAccountStore = LocalAccountStore(context),
            extensionManager = ExtensionManager.getInstance(context),
            currentUser = adminUser
        )
        assertTrue(vm.isAdmin.value)
        assertEquals(4, vm.tabStates.value.size)
        assertFalse(vm.tabStates.value[0].isRunning)

        // Ensure clean locked state then confirm start is blocked without license
        vm.deactivateLicense()
        vm.startTab(0, "MetaPass123", Country2Fa.BD)
        assertFalse(vm.tabStates.value[0].isRunning)

        // Generate & activate valid 10 Mins license key as Admin, then start & stop cleanly
        val key = vm.generateLicenseKey(LicenseDuration.TEN_MINUTES)
        assertTrue(key.isNotBlank())
        assertTrue(vm.activateLicenseKey(key))
        assertTrue(vm.currentLicenseStatus().isValid)

        vm.startTab(0, "MetaPass123", Country2Fa.BD)
        assertTrue(vm.tabStates.value[0].isRunning)

        vm.stopTab(0)
        assertFalse(vm.tabStates.value[0].isRunning)
    }

    @Test
    fun `bundled halper extension installs, stores settings, and scopes KV per tab`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ExtensionManager.getInstance(context)
        val res = manager.installBundledHalper()
        assertTrue(res.isSuccess)
        val ext = res.getOrThrow()
        assertEquals("Captcha GoG GOG", ext.name)
        assertEquals(2, ext.contentScripts.size)
        assertTrue(ext.dnrRules.isNotEmpty())
        assertEquals("popup.html", ext.defaultPopup)

        // Verify storage defaults and persistence
        assertTrue(manager.storageSet(ext.id, """{"recaptcha_click_delay_time":450}"""))
        val got = manager.storageGet(ext.id, """["recaptcha_click_delay_time","recaptcha_auto_solve"]""")
        assertTrue(got.contains("450"))
        assertTrue(got.contains("true"))

        // Verify tab-specific KV isolation across tabs 0 and 1
        manager.handleRuntimeMessage(0, ext.id, """{"type":"KV_SET","label":{"key":"recaptcha_image_visible","value":true,"tab_specific":true}}""")
        val tab0Kv = manager.handleRuntimeMessage(0, ext.id, """{"type":"KV_GET","label":{"key":"recaptcha_image_visible","tab_specific":true}}""")
        val tab1Kv = manager.handleRuntimeMessage(1, ext.id, """{"type":"KV_GET","label":{"key":"recaptcha_image_visible","tab_specific":true}}""")
        assertTrue(tab0Kv.contains("true"))
        assertFalse(tab1Kv.contains("true"))

        // Verify generated bootstrap script contains extension code and DNR rules
        val script = manager.buildDocumentStartScript()
        assertTrue(script.contains("__scheduleContentScript"))
        assertTrue(script.contains("en-US"))
    }

    @Test
    fun `state detector distinguishes ready, loading, network error, black screen, and timeout`() {
        val now = 100_000L

        val ready = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://auth.meta.com/","readyState":"complete","textLen":48,"lowerBodySample":"log in","spinner":false,"interactiveCount":3,"mediaCount":1,"rootHeight":640}""",
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 1_000L,
            nowMs = now
        )
        assertTrue(ready is WebViewHealthState.Ready)

        val loading = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://www.meta.ai/","readyState":"interactive","textLen":10,"lowerBodySample":"","spinner":true,"interactiveCount":0,"mediaCount":0,"rootHeight":300}""",
            fallbackUrl = "https://www.meta.ai/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 45,
            isNativeLoading = true,
            lastHeartbeatMs = now - 2_000L,
            nowMs = now
        )
        assertTrue(loading is WebViewHealthState.Loading)

        val netErr = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"chrome-error://chromewebdata/","readyState":"complete","textLen":40,"lowerBodySample":"this site can't be reached","spinner":false,"interactiveCount":1,"mediaCount":0,"rootHeight":200}""",
            fallbackUrl = "https://www.meta.ai/",
            mainFrameError = null,
            mainFrameHttpStatus = 0,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 1_000L,
            nowMs = now
        )
        assertTrue(netErr is WebViewHealthState.NetworkError)

        val hydrating = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://auth.meta.com/","readyState":"complete","textLen":0,"lowerBodySample":"","spinner":false,"interactiveCount":0,"mediaCount":0,"rootHeight":0}""",
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 1_000L,
            nowMs = now
        )
        assertTrue(hydrating is WebViewHealthState.Loading)

        val black = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://auth.meta.com/","readyState":"complete","textLen":0,"lowerBodySample":"","spinner":false,"interactiveCount":0,"mediaCount":0,"rootHeight":0}""",
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 8_000L,
            nowMs = now
        )
        assertTrue(black is WebViewHealthState.BlackScreen)

        val bridgeLoading = WebViewStateDetector.interpretProbe(
            rawProbeJson = null,
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 50,
            isNativeLoading = true,
            lastHeartbeatMs = now - 36_000L,
            nowMs = now
        )
        assertTrue(bridgeLoading is WebViewHealthState.Loading)

        val timedOut = WebViewStateDetector.interpretProbe(
            rawProbeJson = null,
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 50,
            isNativeLoading = true,
            lastHeartbeatMs = now - (WebViewStateDetector.DEFAULT_WATCHDOG_TIMEOUT_MS + 2_000L),
            nowMs = now
        )
        assertTrue(timedOut is WebViewHealthState.TimedOut)

        // Verify 6-attempt auto-retry before rebuild escalation & 4-strike black-screen debounce
        val detector = WebViewStateDetector()
        assertEquals(null, detector.nextRecoveryAction(WebViewHealthState.BlackScreen("blank", "https://auth.meta.com/")))
        assertEquals(null, detector.nextRecoveryAction(WebViewHealthState.BlackScreen("blank", "https://auth.meta.com/")))
        assertEquals(null, detector.nextRecoveryAction(WebViewHealthState.BlackScreen("blank", "https://auth.meta.com/")))
        val blackRetry = detector.nextRecoveryAction(WebViewHealthState.BlackScreen("blank", "https://auth.meta.com/"))
        assertTrue(blackRetry is RecoveryAction.ReloadWithBackoff && blackRetry.attempt == 1)

        detector.reset()
        for (i in 1..6) {
            val r = detector.nextRecoveryAction(WebViewHealthState.NetworkError("offline", 0))
            assertTrue(r is RecoveryAction.ReloadWithBackoff && r.attempt == i)
        }
        val escalated = detector.nextRecoveryAction(WebViewHealthState.NetworkError("offline", 0))
        assertTrue(escalated is RecoveryAction.RebuildStalledWebView)
    }

    @Test
    fun `tab thread pool assigns separate worker threads per tab and lifecycle manager optimizes webview`() = runTest {
        val pool = TabThreadPool(4)
        try {
            val workerNames = (0..3).map { tabIdx ->
                withContext(pool.dispatcherForTab(tabIdx)) {
                    Thread.currentThread().name
                }
            }
            assertEquals(4, workerNames.toSet().size)
            workerNames.forEachIndexed { idx, workerName ->
                assertTrue(workerName.startsWith("AutoTask-TabPool-${idx + 1}-"))
                assertNotEquals("main", workerName)
            }
        } finally {
            pool.shutdown()
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val wv = WebView(context)
        val holder = android.widget.FrameLayout(context).apply { addView(wv) }
        WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
        assertEquals(View.LAYER_TYPE_NONE, wv.layerType)
        assertEquals(WebSettings.LOAD_DEFAULT, wv.settings.cacheMode)
        assertTrue(wv.settings.loadsImagesAutomatically)
        assertFalse(wv.settings.blockNetworkImage)
        assertTrue(wv.settings.mediaPlaybackRequiresUserGesture)
        WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = true)
        assertEquals(0, holder.childCount)
        assertTrue(WebViewLifecycleManager.isDestroyed(wv))
    }

    @Test
    fun `verification selfie asset materializes cleanly as valid jpeg and excludes selfie checkpoints from rate limit`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rawAsset = context.assets.open("verification_selfie.jpg").use { it.readBytes() }
        assertTrue("Selfie asset should exceed 100KB", rawAsset.size > 100_000)
        assertEquals(0xFF.toByte(), rawAsset[0])
        assertEquals(0xD8.toByte(), rawAsset[1])

        val engine = WebViewAutomationEngine(
            tempMailClient = TempMailClient(),
            profileName = "AutoTaskTab1"
        )
        val cachedFile = engine.materializeVerificationSelfieFile(context)
        assertTrue(cachedFile.exists())
        assertEquals(rawAsset.size.toLong(), cachedFile.length())

        val selfieUri = engine.getVerificationSelfieUri(context)
        assertTrue("Expected non-empty URI", selfieUri.toString().isNotBlank())

        assertTrue(AutomationStep.entries.contains(AutomationStep.UPLOAD_SELFIE))
        assertTrue(
            WebViewAutomationEngine.isCheckpointExcludedFromRateLimit(
                url = "https://auth.meta.com/checkpoint/",
                lowerBody = "upload verification selfie upload image continue",
                hasVerificationInputs = true
            )
        )
        assertTrue(
            WebViewAutomationEngine.isCheckpointExcludedFromRateLimit(
                url = "https://www.meta.ai/",
                lowerBody = "upload image",
                hasVerificationInputs = true
            )
        )
        assertTrue(
            WebViewAutomationEngine.isCheckpointExcludedFromRateLimit(
                url = "https://auth.meta.com/",
                lowerBody = "meta quest log out language",
                hasVerificationInputs = false
            )
        )
    }

    @Test
    fun `meta quest log out page is recognized as logged in unless verification blockers are present`() {
        assertTrue(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://auth.meta.com/?waterfall_id=abc",
                lowerBody = "meta quest log out language english",
                hasBlockingInputs = false
            )
        )
        assertTrue(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://auth.meta.com/",
                lowerBody = "log out language",
                hasBlockingInputs = false
            )
        )
        assertFalse(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://auth.meta.com/",
                lowerBody = "meta quest log out confirm that you're human",
                hasBlockingInputs = false
            )
        )
        assertFalse(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://auth.meta.com/",
                lowerBody = "meta quest log out enter your password",
                hasBlockingInputs = false
            )
        )
        assertFalse(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://auth.meta.com/",
                lowerBody = "meta quest log out language",
                hasBlockingInputs = true
            )
        )
        assertTrue(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://www.meta.com/?utm_source=auth",
                lowerBody = "log out language english",
                hasBlockingInputs = false
            )
        )
        assertFalse(
            WebViewAutomationEngine.isMetaQuestLoggedInText(
                url = "https://example.com/",
                lowerBody = "meta quest log out language",
                hasBlockingInputs = false
            )
        )
    }

    @Test
    fun `post otp meta ai home detector recognizes where should we start and what can i do for you reliably`() {
        assertTrue(
            WebViewAutomationEngine.isPostOtpMetaAiHomeSnapshot(
                url = "https://www.meta.ai/",
                lowerBody = "where should we start? ask meta ai... instant create images learn and grow analyze this",
                hasVisiblePasswordOrOtpInput = false,
                hasVisibleComposer = true,
                hasVisibleLoginButton = false
            )
        )
        assertTrue(
            WebViewAutomationEngine.isPostOtpMetaAiHomeSnapshot(
                url = "https://meta.ai/",
                lowerBody = "what can i do for you? ask meta ai",
                hasVisiblePasswordOrOtpInput = false,
                hasVisibleComposer = true,
                hasVisibleLoginButton = false
            )
        )
        assertFalse(
            WebViewAutomationEngine.isPostOtpMetaAiHomeSnapshot(
                url = "https://www.meta.ai/",
                lowerBody = "where should we start? log in",
                hasVisiblePasswordOrOtpInput = false,
                hasVisibleComposer = true,
                hasVisibleLoginButton = true
            )
        )
        assertFalse(
            WebViewAutomationEngine.isPostOtpMetaAiHomeSnapshot(
                url = "https://www.meta.ai/",
                lowerBody = "enter confirmation code we sent a code",
                hasVisiblePasswordOrOtpInput = true,
                hasVisibleComposer = false,
                hasVisibleLoginButton = false
            )
        )
        assertFalse(
            WebViewAutomationEngine.isPostOtpMetaAiHomeSnapshot(
                url = "https://www.meta.ai/",
                lowerBody = "where should we start?",
                hasVisiblePasswordOrOtpInput = false,
                hasVisibleComposer = true,
                hasVisibleLoginButton = false,
                hasSelfieText = true
            )
        )
        assertFalse(
            WebViewAutomationEngine.isPostOtpMetaAiHomeSnapshot(
                url = "https://auth.meta.com/?waterfall_id=123",
                lowerBody = "where should we start?",
                hasVisiblePasswordOrOtpInput = false,
                hasVisibleComposer = false,
                hasVisibleLoginButton = false
            )
        )
    }

    @Test
    fun `totp generator matches RFC 6238 vectors and sanitizes wrapped 32-char secrets`() {
        // RFC 6238 SHA-1 test vector for ASCII "12345678901234567890" (Base32: GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ)
        val rfcSecret = "GEZD GNBV\u00A0GY3T QOJQ\nGEZD GNBV GY3T QOJQ"
        assertTrue(com.example.automation.TotpGenerator.isValidBase32Secret(rfcSecret))
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", com.example.automation.TotpGenerator.sanitizeSecret(rfcSecret))
        assertEquals("287082", com.example.automation.TotpGenerator.generateTotp(rfcSecret, 59_000L))
        assertEquals("081804", com.example.automation.TotpGenerator.generateTotp(rfcSecret, 1_111_111_109_000L))
        assertEquals("050471", com.example.automation.TotpGenerator.generateTotp(rfcSecret, 1_111_111_111_000L))
        assertEquals("005924", com.example.automation.TotpGenerator.generateTotp(rfcSecret, 1_234_567_890_000L))
    }

    @Test
    fun `signup email stays hotmail only after access denied and browser metadata aligns with stealth script`() {
        assertEquals("hotmail.com", WebViewAutomationEngine.domainForAccessDeniedStep(0))
        assertEquals("hotmail.com", WebViewAutomationEngine.domainForAccessDeniedStep(1))
        assertEquals("hotmail.com", WebViewAutomationEngine.domainForAccessDeniedStep(2))
        assertEquals("hotmail.com", WebViewAutomationEngine.domainForAccessDeniedStep(3))

        assertTrue(WebViewAutomationEngine.generateRandomHotmail().endsWith("@hotmail.com"))

        val profile = com.example.automation.DeviceProfileCatalog.profileFor(1, 0)
        val browser = com.example.automation.BrowserProfileCatalog.browserFor(1, 0)
        val mac = com.example.automation.DeviceProfileCatalog.generateUniqueMacAddress(1, 0, 42)
        val meta = profile.buildUserAgentMetadata("134.0.0.0", "134", includeFormFactors = false, browser = browser)
        assertTrue(meta.brandVersionList.any { it.brand == browser.brandName })
        assertTrue(profile.buildUserAgent("134.0.0.0", browser).contains("SamsungBrowser"))

        val stealthJs = profile.buildDocumentStartStealthJs("134.0.0.0", "134", 42, browser = browser, macAddress = mac)
        assertFalse(stealthJs.contains("__atGlPatched"))
        assertFalse(stealthJs.contains("__atImgPatched"))
        assertFalse(stealthJs.contains("__atAudioPatched"))
        assertFalse(stealthJs.contains("__atPermPatched"))
        assertTrue(stealthJs.contains(browser.brandName))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val wv = WebView(context)
        assertFalse(WebViewLifecycleManager.isDestroyed(wv))
        WebViewLifecycleManager.destroyWebView(wv)
        assertTrue(WebViewLifecycleManager.isDestroyed(wv))
        assertTrue(WebViewLifecycleManager.isDestroyed(null))
    }

    @Test
    fun `compact four-tab dock switches tabs and toggles split view without hiding webview controls`() {
        testAuthUserOverride.value = AuthenticatedUser(
            uid = "user-dock",
            email = "dock@example.com",
            emailVerified = true,
            displayName = "Dock Tester"
        )
        composeRule.waitForIdle()

        listOf("runner_tab_1", "runner_tab_2", "runner_tab_3", "runner_tab_4").forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
            composeRule.onNodeWithTag(tag).performClick()
            composeRule.waitForIdle()
        }

        composeRule.onNodeWithTag("toggle_split_view_button").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_split_view_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("toggle_split_view_button").performClick()
        composeRule.waitForIdle()

        // HUD starts expanded; collapsing hides password input, re-expanding restores it
        composeRule.onNodeWithTag("runner_password_input").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_hud_button").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_hud_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("runner_password_input").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("toggle_hud_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("runner_password_input").assertIsDisplayed()
        composeRule.onNodeWithTag("runner_start_all_button").assertIsDisplayed()
    }

    @Test
    fun `state detector catches extended network signatures, broken error shells, and faster 5s blank threshold`() {
        val now = 200_000L
        val timedOutProbe = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://auth.meta.com/","readyState":"complete","textLen":60,"lowerBodySample":"err_timed_out trying to reach server","spinner":false,"interactiveCount":1,"mediaCount":0,"rootHeight":200}""",
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 0,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 1_000L,
            nowMs = now
        )
        assertTrue(timedOutProbe is WebViewHealthState.NetworkError)

        val gateway502 = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://accountscenter.meta.com/","readyState":"complete","textLen":35,"lowerBodySample":"502 bad gateway nginx","spinner":false,"interactiveCount":0,"mediaCount":0,"rootHeight":180}""",
            fallbackUrl = "https://accountscenter.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 1_000L,
            nowMs = now
        )
        assertTrue(gateway502 is WebViewHealthState.NetworkError)

        val brokenMetaShell = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://accountscenter.meta.com/","readyState":"complete","textLen":95,"lowerBodySample":"sorry, something went wrong. please try again.","spinner":false,"interactiveCount":1,"mediaCount":0,"rootHeight":240}""",
            fallbackUrl = "https://accountscenter.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 1_000L,
            nowMs = now
        )
        assertTrue(brokenMetaShell is WebViewHealthState.NetworkError)

        val hydratingUnder5s = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://auth.meta.com/","readyState":"complete","textLen":0,"lowerBodySample":"","spinner":false,"interactiveCount":0,"mediaCount":0,"rootHeight":0}""",
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 4_500L,
            nowMs = now
        )
        assertTrue(hydratingUnder5s is WebViewHealthState.Loading)

        val blackAfter5s = WebViewStateDetector.interpretProbe(
            rawProbeJson = """{"url":"https://auth.meta.com/","readyState":"complete","textLen":0,"lowerBodySample":"","spinner":false,"interactiveCount":0,"mediaCount":0,"rootHeight":0}""",
            fallbackUrl = "https://auth.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 5_200L,
            nowMs = now
        )
        assertTrue(blackAfter5s is WebViewHealthState.BlackScreen)
    }
}
