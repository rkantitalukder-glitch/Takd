package com.example.automation

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

sealed class WebViewHealthState {
    data object Ready : WebViewHealthState()
    data class Loading(val reason: String, val progress: Int = 0) : WebViewHealthState()
    data class NetworkError(val reason: String, val httpStatus: Int = 0) : WebViewHealthState()
    data class BlackScreen(val reason: String, val url: String) : WebViewHealthState()
    data class TimedOut(val stalledMs: Long, val lastUrl: String) : WebViewHealthState()
}

enum class AutomationFlowState {
    UNKNOWN,
    STANDBY,
    NETWORK_OR_BLANK,
    ACCESS_DENIED,
    RATE_LIMITED,
    META_LOGIN_OR_SIGNUP,
    META_DOB_PASSWORD,
    META_PROFILE_DETAILS,
    META_CONFIRM_ACCOUNT,
    META_OTP_REQUIRED,
    MUSE_AI_AUTH_OR_EMAIL,
    MUSE_AI_OTP_REQUIRED,
    MUSE_AI_READY,
    HUMAN_VERIFICATION_CAPTCHA,
    VERIFICATION_SELFIE,
    JOIN_WAITLIST,
    ACCOUNTS_CENTER_CONTACT,
    ACCOUNTS_CENTER_2FA,
    META_LOGGED_IN
}

sealed class RecoveryAction {
    data class ReloadWithBackoff(
        val attempt: Int,
        val maxAttempts: Int,
        val backoffMs: Long,
        val reason: String,
        val isNetworkIssue: Boolean
    ) : RecoveryAction()

    data class RebuildStalledWebView(
        val reason: String,
        val timedOut: Boolean
    ) : RecoveryAction()
}

/**
 * Monitors WebView DOM & responsiveness every 2.4s to distinguish true interactive readiness
 * from loading spinners, network error screens, black/blank screens, and 35s hangs.
 */
class WebViewStateDetector(
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val watchdogTimeoutMs: Long = DEFAULT_WATCHDOG_TIMEOUT_MS,
    private val maxAutoRetries: Int = DEFAULT_MAX_RETRIES
) {
    @Volatile
    var lastHeartbeatMs: Long = System.currentTimeMillis()
        private set

    @Volatile
    var lastProgressFingerprint: String = ""
        private set

    @Volatile
    var autoRetryCount: Int = 0
        private set

    @Volatile
    var consecutiveBlackScreens: Int = 0
        private set

    @Volatile
    var consecutiveNetErrors: Int = 0
        private set

    @Volatile
    var latestHealthState: WebViewHealthState = WebViewHealthState.Ready
        private set

    fun reset() {
        lastHeartbeatMs = System.currentTimeMillis()
        lastProgressFingerprint = ""
        autoRetryCount = 0
        consecutiveBlackScreens = 0
        consecutiveNetErrors = 0
        latestHealthState = WebViewHealthState.Ready
    }

    fun markHeartbeat(fingerprint: String = "") {
        lastHeartbeatMs = System.currentTimeMillis()
        if (fingerprint.isNotBlank() && fingerprint != lastProgressFingerprint) {
            lastProgressFingerprint = fingerprint
        }
    }

    fun markStepProgress(stepKey: String) {
        lastHeartbeatMs = System.currentTimeMillis()
        lastProgressFingerprint = "step:$stepKey"
        autoRetryCount = 0
        consecutiveBlackScreens = 0
        consecutiveNetErrors = 0
    }

    fun evaluateTimeout(
        currentUrl: String,
        nowMs: Long = System.currentTimeMillis(),
        effectiveWatchdogTimeoutMs: Long = watchdogTimeoutMs
    ): WebViewHealthState.TimedOut? {
        val stalled = nowMs - lastHeartbeatMs
        return if (stalled >= effectiveWatchdogTimeoutMs) {
            WebViewHealthState.TimedOut(stalledMs = stalled, lastUrl = currentUrl)
        } else {
            null
        }
    }

    fun nextRecoveryAction(state: WebViewHealthState, suppressReload: Boolean = false): RecoveryAction? {
        latestHealthState = state
        return when (state) {
            is WebViewHealthState.Ready -> {
                autoRetryCount = 0
                consecutiveBlackScreens = 0
                consecutiveNetErrors = 0
                null
            }
            is WebViewHealthState.Loading -> {
                // Active spinner/load counts as forward motion; clear transient black-screen strikes
                consecutiveBlackScreens = 0
                null
            }
            is WebViewHealthState.NetworkError -> {
                if (suppressReload) {
                    consecutiveNetErrors = 0
                    return null
                }
                consecutiveNetErrors++
                consecutiveBlackScreens = 0
                if (autoRetryCount < maxAutoRetries) {
                    autoRetryCount++
                    val backoff = (1_800L * autoRetryCount).coerceAtMost(8_500L)
                    RecoveryAction.ReloadWithBackoff(
                        attempt = autoRetryCount,
                        maxAttempts = maxAutoRetries,
                        backoffMs = backoff,
                        reason = state.reason,
                        isNetworkIssue = true
                    )
                } else {
                    autoRetryCount = 0
                    RecoveryAction.RebuildStalledWebView(
                        reason = "Network error persisted after $maxAutoRetries retries (${state.reason})",
                        timedOut = false
                    )
                }
            }
            is WebViewHealthState.BlackScreen -> {
                if (suppressReload) {
                    consecutiveBlackScreens = 0
                    return null
                }
                consecutiveBlackScreens++
                consecutiveNetErrors = 0
                // Require 4 consecutive blank-screen polls (~12s after 5s grace) before reloading mid-flow
                if (consecutiveBlackScreens < 4) {
                    null
                } else if (autoRetryCount < maxAutoRetries) {
                    autoRetryCount++
                    val backoff = (1_600L * autoRetryCount).coerceAtMost(7_000L)
                    RecoveryAction.ReloadWithBackoff(
                        attempt = autoRetryCount,
                        maxAttempts = maxAutoRetries,
                        backoffMs = backoff,
                        reason = state.reason,
                        isNetworkIssue = false
                    )
                } else {
                    autoRetryCount = 0
                    consecutiveBlackScreens = 0
                    RecoveryAction.RebuildStalledWebView(
                        reason = "Black screen persisted after $maxAutoRetries retries (${state.reason})",
                        timedOut = false
                    )
                }
            }
            is WebViewHealthState.TimedOut -> {
                if (suppressReload) {
                    return null
                }
                autoRetryCount = 0
                consecutiveBlackScreens = 0
                consecutiveNetErrors = 0
                RecoveryAction.RebuildStalledWebView(
                    reason = "Tab unresponsive for ${state.stalledMs / 1000}s (Time Out)",
                    timedOut = true
                )
            }
        }
    }

    fun startMonitorLoop(
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher,
        isTabActive: () -> Boolean,
        probeState: suspend () -> WebViewHealthState,
        onRecoveryAction: suspend (RecoveryAction) -> Unit,
        shouldSuppressRecovery: () -> Boolean = { false }
    ): Job = scope.launch(dispatcher) {
        reset()
        while (isActive && isTabActive()) {
            delay(pollIntervalMs)
            if (!isActive || !isTabActive()) break
            val state = runCatching { probeState() }.getOrElse {
                evaluateTimeout("") ?: WebViewHealthState.Loading("Waiting for JS bridge", 0)
            }
            val action = nextRecoveryAction(state, suppressReload = shouldSuppressRecovery())
            if (action != null) {
                onRecoveryAction(action)
                lastHeartbeatMs = System.currentTimeMillis()
            }
        }
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 2_200L
        const val DEFAULT_WATCHDOG_TIMEOUT_MS = 120_000L
        const val CHECKPOINT_WATCHDOG_TIMEOUT_MS = 360_000L
        const val DEFAULT_MAX_RETRIES = 6

        val DOM_PROBE_JS: String = """
            (function() {
              try {
                var href = String(window.location.href || '');
                var lowerHref = href.toLowerCase();
                var rs = String(document.readyState || '');
                var body = document.body;
                var bodyText = ((body && body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim();
                var lowerBody = bodyText.toLowerCase();
                var pb = document.querySelectorAll('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], svg[aria-label*="Loading" i], [class*="spinner" i], [class*="loader" i], [class*="loading-indicator" i], [data-testid*="spinner" i], [data-testid*="loading" i], [class*="animate-spin" i]');
                var activeSpinner = false;
                for (var i = 0; i < pb.length; i++) {
                  var st = null;
                  try { st = window.getComputedStyle(pb[i]); } catch(e) {}
                  if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05)) continue;
                  var r = pb[i].getBoundingClientRect();
                  if (r && r.width >= 6 && r.height >= 6) { activeSpinner = true; break; }
                }
                if (!activeSpinner) {
                  var svgs = document.querySelectorAll('svg');
                  for (var si = 0; si < Math.min(svgs.length, 40); si++) {
                    try {
                      var sst = window.getComputedStyle(svgs[si]);
                      var anim = (sst.animationName || '').toLowerCase();
                      if (anim && anim !== 'none') {
                        var sr = svgs[si].getBoundingClientRect();
                        if (sr && sr.width >= 10 && sr.height >= 10) { activeSpinner = true; break; }
                      }
                    } catch(e) {}
                  }
                }
                var loadingPhrases = [
                  'loading', 'please wait', 'one moment', 'logging in', 'signing in',
                  'creating your account', 'verifying', 'checking', 'submitting', 'uploading', 'redirecting'
                ];
                var hasLoadingPhrase = bodyText.length < 320 && loadingPhrases.some(function(p) {
                  return lowerBody.includes(p);
                });
                var hasCheckpointInteractive = !!document.querySelector(
                  'input[type="file"], table.rc-imageselect-table, [class*="imageselect" i], .recaptcha-checkbox-border, #recaptcha-anchor, [class*="cf-turnstile" i], [data-sitekey], iframe[src*="captcha" i], iframe[src*="recaptcha" i], iframe[src*="hcaptcha" i], iframe[src*="turnstile" i], iframe[src*="arkose" i], iframe[src*="challenges.cloudflare.com" i], iframe[title*="recaptcha" i], iframe[title*="challenge" i], iframe[title*="human" i]'
                ) || lowerHref.includes('checkpoint') || lowerBody.includes("confirm that you're human") || lowerBody.includes("confirm you're human") || lowerBody.includes('verify you are human') || lowerBody.includes('upload verification selfie');
                var interactiveCount = document.querySelectorAll('button, input, a[href], select, textarea, iframe, [role="button"], [role="combobox"], [role="option"], [role="checkbox"], [role="menuitem"]').length;
                var bodyRect = body ? body.getBoundingClientRect() : null;
                var rootHeight = bodyRect ? Math.round(bodyRect.height) : 0;
                var mediaCount = document.querySelectorAll('svg, canvas, form, img, iframe').length;
                var isJoinWaitlist = lowerBody.includes('join waitlist') || lowerBody.includes('join the waitlist') || lowerBody.includes('join wait list') || lowerBody.includes("you're on the waitlist") || lowerBody.includes('on the waitlist');
                var isMuseHost = lowerHref.includes('muse.ai');
                var hasOtpInput = !!document.querySelector('input[autocomplete="one-time-code"], input[inputmode="numeric"], input[maxlength="1"], input[maxlength="6"], input[name*="code" i], input[name*="otp" i], input[name*="passcode" i], input[aria-label*="code" i], input[placeholder*="code" i], input[placeholder*="otp" i], input[placeholder*="passcode" i]');
                var hasPasswordInput = !!document.querySelector('input[type="password"]');
                var hasEmailInput = !!document.querySelector('input[type="email"], input[inputmode="email"], input[name="email"], input[autocomplete="email"]');
                var hasHumanCheck = lowerBody.includes("confirm that you're human") || lowerBody.includes("confirm you're human") || lowerBody.includes('human verification') || lowerBody.includes('verify you are human') || lowerBody.includes('verify that you are human') || lowerBody.includes('verify you are not a robot') || hasCheckpointInteractive;
                var hasSelfiePrompt = !!document.querySelector('input[type="file"]') || lowerBody.includes('upload verification selfie') || lowerBody.includes('upload a selfie') || lowerBody.includes('upload image');
                return JSON.stringify({
                  url: href,
                  readyState: rs,
                  textLen: bodyText.length,
                  lowerBodySample: lowerBody.slice(0, 480),
                  spinner: activeSpinner || hasLoadingPhrase,
                  hasCheckpointInteractive: hasCheckpointInteractive,
                  interactiveCount: interactiveCount,
                  mediaCount: mediaCount,
                  rootHeight: rootHeight,
                  isJoinWaitlist: isJoinWaitlist,
                  isMuseHost: isMuseHost,
                  hasOtpInput: hasOtpInput,
                  hasPasswordInput: hasPasswordInput,
                  hasEmailInput: hasEmailInput,
                  hasHumanCheck: hasHumanCheck,
                  hasSelfiePrompt: hasSelfiePrompt
                });
              } catch (e) {
                return JSON.stringify({ error: String(e && e.message || e) });
              }
            })();
        """.trimIndent()

        fun interpretProbe(
            rawProbeJson: String?,
            fallbackUrl: String,
            mainFrameError: String?,
            mainFrameHttpStatus: Int,
            isDeviceOnline: Boolean,
            loadProgress: Int,
            isNativeLoading: Boolean,
            lastHeartbeatMs: Long,
            watchdogTimeoutMs: Long = DEFAULT_WATCHDOG_TIMEOUT_MS,
            nowMs: Long = System.currentTimeMillis(),
            isInteractiveCheckpoint: Boolean = false
        ): WebViewHealthState {
            if (!isDeviceOnline) {
                return WebViewHealthState.NetworkError("No Internet connection", mainFrameHttpStatus)
            }
            if (!mainFrameError.isNullOrBlank()) {
                return WebViewHealthState.NetworkError(mainFrameError, mainFrameHttpStatus)
            }
            if (mainFrameHttpStatus >= 500) {
                return WebViewHealthState.NetworkError("Server error HTTP $mainFrameHttpStatus", mainFrameHttpStatus)
            }

            val effectiveWatchdogMs = if (isInteractiveCheckpoint) {
                maxOf(watchdogTimeoutMs, CHECKPOINT_WATCHDOG_TIMEOUT_MS)
            } else {
                watchdogTimeoutMs
            }

            val stalledMs = nowMs - lastHeartbeatMs
            if (rawProbeJson.isNullOrBlank() || rawProbeJson == "null") {
                return when {
                    stalledMs >= effectiveWatchdogMs -> WebViewHealthState.TimedOut(stalledMs, fallbackUrl)
                    isInteractiveCheckpoint || isNativeLoading || loadProgress in 1..99 || stalledMs < 24_000L ->
                        WebViewHealthState.Loading(
                            if (isInteractiveCheckpoint) "Waiting for security verification" else "Waiting for page/JS bridge",
                            loadProgress
                        )
                    else -> WebViewHealthState.BlackScreen("JS bridge unresponsive / empty render", fallbackUrl)
                }
            }

            val json = runCatching {
                if (rawProbeJson.trim().startsWith("\"")) {
                    val unwrapped = org.json.JSONTokener(rawProbeJson.trim()).nextValue().toString()
                    JSONObject(unwrapped)
                } else {
                    JSONObject(rawProbeJson.trim())
                }
            }.getOrNull() ?: return WebViewHealthState.BlackScreen("Malformed DOM state", fallbackUrl)

            if (json.has("error")) {
                return WebViewHealthState.BlackScreen("DOM error: ${json.optString("error")}", fallbackUrl)
            }

            val url = json.optString("url", fallbackUrl).ifBlank { fallbackUrl }
            val lowerUrl = url.lowercase()
            val rs = json.optString("readyState", "").lowercase()
            val textLen = json.optInt("textLen", 0)
            val bodySample = json.optString("lowerBodySample", "")
            val spinner = json.optBoolean("spinner", false)
            val domCheckpoint = json.optBoolean("hasCheckpointInteractive", false)
            val interactiveCount = json.optInt("interactiveCount", 0)
            val mediaCount = json.optInt("mediaCount", 0)
            val rootHeight = json.optInt("rootHeight", 0)

            val hasNetworkSignature = lowerUrl.startsWith("chrome-error://") ||
                bodySample.contains("no internet") ||
                bodySample.contains("connection lost") ||
                bodySample.contains("webpage not available") ||
                bodySample.contains("this site can't be reached") ||
                bodySample.contains("err_internet_disconnected") ||
                bodySample.contains("err_name_not_resolved") ||
                bodySample.contains("err_connection_timed_out") ||
                bodySample.contains("err_timed_out") ||
                bodySample.contains("err_connection_reset") ||
                bodySample.contains("err_connection_closed") ||
                bodySample.contains("err_tunnel_connection_failed") ||
                bodySample.contains("err_proxy_connection_failed") ||
                bodySample.contains("err_address_unreachable") ||
                bodySample.contains("err_network_changed") ||
                bodySample.contains("err_empty_response") ||
                bodySample.contains("dns_probe_finished") ||
                bodySample.contains("ssl handshake failed") ||
                bodySample.contains("502 bad gateway") ||
                bodySample.contains("503 service unavailable") ||
                bodySample.contains("504 gateway timeout") ||
                bodySample.contains("net::err_")

            if (hasNetworkSignature) {
                return WebViewHealthState.NetworkError("Network error page detected", mainFrameHttpStatus)
            }

            val isBrokenErrorShell = textLen < 240 && interactiveCount <= 3 && (
                bodySample.contains("this page isn't available") ||
                    bodySample.contains("isn't available at the moment") ||
                    bodySample.contains("error loading page") ||
                    (bodySample.contains("sorry, something went wrong") && bodySample.contains("try again"))
                )
            if (isBrokenErrorShell) {
                return WebViewHealthState.NetworkError("Broken page / Meta temporary load error", mainFrameHttpStatus)
            }

            val isStandby = lowerUrl.startsWith("https://localhost/") || lowerUrl == "about:blank" || lowerUrl.isBlank()
            if (isStandby) {
                return WebViewHealthState.Ready
            }

            val checkpointTimeoutMs = if (isInteractiveCheckpoint || domCheckpoint) {
                maxOf(effectiveWatchdogMs, CHECKPOINT_WATCHDOG_TIMEOUT_MS)
            } else {
                effectiveWatchdogMs
            }

            if (stalledMs >= checkpointTimeoutMs) {
                return WebViewHealthState.TimedOut(stalledMs, url)
            }

            if (spinner || (rs != "complete" && isNativeLoading)) {
                return WebViewHealthState.Loading(
                    reason = if (spinner) "Active page spinner/loader" else "Document $rs",
                    progress = loadProgress
                )
            }

            if (isInteractiveCheckpoint || domCheckpoint) {
                return if (interactiveCount > 0 || mediaCount > 0 || textLen > 8 || rs == "complete") {
                    WebViewHealthState.Ready
                } else {
                    WebViewHealthState.Loading("Loading security verification", loadProgress)
                }
            }

            // Never rely on onPageFinished alone: require actual DOM elements or visible content height
            val hasRenderedDom = interactiveCount > 0 || textLen > 12 || (mediaCount > 0 && rootHeight > 24)
            if (!hasRenderedDom && (isNativeLoading || loadProgress in 1..99)) {
                return WebViewHealthState.Loading("Rendering DOM", loadProgress)
            }
            if (!hasRenderedDom && rs == "complete") {
                return if (stalledMs < 5_000L) {
                    WebViewHealthState.Loading("Hydrating page", loadProgress)
                } else {
                    WebViewHealthState.BlackScreen("Blank/unpainted DOM (0 interactive elements)", url)
                }
            }

            if (!hasRenderedDom && !isNativeLoading) {
                return if (stalledMs < 5_000L) {
                    WebViewHealthState.Loading("Waiting for DOM paint", loadProgress)
                } else {
                    WebViewHealthState.BlackScreen("Frozen/empty viewport ($rs)", url)
                }
            }

            return if (rs == "complete" || interactiveCount > 0) {
                WebViewHealthState.Ready
            } else {
                WebViewHealthState.Loading("Waiting for interactive DOM", loadProgress)
            }
        }

        fun classifyAutomationFlowState(
            url: String,
            lowerBody: String,
            hasOtpInput: Boolean = false,
            hasEmailInput: Boolean = false,
            hasPasswordInput: Boolean = false,
            hasHumanVerification: Boolean = false,
            hasCaptchaChallenge: Boolean = false,
            hasSelfiePrompt: Boolean = false,
            httpStatus: Int = 200
        ): AutomationFlowState {
            val u = url.lowercase()
            val norm = lowerBody.replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()

            if (u.isBlank() || u == "about:blank" || u.startsWith("https://localhost/")) {
                return AutomationFlowState.STANDBY
            }
            if (u.startsWith("chrome-error://") || norm.contains("webpage not available") || norm.contains("net::err_")) {
                return AutomationFlowState.NETWORK_OR_BLANK
            }
            if (httpStatus == 403 ||
                norm.contains("you are not allowed to access this page") ||
                norm.contains("you don't have permission to access") ||
                (norm.contains("access denied") && (norm.length < 480 || norm.contains("reference #")))
            ) {
                return AutomationFlowState.ACCESS_DENIED
            }
            if (httpStatus == 429 || norm.contains("too many requests") || norm.contains("rate limit")) {
                return AutomationFlowState.RATE_LIMITED
            }
            if (hasSelfiePrompt ||
                norm.contains("upload verification selfie") ||
                norm.contains("upload a selfie") ||
                norm.contains("take a selfie")
            ) {
                return AutomationFlowState.VERIFICATION_SELFIE
            }
            if (hasCaptchaChallenge ||
                hasHumanVerification ||
                norm.contains("confirm that you're human") ||
                norm.contains("confirm you're human") ||
                norm.contains("human verification") ||
                norm.contains("verify you are human") ||
                norm.contains("verify that you are human") ||
                norm.contains("verify you are not a robot") ||
                norm.contains("select all images") ||
                norm.contains("select all squares")
            ) {
                return AutomationFlowState.HUMAN_VERIFICATION_CAPTCHA
            }

            val isJoinWaitlist = norm.contains("join waitlist") ||
                norm.contains("join the waitlist") ||
                norm.contains("join wait list") ||
                norm.contains("you're on the waitlist") ||
                norm.contains("on the waitlist") ||
                norm.contains("joined the waitlist")
            if (isJoinWaitlist) {
                return AutomationFlowState.JOIN_WAITLIST
            }

            if (u.contains("muse.ai")) {
                val hasOtpPhrase = hasOtpInput ||
                    norm.contains("enter code") ||
                    norm.contains("enter the code") ||
                    norm.contains("verification code") ||
                    norm.contains("check your email") ||
                    norm.contains("we emailed you") ||
                    norm.contains("sent a code") ||
                    norm.contains("one-time code") ||
                    norm.contains("one-time passcode") ||
                    norm.contains("passcode") ||
                    norm.contains("6-digit") ||
                    norm.contains("otp")
                if (hasOtpPhrase) return AutomationFlowState.MUSE_AI_OTP_REQUIRED
                if (hasEmailInput || norm.contains("sign in") || norm.contains("log in") || norm.contains("sign up") || norm.contains("continue with email") || norm.contains("get started")) {
                    return AutomationFlowState.MUSE_AI_AUTH_OR_EMAIL
                }
                return AutomationFlowState.MUSE_AI_READY
            }

            val hasMetaOtpPhrase = hasOtpInput ||
                norm.contains("enter your code") ||
                norm.contains("enter confirmation code") ||
                norm.contains("enter the confirmation code") ||
                norm.contains("enter the 6-digit code") ||
                norm.contains("check your email") ||
                norm.contains("we sent a code") ||
                norm.contains("edit mobile number or email")
            if (hasMetaOtpPhrase) {
                return AutomationFlowState.META_OTP_REQUIRED
            }

            if (u.contains("accountscenter.meta.com")) {
                if (u.contains("two_factor") || norm.contains("two-factor authentication") || norm.contains("authentication app")) {
                    return AutomationFlowState.ACCOUNTS_CENTER_2FA
                }
                if (u.contains("contact_points") || norm.contains("contact info") || norm.contains("add mobile number") || norm.contains("delete email")) {
                    return AutomationFlowState.ACCOUNTS_CENTER_CONTACT
                }
            }

            if (norm.contains("confirm your account")) {
                return AutomationFlowState.META_CONFIRM_ACCOUNT
            }
            if (norm.contains("edit your meta ai details") || norm.contains("name (optional)")) {
                return AutomationFlowState.META_PROFILE_DETAILS
            }
            if (norm.contains("what's your birthday") || hasPasswordInput) {
                return AutomationFlowState.META_DOB_PASSWORD
            }
            if (norm.contains("where should we start") ||
                norm.contains("what can i do for you") ||
                norm.contains("ask meta ai") ||
                (norm.contains("meta quest") && norm.contains("log out"))
            ) {
                return AutomationFlowState.META_LOGGED_IN
            }
            if (u.contains("auth.meta.com") || hasEmailInput || norm.contains("log in or sign up")) {
                return AutomationFlowState.META_LOGIN_OR_SIGNUP
            }
            return AutomationFlowState.UNKNOWN
        }
    }
}
