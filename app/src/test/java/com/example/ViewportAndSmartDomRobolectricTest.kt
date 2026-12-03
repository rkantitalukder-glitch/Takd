package com.example

import android.content.Context
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.automation.SmartDomEngine
import com.example.automation.ViewportConfig
import com.example.automation.WebViewLifecycleManager
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.extensions.ExtensionManager
import com.example.model.Country2Fa
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewportAndSmartDomRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `viewport config keeps crop-free full webpage width across 1-tab focus and 4-tab grid on all screen sizes`() {
        data class ScreenSpec(val name: String, val hostDp: Int, val density: Float, val heightDp: Int)

        val screens = listOf(
            ScreenSpec("Compact 320dp phone", hostDp = 320, density = 2.0f, heightDp = 568),
            ScreenSpec("Standard 360dp phone", hostDp = 360, density = 3.0f, heightDp = 780),
            ScreenSpec("Large 412dp phone", hostDp = 412, density = 3.5f, heightDp = 915),
            ScreenSpec("Tablet 800dp", hostDp = 800, density = 2.0f, heightDp = 1280)
        )

        for (spec in screens) {
            val hostW = (spec.hostDp * spec.density).toInt()
            val fullH = (spec.heightDp * spec.density).toInt()
            val gridSlotW = (hostW - (4f * spec.density).toInt()) / 2
            val gridSlotH = (fullH - (4f * spec.density).toInt()) / 2

            val focusMetrics = ViewportConfig.computePaneViewportMetrics(
                slotWidthPx = hostW,
                slotHeightPx = fullH,
                density = spec.density,
                hostWidthPx = hostW,
                isSplitView = false
            )
            val gridMetrics = ViewportConfig.computePaneViewportMetrics(
                slotWidthPx = gridSlotW,
                slotHeightPx = gridSlotH,
                density = spec.density,
                hostWidthPx = hostW,
                isSplitView = true
            )

            assertTrue(
                "${spec.name} Focus logical width should be >= 360dp",
                focusMetrics.logicalWidthDp >= ViewportConfig.MIN_LOGICAL_WIDTH_DP - 1f
            )
            assertTrue(
                "${spec.name} Grid logical width should be >= 360dp",
                gridMetrics.logicalWidthDp >= ViewportConfig.MIN_LOGICAL_WIDTH_DP - 1f
            )
            assertTrue(
                "${spec.name} Focus scale (${focusMetrics.scale}) must stay in safe bounds",
                focusMetrics.scale in ViewportConfig.MIN_PANE_SCALE..1.0f
            )
            assertTrue(
                "${spec.name} Grid scale (${gridMetrics.scale}) must stay in safe bounds",
                gridMetrics.scale in ViewportConfig.MIN_PANE_SCALE..1.0f
            )

            val renderedGridW = gridMetrics.targetWidthPx * gridMetrics.scale
            val renderedGridH = gridMetrics.targetHeightPx * gridMetrics.scale
            assertTrue(
                "${spec.name} Grid scaled width must match slot width cleanly",
                abs(renderedGridW - gridSlotW) <= 2.5f
            )
            assertTrue(
                "${spec.name} Grid scaled height must match slot height cleanly",
                abs(renderedGridH - gridSlotH) <= 2.5f
            )

            if (spec.hostDp in 360..412) {
                assertTrue(
                    "${spec.name} Grid and Focus widths should stay aligned to avoid layout jumps",
                    abs(gridMetrics.logicalWidthDp - focusMetrics.logicalWidthDp) <= 2.0f
                )
            }
        }
    }

    @Test
    fun `precision tap point strictly stays inside element bounds and handles small buttons safely`() {
        // Normal button in 360x720 CSS viewport mapped to 1080x2160 WebView pixels
        val largeJitterLeft = ViewportConfig.computeSafeTapPoint(
            cxCss = 180.0,
            cyCss = 400.0,
            leftCss = 100.0,
            topCss = 380.0,
            rightCss = 260.0,
            bottomCss = 420.0,
            innerW = 360.0,
            innerH = 720.0,
            viewWidthPx = 1080,
            viewHeightPx = 2160,
            jitterX = -150f,
            jitterY = 150f
        )
        assertNotNull(largeJitterLeft)
        assertTrue(largeJitterLeft!!.clampedToElementBounds)
        // [100..260] CSS * 3 = [300..780] px; [380..420] CSS * 3 = [1140..1260] px
        assertTrue(largeJitterLeft.x in 300f..780f)
        assertTrue(largeJitterLeft.y in 1140f..1260f)

        // Small icon button (12x12 CSS = 36x36 px)
        val smallIconTap = ViewportConfig.computeSafeTapPoint(
            cxCss = 310.0,
            cyCss = 56.0,
            leftCss = 304.0,
            topCss = 50.0,
            rightCss = 316.0,
            bottomCss = 62.0,
            innerW = 360.0,
            innerH = 720.0,
            viewWidthPx = 1080,
            viewHeightPx = 2160,
            jitterX = 25f,
            jitterY = -25f
        )
        assertNotNull(smallIconTap)
        assertTrue(smallIconTap!!.clampedToElementBounds)
        assertTrue(smallIconTap.x in (304f * 3f)..(316f * 3f))
        assertTrue(smallIconTap.y in (50f * 3f)..(62f * 3f))

        // Invalid / unmeasured viewport must refuse to click blindly
        assertNull(
            ViewportConfig.computeSafeTapPoint(
                cxCss = 100.0,
                cyCss = 100.0,
                leftCss = 80.0,
                topCss = 80.0,
                rightCss = 120.0,
                bottomCss = 120.0,
                innerW = 0.0,
                innerH = 720.0,
                viewWidthPx = 1080,
                viewHeightPx = 2160
            )
        )
        assertNull(
            ViewportConfig.computeSafeTapPoint(
                cxCss = 100.0,
                cyCss = 100.0,
                leftCss = 80.0,
                topCss = 80.0,
                rightCss = 120.0,
                bottomCss = 120.0,
                innerW = 360.0,
                innerH = 720.0,
                viewWidthPx = 0,
                viewHeightPx = 0
            )
        )
    }

    @Test
    fun `viewport lock scripts and smart dom engine build complete multi-signal detection and post-click scripts`() {
        val lockJs = ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS
        assertTrue(lockJs.contains("maximum-scale=1.0"))
        assertTrue(lockJs.contains("minimum-scale=1.0"))
        assertTrue(lockJs.contains("user-scalable=no"))
        assertTrue(lockJs.contains("text-size-adjust: 100%"))
        assertTrue(lockJs.contains("MutationObserver"))

        val reassertJs = ViewportConfig.VIEWPORT_REASSERT_JS
        assertTrue(reassertJs.contains("scrollTo(0"))
        assertTrue(reassertJs.contains("scrollLeft = 0"))

        val targets = listOf("Continue", "button[type=\"submit\"]")
        val waitJs = SmartDomEngine.buildWaitForElementJs(targets)
        assertTrue(waitJs.contains("__AT_SMART__"))
        assertTrue(waitJs.contains("shadowRoot"))
        assertTrue(waitJs.contains("aria-labelledby"))
        assertTrue(waitJs.contains("getClippedRect"))

        val clickJs = SmartDomEngine.buildClickElementJs(targets)
        assertTrue(clickJs.contains("findBestHitPoint"))
        assertTrue(clickJs.contains("elementFromPoint"))
        assertTrue(clickJs.contains("scrollIntoSafeZone"))
        assertTrue(clickJs.contains("localTapX"))

        val measureJs = SmartDomEngine.buildMeasureElementJs(targets, allowScroll = false)
        assertTrue(measureJs.contains("ok: true") && measureJs.contains("ok: false"))
        assertTrue(measureJs.contains("left: hit.left"))

        val sampleClickJson = JSONObject(
            mapOf(
                "targetId" to 7,
                "preUrl" to "https://auth.meta.com/",
                "preTextLen" to 120,
                "preTextHead" to "Log in to Meta",
                "preChecked" to false,
                "preExpanded" to ""
            )
        )
        val verifyJs = SmartDomEngine.buildPostClickVerifyJs(sampleClickJson, listOf("Enter code"))
        assertTrue(verifyJs.contains("getById(7)"))
        assertTrue(verifyJs.contains("effectDetected"))
        assertTrue(verifyJs.contains("nextFound"))
        assertTrue(verifyJs.contains("Enter code"))
    }

    @org.junit.After
    fun tearDownAuthOverride() {
        testAuthUserOverride.value = null
    }

    @Test
    fun `1-tab focus and 4-tab simultaneous lifecycle manage webviews and grid toggles cleanly`() = runBlocking {
        val adminUser = com.example.auth.AuthenticatedUser(
            uid = "admin-vp-001",
            email = "rkantitalukder@gmail.com",
            emailVerified = true,
            displayName = "Admin VP"
        )
        testAuthUserOverride.value = adminUser
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vm = MainViewModel(
            deviceId = "DEV-VP-TEST",
            telegramConfigRepository = TelegramConfigRepository(context),
            localAccountStore = LocalAccountStore(context),
            extensionManager = ExtensionManager.getInstance(context),
            currentUser = adminUser
        )

        val webViews = List(4) { WebView(context) }
        try {
            webViews.forEachIndexed { idx, wv ->
                WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
                assertFalse(wv.settings.supportZoom())
                assertFalse(wv.settings.builtInZoomControls)
                assertEquals(100, wv.settings.textZoom)
                assertEquals(WebSettings.LayoutAlgorithm.NORMAL, wv.settings.layoutAlgorithm)
                vm.attachWebView(idx, wv)
                WebViewLifecycleManager.applyViewportReset(wv)
            }

            val testKey = vm.generateLicenseKey(com.example.license.LicenseDuration.TEN_MINUTES)
            assertTrue(vm.activateLicenseKey(testKey))

            // 1-Tab scenario: Focus mode on Tab 1
            vm.setGridCompactMode(false)
            vm.selectTab(0)
            vm.startTab(0, "MetaPass123", Country2Fa.BD)
            assertTrue(vm.tabStates.value[0].isRunning)
            assertFalse(vm.tabStates.value[1].isRunning)
            assertFalse(vm.tabStates.value[2].isRunning)
            assertFalse(vm.tabStates.value[3].isRunning)
            vm.stopTab(0)
            assertFalse(vm.tabStates.value[0].isRunning)

            // 4-Tab simultaneous scenario: Grid mode across all 4 tabs
            vm.setGridCompactMode(true)
            vm.startAllTabs("MetaPass123", Country2Fa.US)
            repeat(30) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (vm.tabStates.value.all { it.isRunning }) return@repeat
                delay(150L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(vm.tabStates.value.all { it.isRunning })

            vm.stopAllTabs()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(vm.tabStates.value.none { it.isRunning })

            // UI verification: switch between 1-Tab Focus and 4-Tab Grid with all 4 tab selectors responsive
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("toggle_split_view_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("runner_tab_3").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("toggle_split_view_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("runner_tab_1").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
        } finally {
            vm.stopAllTabs()
            webViews.forEachIndexed { idx, wv ->
                vm.detachWebView(idx, wv)
                WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = true)
            }
        }
    }
}
