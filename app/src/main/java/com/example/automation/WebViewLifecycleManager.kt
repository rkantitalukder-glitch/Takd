package com.example.automation

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Centralizes WebView production hardening, hardware/software layer setup,
 * heavy-media blocking, and leak-free destruction to eliminate black screens and freezes.
 */
object WebViewLifecycleManager {

    @Volatile
    private var globalDefaultsInitialized = false

    /**
     * Disables WebView remote debugging for smoother production performance across all devices.
     */
    fun initGlobalDefaults() {
        if (globalDefaultsInitialized) return
        TabThreadPool.runOnUiThread {
            if (globalDefaultsInitialized) return@runOnUiThread
            runCatching {
                WebView.setWebContentsDebuggingEnabled(false)
            }
            globalDefaultsInitialized = true
        }
    }

    private val destroyedWebViews: MutableSet<WebView> =
        java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(java.util.WeakHashMap())
        )

    fun isDestroyed(wv: WebView?): Boolean {
        if (wv == null) return true
        return synchronized(destroyedWebViews) {
            destroyedWebViews.contains(wv)
        }
    }

    fun isSoftwareFallbackRecommended(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        if (am?.isLowRamDevice == true) return true
        val hw = Build.HARDWARE.lowercase()
        val fp = Build.FINGERPRINT.lowercase()
        val prod = Build.PRODUCT.lowercase()
        val isEmu = hw.contains("ranchu") || hw.contains("goldfish") ||
            fp.startsWith("generic") || fp.startsWith("unknown") ||
            prod.contains("sdk") || prod.contains("emulator")
        if (!isEmu) return false
        val hasRenderNode = runCatching {
            val dri = java.io.File("/dev/dri")
            dri.isDirectory && (dri.listFiles()?.any { it.name.startsWith("renderD") } == true)
        }.getOrDefault(false)
        return !hasRenderNode
    }

    /**
     * Configures a WebView for smooth, memory-safe multi-tab automation:
     * - Native Chromium hardware rendering (LAYER_TYPE_NONE avoids extra GPU FBO blackouts across 4 tabs),
     *   falling back automatically to software layer on headless emulators lacking /dev/dri render nodes
     * - High render priority & standard HTTP cache so 4 tabs share static CDN bundles without stalling
     * - Keeps images enabled so Meta logos & reCAPTCHA challenge tiles always render cleanly
     * - Restricts auto-playing video/audio media to save RAM & CPU
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebView(
        wv: WebView,
        blockHeavyMedia: Boolean = false,
        useHardwareLayer: Boolean = true
    ) {
        if (isDestroyed(wv)) return
        initGlobalDefaults()
        val effectiveHardware = useHardwareLayer && !isSoftwareFallbackRecommended(wv.context)
        runCatching {
            wv.setLayerType(
                if (effectiveHardware) View.LAYER_TYPE_NONE else View.LAYER_TYPE_SOFTWARE,
                null
            )
        }
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.isNestedScrollingEnabled = true
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        runCatching { wv.setInitialScale(0) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { wv.isForceDarkAllowed = false }
        }

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            loadWithOverviewMode = false
            useWideViewPort = true
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
            textZoom = 100
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            @Suppress("DEPRECATION")
            setRenderPriority(WebSettings.RenderPriority.NORMAL)
            loadsImagesAutomatically = !blockHeavyMedia
            blockNetworkImage = blockHeavyMedia
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                offscreenPreRaster = false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isAlgorithmicDarkeningAllowed = false
            }
        }
    }

    /**
     * Re-applies zoom and text-scale locks without tearing down page state.
     */
    fun applyViewportReset(wv: WebView?) {
        if (isDestroyed(wv)) return
        TabThreadPool.runOnUiThread {
            val targetWv = wv ?: return@runOnUiThread
            if (isDestroyed(targetWv)) return@runOnUiThread
            runCatching {
                targetWv.settings.apply {
                    textZoom = 100
                    useWideViewPort = true
                    loadWithOverviewMode = false
                    setSupportZoom(false)
                    builtInZoomControls = false
                    displayZoomControls = false
                    layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
                }
                targetWv.setInitialScale(0)
            }
        }
    }

    /**
     * Dynamically toggles image loading when needed.
     */
    fun setHeavyMediaBlocked(wv: WebView?, blocked: Boolean) {
        if (isDestroyed(wv)) return
        TabThreadPool.runOnUiThread {
            if (isDestroyed(wv)) return@runOnUiThread
            runCatching {
                wv?.settings?.loadsImagesAutomatically = !blocked
                wv?.settings?.blockNetworkImage = blocked
            }
        }
    }

    /**
     * Recovers a WebView surface if rendering stalls.
     */
    fun refreshRenderLayer(wv: WebView?, useSoftwareFallback: Boolean = false) {
        if (isDestroyed(wv)) return
        TabThreadPool.runOnUiThread {
            val targetWv = wv ?: return@runOnUiThread
            if (isDestroyed(targetWv)) return@runOnUiThread
            runCatching {
                val forceSoftware = useSoftwareFallback || isSoftwareFallbackRecommended(targetWv.context)
                val targetLayer = if (forceSoftware) {
                    View.LAYER_TYPE_SOFTWARE
                } else {
                    View.LAYER_TYPE_NONE
                }
                targetWv.setLayerType(targetLayer, null)
                targetWv.onResume()
                targetWv.requestLayout()
                targetWv.invalidate()
            }
        }
    }

    /**
     * Cleanly tears down and destroys an unused, stopped, or detached WebView on the Main thread
     * so native Chromium renderer memory is immediately reclaimed without double-destroy races.
     */
    fun destroyWebView(
        wv: WebView?,
        bridgeNames: List<String> = listOf("__AT_EXT_BRIDGE__"),
        rendererAlreadyGone: Boolean = false
    ) {
        if (wv == null) return
        if (!destroyedWebViews.add(wv)) return
        val teardown = {
            runCatching {
                bridgeNames.forEach { bridge ->
                    runCatching { wv.removeJavascriptInterface(bridge) }
                }
                wv.webChromeClient = null
                wv.webViewClient = WebViewClient()
                if (!rendererAlreadyGone) {
                    runCatching { wv.stopLoading() }
                    runCatching { wv.loadUrl("about:blank") }
                    runCatching { wv.clearHistory() }
                    runCatching { wv.onPause() }
                }
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.removeAllViews()
                wv.destroy()
            }
        }
        if (TabThreadPool.isMainThread()) {
            teardown()
        } else {
            TabThreadPool.runOnUiThread { teardown() }
        }
    }
}
