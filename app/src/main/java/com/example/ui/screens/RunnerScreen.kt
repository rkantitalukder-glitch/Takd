package com.example.ui.screens

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.ui.theme.AppIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.automation.TabThreadPool
import com.example.automation.ViewportConfig
import com.example.automation.WebViewLifecycleManager
import com.example.license.LicenseStatus
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.TelegramChannelConfig
import com.example.ui.components.TopTelegramChannelBar
import com.example.ui.theme.AmberBright
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.CyanBright
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanTertiary
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.MidnightDeep
import com.example.ui.theme.MidnightOutline
import com.example.ui.theme.MidnightSurface
import com.example.ui.theme.MidnightSurfaceElevated
import com.example.ui.theme.MidnightSurfaceVariant
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletPrimary
import kotlin.math.abs
import kotlin.math.roundToInt

private fun Context.dpPx(dp: Float): Int =
    (dp * resources.displayMetrics.density).roundToInt()

private class TabWebContainer(
    context: Context,
    val tabIndex: Int
) : LinearLayout(context) {
    var allowUserTouch: Boolean = true
    var onSelectPane: (() -> Unit)? = null
    var onToggleRunPane: (() -> Unit)? = null
    var onWipePane: (() -> Unit)? = null
    var onToggleFocusPane: (() -> Unit)? = null

    val webSlot: FrameLayout
    private val statusDot: View
    private val titleView: TextView
    private val countPill: TextView
    private val toggleBtn: TextView
    private val wipeBtn: TextView
    private val focusBtn: TextView
    private val borderDrawable: GradientDrawable

    private var lastStepText: String? = null
    private var lastCompletedCount: Int = -1
    private var lastIsRunning: Boolean? = null
    private var lastHasError: Boolean? = null
    private var lastIsSelected: Boolean? = null
    private var lastIsSplitView: Boolean? = null
    private var lastSyncedSw: Int = -1
    private var lastSyncedSh: Int = -1
    private var lastSyncedHostW: Int = -1
    private var lastSyncedSplit: Boolean? = null
    private var lastSyncedWebViewRef: java.lang.ref.WeakReference<WebView>? = null
    var hostWidthPx: Int = 0
    private val pendingScaleSync = Runnable { syncWebViewScale() }

    private val accentColor: Int = when (tabIndex) {
        0 -> AndroidColor.parseColor("#10B981")
        1 -> AndroidColor.parseColor("#22D3EE")
        2 -> AndroidColor.parseColor("#F59E0B")
        else -> AndroidColor.parseColor("#A78BFA")
    }
    private val accentFillColor: Int = when (tabIndex) {
        0 -> AndroidColor.parseColor("#143B2E")
        1 -> AndroidColor.parseColor("#103242")
        2 -> AndroidColor.parseColor("#3D2506")
        else -> AndroidColor.parseColor("#2B1A4A")
    }

    init {
        orientation = VERTICAL
        clipToOutline = false
        clipChildren = true
        clipToPadding = true
        val padPx = context.dpPx(1.5f)
        setPadding(padPx, padPx, padPx, padPx)

        borderDrawable = GradientDrawable().apply {
            setColor(AndroidColor.parseColor("#070D1A"))
            cornerRadius = context.dpPx(8f).toFloat()
            setStroke(context.dpPx(1.25f), AndroidColor.parseColor("#1F2B3E"))
        }
        background = borderDrawable

        val headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(AndroidColor.parseColor("#0D1526"))
            setPadding(context.dpPx(4f), context.dpPx(2.5f), context.dpPx(3f), context.dpPx(2.5f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpPx(30f))
            setOnClickListener { onSelectPane?.invoke() }
        }

        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AndroidColor.parseColor("#64748B"))
            }
            layoutParams = LayoutParams(context.dpPx(6.5f), context.dpPx(6.5f)).apply {
                marginEnd = context.dpPx(3f)
            }
        }

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(AndroidColor.parseColor("#E2E8F0"))
            isSingleLine = true
            maxLines = 1
            includeFontPadding = false
            minWidth = 0
            ellipsize = TextUtils.TruncateAt.END
            text = "T${tabIndex + 1}"
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dpPx(1.5f)
            }
        }

        countPill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setPadding(context.dpPx(3.5f), context.dpPx(1f), context.dpPx(3.5f), context.dpPx(1f))
            background = GradientDrawable().apply {
                setColor(accentFillColor)
                cornerRadius = context.dpPx(5f).toFloat()
            }
            text = "0"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = context.dpPx(1.5f)
            }
        }

        toggleBtn = createActionChip(context, "Run", accentFillColor, accentColor) {
            onSelectPane?.invoke()
            onToggleRunPane?.invoke()
        }
        wipeBtn = createActionChip(
            context,
            "Wipe",
            AndroidColor.parseColor("#162136"),
            AndroidColor.parseColor("#93C5FD")
        ) {
            onSelectPane?.invoke()
            onWipePane?.invoke()
        }
        focusBtn = createActionChip(
            context,
            "Zoom",
            AndroidColor.parseColor("#162136"),
            AndroidColor.parseColor("#CBD5E1")
        ) {
            onSelectPane?.invoke()
            onToggleFocusPane?.invoke()
        }

        headerBar.addView(statusDot)
        headerBar.addView(titleView)
        headerBar.addView(countPill)
        headerBar.addView(toggleBtn)
        headerBar.addView(wipeBtn)
        headerBar.addView(focusBtn)

        val divider = View(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#1E293B"))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpPx(1f))
        }

        webSlot = FrameLayout(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#070D1A"))
            clipToOutline = false
            clipChildren = true
            clipToPadding = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if (abs(newW - oldW) > 4 || abs(newH - oldH) > 4) {
                    removeCallbacks(pendingScaleSync)
                    post(pendingScaleSync)
                }
            }
        }

        addView(headerBar)
        addView(divider)
        addView(webSlot)
    }

    var splitScaleActive: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastSyncedSplit = null
                syncWebViewScale()
            }
        }

    fun syncWebViewScale(force: Boolean = false) {
        val wv = (0 until webSlot.childCount).firstNotNullOfOrNull { webSlot.getChildAt(it) as? WebView } ?: return
        if (WebViewLifecycleManager.isDestroyed(wv)) return
        val sw = webSlot.width
        val sh = webSlot.height
        if (sw <= 0 || sh <= 0) return
        val effectiveHostW = if (hostWidthPx > 0) hostWidthPx else (parent as? View)?.width ?: 0
        val sameWebView = lastSyncedWebViewRef?.get() === wv
        if (!force &&
            sameWebView &&
            lastSyncedSplit == splitScaleActive &&
            abs(sw - lastSyncedSw) <= 4 &&
            abs(sh - lastSyncedSh) <= 4 &&
            abs(effectiveHostW - lastSyncedHostW) <= 4
        ) {
            return
        }
        lastSyncedWebViewRef = java.lang.ref.WeakReference(wv)
        lastSyncedSw = sw
        lastSyncedSh = sh
        lastSyncedHostW = effectiveHostW
        lastSyncedSplit = splitScaleActive

        val metrics = ViewportConfig.computePaneViewportMetrics(
            slotWidthPx = sw,
            slotHeightPx = sh,
            density = resources.displayMetrics.density,
            hostWidthPx = effectiveHostW,
            isSplitView = splitScaleActive
        )

        var changed = false
        val lp = (wv.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(metrics.targetWidthPx, metrics.targetHeightPx, Gravity.TOP or Gravity.START).also {
                changed = true
            }
        if (lp.width != metrics.targetWidthPx || lp.height != metrics.targetHeightPx || lp.gravity != (Gravity.TOP or Gravity.START)) {
            lp.width = metrics.targetWidthPx
            lp.height = metrics.targetHeightPx
            lp.gravity = Gravity.TOP or Gravity.START
            wv.layoutParams = lp
            changed = true
        }
        wv.isHorizontalScrollBarEnabled = false
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        if (wv.pivotX != 0f) { wv.pivotX = 0f; changed = true }
        if (wv.pivotY != 0f) { wv.pivotY = 0f; changed = true }
        if (abs(wv.scaleX - metrics.scale) > 0.001f) { wv.scaleX = metrics.scale; changed = true }
        if (abs(wv.scaleY - metrics.scale) > 0.001f) { wv.scaleY = metrics.scale; changed = true }
        if (changed) {
            wv.requestLayout()
        }
    }

    private fun createActionChip(
        context: Context,
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isSingleLine = true
        maxLines = 1
        includeFontPadding = false
        ellipsize = null
        setTextColor(fgColor)
        setPadding(context.dpPx(3.5f), context.dpPx(2f), context.dpPx(3.5f), context.dpPx(2f))
        minWidth = 0
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = context.dpPx(4.5f).toFloat()
        }
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = context.dpPx(1.5f)
        }
        setOnClickListener { onClick() }
    }

    fun bindState(
        tab: RunnerTabUiState,
        isSelected: Boolean,
        isSplitView: Boolean
    ) {
        if (!TabThreadPool.isMainThread()) {
            TabThreadPool.runOnUiThread { bindState(tab, isSelected, isSplitView) }
            return
        }
        val stepText = if (tab.isRunning) tab.currentStep.label else "Idle"
        if (lastStepText != stepText || lastIsSplitView != isSplitView) {
            lastStepText = stepText
            titleView.text = if (!isSplitView && tab.isRunning) {
                "T${tabIndex + 1}·$stepText"
            } else {
                "T${tabIndex + 1}"
            }
        }
        if (lastCompletedCount != tab.completedCount) {
            lastCompletedCount = tab.completedCount
            countPill.text = "${tab.completedCount}"
        }

        val hasError = tab.lastError != null
        if (lastIsRunning != tab.isRunning || lastHasError != hasError) {
            (statusDot.background as? GradientDrawable)?.setColor(
                when {
                    tab.isRunning -> accentColor
                    hasError -> AndroidColor.parseColor("#F59E0B")
                    else -> AndroidColor.parseColor("#64748B")
                }
            )
        }

        if (lastIsRunning != tab.isRunning || lastIsSelected != isSelected) {
            val strokeColor = when {
                tab.isRunning && isSelected -> accentColor
                tab.isRunning -> colorMix(accentColor, 0.72f)
                isSelected -> colorMix(accentColor, 0.55f)
                else -> AndroidColor.parseColor("#1F2B3E")
            }
            borderDrawable.setStroke(
                context.dpPx(if (tab.isRunning || isSelected) 1.5f else 1f),
                strokeColor
            )
        }

        if (lastIsRunning != tab.isRunning) {
            toggleBtn.text = if (tab.isRunning) "Stop" else "Run"
            (toggleBtn.background as? GradientDrawable)?.setColor(
                if (tab.isRunning) AndroidColor.parseColor("#4C1D24") else accentFillColor
            )
            toggleBtn.setTextColor(
                if (tab.isRunning) AndroidColor.parseColor("#FCA5A5") else accentColor
            )
            wipeBtn.isEnabled = !tab.isRunning
            wipeBtn.alpha = if (tab.isRunning) 0.35f else 1f
        }

        if (lastIsSplitView != isSplitView) {
            focusBtn.text = if (isSplitView) "Zoom" else "Grid"
            splitScaleActive = isSplitView
        }

        lastIsRunning = tab.isRunning
        lastHasError = hasError
        lastIsSelected = isSelected
        lastIsSplitView = isSplitView
    }

    override fun onDetachedFromWindow() {
        webSlot.removeCallbacks(pendingScaleSync)
        onSelectPane = null
        onToggleRunPane = null
        onWipePane = null
        onToggleFocusPane = null
        super.onDetachedFromWindow()
    }

    private fun colorMix(color: Int, alphaFraction: Float): Int {
        val a = (255 * alphaFraction).roundToInt().coerceIn(0, 255)
        return AndroidColor.argb(a, AndroidColor.red(color), AndroidColor.green(color), AndroidColor.blue(color))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = !allowUserTouch
}

private class MultiPaneLayout(context: Context) : FrameLayout(context) {
    var splitMode: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        if (w <= 0 || h <= 0 || childCount == 0) return

        val gapPx = (4f * resources.displayMetrics.density).roundToInt()
        if (splitMode && childCount >= 4) {
            val colW = ((w - gapPx) / 2).coerceAtLeast(1)
            val rightW = (w - colW - gapPx).coerceAtLeast(1)
            val rowH = ((h - gapPx) / 2).coerceAtLeast(1)
            val bottomH = (h - rowH - gapPx).coerceAtLeast(1)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val slotIdx = (child as? TabWebContainer)?.tabIndex ?: i
                val cw = if (slotIdx % 2 == 0) colW else rightW
                val ch = if (slotIdx < 2) rowH else bottomH
                child.measure(
                    MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY)
                )
            }
        } else {
            val wSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            val hSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            for (i in 0 until childCount) {
                getChildAt(i).measure(wSpec, hSpec)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0 || childCount == 0) return

        for (i in 0 until childCount) {
            (getChildAt(i) as? TabWebContainer)?.hostWidthPx = w
        }

        val gapPx = (4f * resources.displayMetrics.density).roundToInt()
        if (splitMode && childCount >= 4) {
            val colW = ((w - gapPx) / 2).coerceAtLeast(1)
            val rightW = (w - colW - gapPx).coerceAtLeast(1)
            val rowH = ((h - gapPx) / 2).coerceAtLeast(1)
            val bottomH = (h - rowH - gapPx).coerceAtLeast(1)

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val slotIdx = (child as? TabWebContainer)?.tabIndex ?: i
                when (slotIdx) {
                    0 -> child.layout(0, 0, colW, rowH)
                    1 -> child.layout(colW + gapPx, 0, colW + gapPx + rightW, rowH)
                    2 -> child.layout(0, rowH + gapPx, colW, rowH + gapPx + bottomH)
                    else -> child.layout(colW + gapPx, rowH + gapPx, colW + gapPx + rightW, rowH + gapPx + bottomH)
                }
            }
        } else {
            for (i in 0 until childCount) {
                getChildAt(i).layout(0, 0, w, h)
            }
        }
        post {
            for (i in 0 until childCount) {
                (getChildAt(i) as? TabWebContainer)?.syncWebViewScale()
            }
        }
    }
}

private class MultiWebViewHost(
    val root: MultiPaneLayout,
    val containers: List<TabWebContainer>,
    val webViews: MutableList<WebView?>,
    val epochs: MutableList<Int>,
    var isSplitView: Boolean = true,
    var safeIndex: Int = 0,
    var isRunnerVisible: Boolean = true,
    var lastAppliedSplitView: Boolean? = null,
    var lastAppliedSafeIndex: Int = -1,
    var lastAppliedRunnerVisible: Boolean? = null
)

private fun layoutMultiContainers(
    host: MultiWebViewHost,
    isSplitView: Boolean,
    safeIndex: Int,
    isRunnerVisible: Boolean,
    forceRefresh: Boolean = false
) {
    host.isSplitView = isSplitView
    host.safeIndex = safeIndex
    host.isRunnerVisible = isRunnerVisible
    host.root.splitMode = isSplitView

    val modeOrSelectionChanged = forceRefresh ||
        host.lastAppliedSplitView != isSplitView ||
        host.lastAppliedSafeIndex != safeIndex ||
        host.lastAppliedRunnerVisible != isRunnerVisible
    if (!modeOrSelectionChanged) return

    host.lastAppliedSplitView = isSplitView
    host.lastAppliedSafeIndex = safeIndex
    host.lastAppliedRunnerVisible = isRunnerVisible

    if (isSplitView && host.containers.size >= 4) {
        host.containers.forEach { container ->
            if (container.alpha != 1f) container.alpha = 1f
            if (container.visibility != View.VISIBLE) container.visibility = View.VISIBLE
            container.allowUserTouch = isRunnerVisible
        }
        if (isRunnerVisible) {
            host.webViews.forEach { wv ->
                if (!WebViewLifecycleManager.isDestroyed(wv)) {
                    runCatching { wv?.onResume() }
                }
            }
        }
    } else {
        host.containers.forEachIndexed { idx, container ->
            val isSelected = idx == safeIndex
            val targetVisibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            val targetAlpha = if (isSelected) 1f else 0f
            if (container.visibility != targetVisibility) container.visibility = targetVisibility
            if (container.alpha != targetAlpha) container.alpha = targetAlpha
            container.allowUserTouch = isRunnerVisible && isSelected
        }
        if (isRunnerVisible) {
            val activeWv = host.webViews.getOrNull(safeIndex)
            if (!WebViewLifecycleManager.isDestroyed(activeWv)) {
                runCatching { activeWv?.onResume() }
            }
        }
    }
    host.root.requestLayout()
    host.root.post {
        host.containers.forEach { it.syncWebViewScale(force = forceRefresh) }
    }
}

@Composable
fun RunnerScreen(
    tabStates: List<RunnerTabUiState>,
    activeTabIndex: Int,
    tabWebViewEpochs: List<Int>,
    savedPassword: String,
    selectedCountry: Country2Fa,
    telegramConfig: TelegramChannelConfig = TelegramChannelConfig(),
    hasJoinedTelegram: Boolean = false,
    activeExtensionCount: Int = 0,
    isRunnerVisible: Boolean = true,
    onOpenExtensions: () -> Unit = {},
    onGridModeChanged: (Boolean) -> Unit = {},
    onTelegramOpened: (String) -> Unit = {},
    onSelectTab: (Int) -> Unit,
    onAttachWebView: (Int, WebView) -> Unit,
    onDetachWebView: (Int, WebView) -> Unit,
    onPasswordChange: (String) -> Unit,
    onCountryChange: (Country2Fa) -> Unit,
    onStartTab: (Int, String, Country2Fa) -> Unit,
    onStopTab: (Int) -> Unit,
    onStartAll: (String, Country2Fa) -> Unit,
    onStopAll: () -> Unit,
    onWipeTab: (Int) -> Unit,
    onClearTabLogs: (Int) -> Unit,
    licenseStatus: LicenseStatus = LicenseStatus(isValid = false),
    licenseNotice: Pair<String, Boolean>? = null,
    mailProxyEnabled: Boolean = true,
    onToggleMailProxy: (Boolean) -> Unit = {},
    onOpenLicense: () -> Unit = {},
    onDismissLicenseNotice: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val safeIndex = activeTabIndex.coerceIn(0, (tabStates.size - 1).coerceAtLeast(0))
    val activeTab = tabStates.getOrNull(safeIndex) ?: RunnerTabUiState(tabIndex = 0, title = "Tab 1")
    val anyTabRunning = tabStates.any { it.isRunning }
    val allTabsRunning = tabStates.isNotEmpty() && tabStates.all { it.isRunning }

    var hostHolder by remember { mutableStateOf<MultiWebViewHost?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            hostHolder?.let { host ->
                host.webViews.forEachIndexed { idx, wv ->
                    if (wv != null) {
                        onDetachWebView(idx, wv)
                        WebViewLifecycleManager.destroyWebView(wv)
                    }
                }
                host.webViews.replaceAll { null }
            }
            hostHolder = null
        }
    }

    var passwordText by remember(savedPassword) { mutableStateOf(savedPassword) }
    var passwordVisible by remember { mutableStateOf(false) }
    var isSplitView by remember { mutableStateOf(true) }
    var hudExpanded by remember { mutableStateOf(true) }
    var wasAnyRunning by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    var countrySearch by remember { mutableStateOf("") }
    val logListState = rememberLazyListState()

    LaunchedEffect(isSplitView) {
        onGridModeChanged(isSplitView)
    }

    // Auto-fold settings HUD when automation starts so both Split WebViews get full workspace height
    LaunchedEffect(anyTabRunning) {
        if (anyTabRunning && !wasAnyRunning) {
            hudExpanded = false
        }
        wasAnyRunning = anyTabRunning
    }

    // Avoid continuous 60fps pulse recompositions across 4 live WebViews

    val activeLogs = activeTab.logs
    val lastLog = activeLogs.lastOrNull()
    LaunchedEffect(safeIndex, lastLog?.id, logsExpanded) {
        if (logsExpanded && activeLogs.isNotEmpty()) {
            logListState.scrollToItem(activeLogs.lastIndex)
        }
    }

    val tabAccent = when (safeIndex) {
        0 -> EmeraldPrimary
        1 -> CyanTertiary
        2 -> AmberSecondary
        else -> VioletPrimary
    }
    val tabAccentBright = when (safeIndex) {
        0 -> EmeraldBright
        1 -> CyanBright
        2 -> AmberBright
        else -> VioletBright
    }
    val tabContainerAccent = when (safeIndex) {
        0 -> EmeraldContainer
        1 -> CyanContainer
        2 -> AmberContainer
        else -> VioletContainer
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(MidnightBg, MidnightDeep)
                )
            )
    ) {
        if (telegramConfig.hasConfiguredChannel() && !anyTabRunning) {
            TopTelegramChannelBar(
                config = telegramConfig,
                hasJoined = hasJoinedTelegram,
                onChannelOpened = onTelegramOpened,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 2.dp)
            )
        }

        // Compact 4-Tab Selector Strip + 4x Run / Stop All (leaves maximum viewport height for the 4 WebView panes)
        val dockShape = RoundedCornerShape(14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 6.dp,
                    end = 6.dp,
                    top = if (telegramConfig.hasConfiguredChannel() && !anyTabRunning) 2.dp else 4.dp,
                    bottom = 2.dp
                ),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(dockShape)
                    .background(MidnightSurface)
                    .border(1.dp, MidnightOutline.copy(alpha = 0.65f), dockShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabStates.forEach { tab ->
                    val isSelected = tab.tabIndex == safeIndex
                    val accent = when (tab.tabIndex) {
                        0 -> EmeraldPrimary
                        1 -> CyanTertiary
                        2 -> AmberSecondary
                        else -> VioletPrimary
                    }
                    val accentBright = when (tab.tabIndex) {
                        0 -> EmeraldBright
                        1 -> CyanBright
                        2 -> AmberBright
                        else -> VioletBright
                    }
                    val borderColor by animateColorAsState(
                        targetValue = when {
                            isSelected -> accent.copy(alpha = 0.9f)
                            tab.isRunning -> accent.copy(alpha = 0.5f)
                            else -> Color.Transparent
                        },
                        animationSpec = tween(220),
                        label = "tab_border_${tab.tabIndex}"
                    )
                    val cardShape = RoundedCornerShape(10.dp)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(cardShape)
                            .background(
                                if (isSelected) {
                                    Brush.verticalGradient(
                                        listOf(MidnightSurfaceElevated, MidnightSurfaceVariant.copy(alpha = 0.85f))
                                    )
                                } else {
                                    Brush.verticalGradient(
                                        listOf(MidnightDeep.copy(alpha = 0.65f), MidnightDeep.copy(alpha = 0.45f))
                                    )
                                }
                            )
                            .border(1.dp, borderColor, cardShape)
                            .clickable { onSelectTab(tab.tabIndex) }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .testTag("runner_tab_${tab.tabIndex + 1}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                tab.isRunning -> accentBright
                                                tab.lastError != null -> AmberSecondary
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                            }
                                        )
                                )
                                Text(
                                    text = "T${tab.tabIndex + 1}",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    ),
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Surface(
                                    color = accent.copy(alpha = if (isSelected) 0.24f else 0.14f),
                                    shape = RoundedCornerShape(5.dp)
                                ) {
                                    Text(
                                        text = "${tab.completedCount}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp
                                        ),
                                        color = accentBright,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                text = if (tab.isRunning) tab.currentStep.label else "Idle",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = if (tab.isRunning) accentBright else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // 4x Run / Stop All quick batch button
            val batchShape = RoundedCornerShape(12.dp)
            Button(
                onClick = {
                    if (allTabsRunning) {
                        onStopAll()
                    } else {
                        onStartAll(passwordText, selectedCountry)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (allTabsRunning) CrimsonError else EmeraldPrimary,
                    contentColor = if (allTabsRunning) Color.White else MaterialTheme.colorScheme.onPrimary
                ),
                shape = batchShape,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .testTag(if (allTabsRunning) "runner_stop_all_button" else "runner_start_all_button")
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        imageVector = if (allTabsRunning) AppIcons.Stop else AppIcons.Bolt,
                        contentDescription = if (allTabsRunning) "Stop all tabs" else "Start all 4 tabs",
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = if (allTabsRunning) "Stop" else "4x Run",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.5.sp
                        )
                    )
                }
            }
        }

        // Collapsible Active Tab Command Center HUD + Split/Focus Toggle
        val hudShape = RoundedCornerShape(14.dp)
        Surface(
            color = Color.Transparent,
            shape = hudShape,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .clip(hudShape)
                .background(
                    Brush.verticalGradient(
                        listOf(MidnightSurfaceElevated, MidnightSurface)
                    )
                )
                .border(
                    width = 1.dp,
                    brush = if (activeTab.isRunning) {
                        Brush.horizontalGradient(
                            listOf(
                                tabAccent.copy(alpha = 0.78f),
                                tabAccentBright.copy(alpha = 0.45f)
                            )
                        )
                    } else {
                        Brush.horizontalGradient(
                            listOf(
                                MidnightOutline.copy(alpha = 0.85f),
                                MidnightOutline.copy(alpha = 0.5f)
                            )
                        )
                    },
                    shape = hudShape
                )
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clipToBounds()
                    ) {
                        Surface(
                            color = tabContainerAccent.copy(alpha = 0.75f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.border(
                                1.dp,
                                tabAccent.copy(alpha = 0.45f),
                                RoundedCornerShape(8.dp)
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                if (activeTab.isIsolatedProfile) {
                                    Icon(
                                        imageVector = AppIcons.Shield,
                                        contentDescription = "Isolated profile",
                                        tint = tabAccentBright,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                                Text(
                                    text = "T${safeIndex + 1}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = tabAccentBright,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeTab.currentStep.label,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeTab.currentWebUrl.ifBlank {
                                    "${selectedCountry.code} ${selectedCountry.dialCode} • ${if (mailProxyEnabled) "Proxy ON" else "Proxy OFF"}"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // License status quick pill
                        val licValid = licenseStatus.isValid
                        Surface(
                            color = if (licValid) EmeraldContainer.copy(alpha = 0.65f) else CrimsonContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    1.dp,
                                    if (licValid) EmeraldPrimary.copy(alpha = 0.5f) else CrimsonError.copy(alpha = 0.55f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { onOpenLicense() }
                                .padding(horizontal = 7.dp)
                                .testTag("runner_license_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.VpnKey,
                                    contentDescription = "Manage license key",
                                    tint = if (licValid) EmeraldBright else Color(0xFFFCA5A5),
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = if (licValid) {
                                        licenseStatus.duration?.code ?: "OK"
                                    } else {
                                        "Key"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (licValid) EmeraldBright else Color(0xFFFCA5A5)
                                )
                            }
                        }

                        // Active Extensions Quick Pill (works across all 4 tabs)
                        Surface(
                            color = if (activeExtensionCount > 0) VioletContainer.copy(alpha = 0.72f) else MidnightDeep.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    1.dp,
                                    if (activeExtensionCount > 0) VioletPrimary.copy(alpha = 0.55f) else MidnightOutline,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { onOpenExtensions() }
                                .padding(horizontal = 7.dp)
                                .testTag("runner_extensions_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Extension,
                                    contentDescription = "Manage browser extensions",
                                    tint = if (activeExtensionCount > 0) VioletBright else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "$activeExtensionCount",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (activeExtensionCount > 0) VioletBright else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // 4x Grid / Focus Mode toggle
                        Surface(
                            color = if (isSplitView) EmeraldContainer.copy(alpha = 0.65f) else CyanContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    1.dp,
                                    if (isSplitView) EmeraldPrimary.copy(alpha = 0.45f) else CyanTertiary.copy(alpha = 0.45f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { isSplitView = !isSplitView }
                                .padding(horizontal = 8.dp)
                                .testTag("toggle_split_view_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSplitView) AppIcons.Splitscreen else AppIcons.Fullscreen,
                                    contentDescription = if (isSplitView) "4x grid active, tap for focus view" else "Focus view active, tap for 4x grid",
                                    tint = if (isSplitView) EmeraldBright else CyanBright,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (isSplitView) "4x Grid" else "Focus",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (isSplitView) EmeraldBright else CyanBright
                                )
                            }
                        }

                        if (!hudExpanded) {
                            IconButton(
                                onClick = {
                                    if (activeTab.isRunning) {
                                        onStopTab(safeIndex)
                                    } else {
                                        onStartTab(safeIndex, passwordText, selectedCountry)
                                    }
                                },
                                modifier = Modifier.testTag("quick_toggle_tab_button")
                            ) {
                                Icon(
                                    imageVector = if (activeTab.isRunning) AppIcons.Stop else AppIcons.PlayArrow,
                                    contentDescription = if (activeTab.isRunning) "Stop active tab" else "Start active tab",
                                    tint = if (activeTab.isRunning) CrimsonError else tabAccentBright
                                )
                            }
                            IconButton(
                                onClick = { onWipeTab(safeIndex) },
                                enabled = !activeTab.isRunning,
                                modifier = Modifier.testTag("quick_wipe_tab_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.CleaningServices,
                                    contentDescription = "Wipe active tab cookies",
                                    tint = if (!activeTab.isRunning) CyanTertiary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = { hudExpanded = !hudExpanded },
                            modifier = Modifier.testTag("toggle_hud_button")
                        ) {
                            Icon(
                                imageVector = if (hudExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                contentDescription = if (hudExpanded) "Collapse controls" else "Expand controls",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (hudExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = passwordText,
                            onValueChange = {
                                passwordText = it
                                onPasswordChange(it)
                            },
                            enabled = !anyTabRunning,
                            label = {
                                Text(
                                    if (anyTabRunning) "Account Password (locked while running)"
                                    else "Account Password (min 6 chars)"
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Lock,
                                    contentDescription = null,
                                    tint = tabAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.testTag("toggle_password_visibility")
                                ) {
                                    Icon(
                                        imageVector = if (passwordVisible) {
                                            AppIcons.VisibilityOff
                                        } else {
                                            AppIcons.Visibility
                                        },
                                        contentDescription = "Toggle password visibility"
                                    )
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MidnightDeep.copy(alpha = 0.55f),
                                unfocusedContainerColor = MidnightDeep.copy(alpha = 0.35f),
                                focusedBorderColor = tabAccent,
                                unfocusedBorderColor = MidnightOutline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("runner_password_input")
                        )

                        val orderedCountries = remember(selectedCountry) {
                            listOf(selectedCountry) + Country2Fa.entries.filter { it != selectedCountry }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssistChip(
                                onClick = {
                                    if (!anyTabRunning) {
                                        countrySearch = ""
                                        showCountryPicker = true
                                    }
                                },
                                enabled = !anyTabRunning,
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.Public,
                                        contentDescription = "All countries",
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("All (${Country2Fa.entries.size})") },
                                shape = RoundedCornerShape(10.dp),
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = MidnightDeep.copy(alpha = 0.65f),
                                    labelColor = MaterialTheme.colorScheme.onSurface
                                ),
                                border = AssistChipDefaults.assistChipBorder(
                                    enabled = !anyTabRunning,
                                    borderColor = MidnightOutline
                                ),
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .testTag("open_country_picker_button")
                            )
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                items(orderedCountries, key = { it.code }) { country ->
                                    val selected = selectedCountry == country
                                    FilterChip(
                                        selected = selected,
                                        onClick = { if (!anyTabRunning) onCountryChange(country) },
                                        enabled = !anyTabRunning,
                                        label = {
                                            Text(
                                                text = "${country.code} ${country.dialCode}",
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = tabContainerAccent,
                                            selectedLabelColor = tabAccentBright,
                                            containerColor = MidnightDeep.copy(alpha = 0.5f),
                                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = !anyTabRunning,
                                            selected = selected,
                                            borderColor = MidnightOutline,
                                            selectedBorderColor = tabAccent.copy(alpha = 0.7f)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 40.dp)
                                            .testTag("country_chip_${country.code.lowercase()}")
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    if (activeTab.isRunning) {
                                        onStopTab(safeIndex)
                                    } else {
                                        onStartTab(safeIndex, passwordText, selectedCountry)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (activeTab.isRunning) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        tabAccent
                                    },
                                    contentColor = if (activeTab.isRunning) {
                                        MaterialTheme.colorScheme.onError
                                    } else {
                                        MidnightDeep
                                    }
                                ),
                                shape = RoundedCornerShape(14.dp),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(if (activeTab.isRunning) "runner_stop_button" else "runner_start_button")
                            ) {
                                Icon(
                                    imageVector = if (activeTab.isRunning) AppIcons.Stop else AppIcons.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (activeTab.isRunning) {
                                        "${stringResource(R.string.stop_task)} Tab ${safeIndex + 1}"
                                    } else {
                                        "${stringResource(R.string.start_task)} Tab ${safeIndex + 1}"
                                    },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }

                            OutlinedButton(
                                onClick = { onWipeTab(safeIndex) },
                                enabled = !activeTab.isRunning,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = MidnightDeep.copy(alpha = 0.45f),
                                    contentColor = tabAccentBright
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("runner_wipe_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.CleaningServices,
                                    contentDescription = "Wipe this tab cookies and session",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Wipe T${safeIndex + 1}",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }

                        // GrabMail.io Mail-Only Proxy Pool ON/OFF Toggle (26 sticky IPs, auto-rotates on 429)
                        Surface(
                            color = MidnightDeep.copy(alpha = 0.52f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    width = 1.dp,
                                    color = if (mailProxyEnabled) EmeraldPrimary.copy(alpha = 0.45f) else MidnightOutline.copy(alpha = 0.7f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Public,
                                        contentDescription = null,
                                        tint = if (mailProxyEnabled) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "GrabMail Proxy (Mail Only)",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (mailProxyEnabled) "26 sticky IPs • auto-rotate on 429" else "Direct connection (proxy bypassed)",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = if (mailProxyEnabled) EmeraldBright.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = { onToggleMailProxy(!mailProxyEnabled) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (mailProxyEnabled) EmeraldContainer.copy(alpha = 0.78f) else MidnightSurface,
                                        contentColor = if (mailProxyEnabled) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(
                                        width = 1.dp,
                                        color = if (mailProxyEnabled) EmeraldPrimary.copy(alpha = 0.7f) else MidnightOutline
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("runner_proxy_toggle_button")
                                ) {
                                    Text(
                                        text = if (mailProxyEnabled) "Proxy ON" else "Proxy OFF",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (licenseNotice != null && licenseNotice.second) {
            Surface(
                color = CrimsonContainer.copy(alpha = 0.75f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .border(1.dp, CrimsonError.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .testTag("runner_license_notice")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = licenseNotice.first,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFEE2E2),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            onDismissLicenseNotice()
                            onOpenLicense()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Activate", color = CyanBright, fontWeight = FontWeight.Bold)
                    }
                    IconButton(
                        onClick = onDismissLicenseNotice,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Close,
                            contentDescription = "Dismiss",
                            tint = Color(0xFFFEE2E2),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        // Simultaneous 4-WebView Viewport (all 4 WebViews visible together in 2x2 Grid, or zoomed in Focus Mode)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .clipToBounds()
        ) {
            AndroidView(
                factory = { ctx ->
                    val root = MultiPaneLayout(ctx).apply {
                        clipChildren = true
                        clipToPadding = true
                        setBackgroundColor(AndroidColor.TRANSPARENT)
                        splitMode = isSplitView
                    }
                    val tabCount = 4
                    val containers = List(tabCount) { idx ->
                        TabWebContainer(ctx, idx).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            visibility = View.VISIBLE
                        }
                    }
                    val webViews = MutableList<WebView?>(tabCount) { null }
                    val epochs = MutableList(tabCount) { idx -> tabWebViewEpochs.getOrElse(idx) { 0 } }
                    containers.forEachIndexed { idx, container ->
                        val wv = WebView(ctx).apply {
                            setBackgroundColor(AndroidColor.parseColor("#070D1A"))
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                        container.webSlot.addView(wv, 0)
                        root.addView(container)
                        webViews[idx] = wv
                        onAttachWebView(idx, wv)
                    }
                    val host = MultiWebViewHost(
                        root = root,
                        containers = containers,
                        webViews = webViews,
                        epochs = epochs,
                        isSplitView = isSplitView,
                        safeIndex = safeIndex,
                        isRunnerVisible = isRunnerVisible
                    )
                    root.post {
                        layoutMultiContainers(host, host.isSplitView, host.safeIndex, host.isRunnerVisible, forceRefresh = true)
                        containers.forEach { it.syncWebViewScale() }
                    }
                    hostHolder = host
                    root
                },
                update = { _ ->
                    val host = hostHolder ?: return@AndroidView
                    var anyRebuilt = false
                    for (idx in host.containers.indices) {
                        val container = host.containers[idx]
                        val targetEpoch = tabWebViewEpochs.getOrElse(idx) { 0 }
                        if (host.epochs[idx] != targetEpoch) {
                            anyRebuilt = true
                            host.epochs[idx] = targetEpoch
                            val oldWv = host.webViews[idx]
                            if (oldWv != null) {
                                runCatching { onDetachWebView(idx, oldWv) }
                                container.webSlot.removeView(oldWv)
                                WebViewLifecycleManager.destroyWebView(oldWv)
                            }
                            val freshWv = WebView(host.root.context).apply {
                                setBackgroundColor(AndroidColor.parseColor("#070D1A"))
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                            container.webSlot.addView(freshWv, 0)
                            host.webViews[idx] = freshWv
                            onAttachWebView(idx, freshWv)
                            container.syncWebViewScale(force = true)
                            if (!WebViewLifecycleManager.isDestroyed(freshWv)) {
                                runCatching { freshWv.onResume() }
                            }
                            container.webSlot.post {
                                if (!WebViewLifecycleManager.isDestroyed(freshWv)) {
                                    container.syncWebViewScale(force = true)
                                    runCatching {
                                        freshWv.onResume()
                                        freshWv.requestLayout()
                                        freshWv.invalidate()
                                    }
                                    container.requestLayout()
                                    host.root.requestLayout()
                                }
                            }
                        }

                        val tab = tabStates.getOrNull(idx)
                            ?: RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}")
                        container.onSelectPane = { onSelectTab(idx) }
                        container.onToggleRunPane = {
                            if (tab.isRunning) {
                                onStopTab(idx)
                            } else {
                                onStartTab(idx, passwordText, selectedCountry)
                            }
                        }
                        container.onWipePane = { onWipeTab(idx) }
                        container.onToggleFocusPane = {
                            if (isSplitView) {
                                onSelectTab(idx)
                                isSplitView = false
                            } else {
                                isSplitView = true
                            }
                        }
                        container.bindState(
                            tab = tab,
                            isSelected = idx == safeIndex,
                            isSplitView = isSplitView
                        )
                    }
                    layoutMultiContainers(host, isSplitView, safeIndex, isRunnerVisible, forceRefresh = anyRebuilt)
                },
                onRelease = { _ ->
                    hostHolder?.let { host ->
                        host.webViews.forEachIndexed { idx, wv ->
                            if (wv != null) {
                                runCatching { onDetachWebView(idx, wv) }
                                host.containers[idx].webSlot.removeView(wv)
                                WebViewLifecycleManager.destroyWebView(wv)
                            }
                        }
                        host.webViews.replaceAll { null }
                    }
                    hostHolder = null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            )
        }

        // Compact Per-Tab Live Terminal Log Drawer (shows latest line inline even when collapsed)
        Surface(
            color = MidnightSurface,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MidnightOutline.copy(alpha = 0.55f)
                )
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = AppIcons.Terminal,
                                contentDescription = null,
                                tint = tabAccentBright,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "T${safeIndex + 1} LOG",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = tabAccentBright,
                                maxLines = 1,
                                softWrap = false
                            )
                            Surface(
                                color = tabContainerAccent.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "${activeLogs.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tabAccentBright,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                            if (!logsExpanded && lastLog != null) {
                                Text(
                                    text = lastLog.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (lastLog.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onClearTabLogs(safeIndex) },
                                enabled = activeLogs.isNotEmpty(),
                                modifier = Modifier.testTag("clear_logs_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.DeleteSweep,
                                    contentDescription = "Clear tab logs",
                                    tint = if (activeLogs.isNotEmpty()) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { logsExpanded = !logsExpanded },
                                modifier = Modifier.testTag("toggle_logs_button")
                            ) {
                                Icon(
                                    imageVector = if (logsExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                    contentDescription = if (logsExpanded) "Hide logs" else "Show logs",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (logsExpanded) {
                        LazyColumn(
                            state = logListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(84.dp)
                                .padding(bottom = 5.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MidnightDeep)
                                .border(
                                    width = 1.dp,
                                    color = MidnightOutline.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (activeLogs.isEmpty()) {
                                item {
                                    Text(
                                        text = "Tab ${safeIndex + 1} ready. Start this tab or tap 4x Run to watch all 4 tabs live.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                items(activeLogs, key = { it.id }) { log ->
                                    val msgLower = log.message.lowercase()
                                    val logColor = when {
                                        log.isError -> MaterialTheme.colorScheme.error
                                        msgLower.contains("saved account") || msgLower.contains("completed") -> EmeraldBright
                                        msgLower.contains("cleared") -> CyanBright
                                        else -> MaterialTheme.colorScheme.onBackground
                                    }
                                    Text(
                                        text = "[${log.timestamp}] ${log.message}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = logColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCountryPicker) {
        val filteredCountries = remember(countrySearch) {
            val q = countrySearch.trim().lowercase()
            if (q.isBlank()) {
                Country2Fa.entries
            } else {
                Country2Fa.entries.filter {
                    it.displayName.lowercase().contains(q) ||
                        it.code.lowercase().contains(q) ||
                        it.dialCode.contains(q)
                }
            }
        }
        AlertDialog(
            onDismissRequest = { showCountryPicker = false },
            containerColor = MidnightSurface,
            title = { Text("Select 2FA Country (${Country2Fa.entries.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = countrySearch,
                        onValueChange = { countrySearch = it },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        leadingIcon = {
                            Icon(imageVector = AppIcons.Search, contentDescription = null)
                        },
                        placeholder = { Text("Search country or code (+91, UK...)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("country_search_input")
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredCountries, key = { it.code }) { country ->
                            val isSelected = country == selectedCountry
                            Surface(
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MidnightSurfaceElevated
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                        } else {
                                            MidnightOutline.copy(alpha = 0.45f)
                                        },
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        onCountryChange(country)
                                        showCountryPicker = false
                                    }
                                    .testTag("country_dialog_item_${country.code.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${country.displayName} (${country.code})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                        Text(
                                            text = country.dialCode,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = AppIcons.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCountryPicker = false }) {
                    Text("Close")
                }
            }
        )
    }
}
