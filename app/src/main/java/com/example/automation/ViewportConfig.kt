package com.example.automation

import kotlin.math.roundToInt

data class PaneViewportMetrics(
    val targetWidthPx: Int,
    val targetHeightPx: Int,
    val scale: Float,
    val logicalWidthDp: Float
)

data class SafeTapPixelPoint(
    val x: Float,
    val y: Float,
    val clampedToElementBounds: Boolean
)

/**
 * Maintains stable, crop-free, zoom-locked WebView viewports across 1-tab Focus Mode,
 * 4-tab 2x2 Grid Mode, and all Android screen sizes (320dp budget phones to tablets).
 */
object ViewportConfig {

    const val MIN_LOGICAL_WIDTH_DP = 360f
    const val MAX_GRID_LOGICAL_WIDTH_DP = 420f
    const val MIN_PANE_SCALE = 0.32f

    /**
     * Computes exact WebView layout dimensions and uniform scale so that:
     * 1. In 4x Grid mode, each WebView renders at the phone's normal logical CSS width (>= 360dp)
     *    and scales down cleanly to fill 100% of its grid slot with zero horizontal cropping.
     * 2. Switching between 4x Grid and Focus mode preserves virtually identical CSS viewport width,
     *    preventing mid-task layout reflows or sudden zoom shifts.
     * 3. Even on narrow (< 360dp) phones in Focus mode, content scales proportionally so nothing is clipped.
     */
    fun computePaneViewportMetrics(
        slotWidthPx: Int,
        slotHeightPx: Int,
        density: Float,
        hostWidthPx: Int = 0,
        isSplitView: Boolean = true
    ): PaneViewportMetrics {
        val safeW = slotWidthPx.coerceAtLeast(1)
        val safeH = slotHeightPx.coerceAtLeast(1)
        val safeDensity = density.coerceAtLeast(1f)
        val slotWidthDp = safeW / safeDensity

        val hostWidthDp = if (hostWidthPx > 0) hostWidthPx / safeDensity else 0f
        val targetLogicalWidthDp = if (isSplitView) {
            val referenceDp = if (hostWidthDp >= MIN_LOGICAL_WIDTH_DP) {
                hostWidthDp.coerceAtMost(MAX_GRID_LOGICAL_WIDTH_DP)
            } else {
                375f
            }
            maxOf(referenceDp, slotWidthDp)
        } else {
            maxOf(MIN_LOGICAL_WIDTH_DP, slotWidthDp)
        }

        val desiredPixelW = (targetLogicalWidthDp * safeDensity).roundToInt().coerceAtLeast(safeW)
        val scale = if (desiredPixelW > safeW) {
            (safeW.toFloat() / desiredPixelW.toFloat()).coerceIn(MIN_PANE_SCALE, 1.0f)
        } else {
            1.0f
        }

        val targetW = if (scale < 0.999f) {
            (safeW / scale).roundToInt().coerceAtLeast(safeW)
        } else {
            safeW
        }
        val targetH = if (scale < 0.999f) {
            (safeH / scale).roundToInt().coerceAtLeast(safeH)
        } else {
            safeH
        }

        return PaneViewportMetrics(
            targetWidthPx = targetW,
            targetHeightPx = targetH,
            scale = scale,
            logicalWidthDp = targetW / safeDensity
        )
    }

    /**
     * Maps a detected CSS point + bounding box strictly inside the WebView's local pixel coordinates,
     * guaranteeing that any micro-jitter never lands outside the target element's verified rectangle.
     */
    fun computeSafeTapPoint(
        cxCss: Double,
        cyCss: Double,
        leftCss: Double,
        topCss: Double,
        rightCss: Double,
        bottomCss: Double,
        innerW: Double,
        innerH: Double,
        viewWidthPx: Int,
        viewHeightPx: Int,
        jitterX: Float = 0f,
        jitterY: Float = 0f
    ): SafeTapPixelPoint? {
        if (innerW <= 0.0 || innerH <= 0.0 || viewWidthPx < 4 || viewHeightPx < 4) return null

        val scaleX = viewWidthPx.toDouble() / innerW
        val scaleY = viewHeightPx.toDouble() / innerH

        val rawCenterX = (cxCss * scaleX).toFloat()
        val rawCenterY = (cyCss * scaleY).toFloat()

        val hasValidBounds = rightCss > leftCss && bottomCss > topCss
        if (!hasValidBounds) {
            val clampedX = (rawCenterX + jitterX).coerceIn(2f, (viewWidthPx - 2).toFloat())
            val clampedY = (rawCenterY + jitterY).coerceIn(2f, (viewHeightPx - 2).toFloat())
            return SafeTapPixelPoint(clampedX, clampedY, clampedToElementBounds = false)
        }

        val boxLeftPx = (leftCss * scaleX).toFloat().coerceIn(1f, (viewWidthPx - 2).toFloat())
        val boxRightPx = (rightCss * scaleX).toFloat().coerceIn(boxLeftPx + 1f, (viewWidthPx - 1).toFloat())
        val boxTopPx = (topCss * scaleY).toFloat().coerceIn(1f, (viewHeightPx - 2).toFloat())
        val boxBottomPx = (bottomCss * scaleY).toFloat().coerceIn(boxTopPx + 1f, (viewHeightPx - 1).toFloat())

        val boxW = (boxRightPx - boxLeftPx).coerceAtLeast(1f)
        val boxH = (boxBottomPx - boxTopPx).coerceAtLeast(1f)
        val insetX = (boxW * 0.12f).coerceAtMost(3f)
        val insetY = (boxH * 0.12f).coerceAtMost(3f)

        val minX = (boxLeftPx + insetX).coerceAtMost((boxLeftPx + boxRightPx) * 0.5f)
        val maxX = (boxRightPx - insetX).coerceAtLeast((boxLeftPx + boxRightPx) * 0.5f)
        val minY = (boxTopPx + insetY).coerceAtMost((boxTopPx + boxBottomPx) * 0.5f)
        val maxY = (boxBottomPx - insetY).coerceAtLeast((boxTopPx + boxBottomPx) * 0.5f)

        val safeJitterX = jitterX.coerceIn(-(boxW * 0.2f), boxW * 0.2f)
        val safeJitterY = jitterY.coerceIn(-(boxH * 0.2f), boxH * 0.2f)

        val finalX = (rawCenterX + safeJitterX).coerceIn(minX, maxX)
        val finalY = (rawCenterY + safeJitterY).coerceIn(minY, maxY)

        return SafeTapPixelPoint(finalX, finalY, clampedToElementBounds = true)
    }

    /**
     * Injected at document_start to permanently lock viewport zoom, prevent input-focus auto-zoom,
     * disable text-inflation glitches, and keep horizontal scroll aligned.
     */
    const val VIEWPORT_LOCK_DOCUMENT_START_JS: String = """
        (function() {
          var LOCK_CONTENT = 'width=device-width, initial-scale=1.0, maximum-scale=1.0, minimum-scale=1.0, user-scalable=no, viewport-fit=cover';
          var enforcing = false;
          var ensureViewportMeta = function() {
            if (enforcing) return;
            enforcing = true;
            try {
              var head = document.head || document.getElementsByTagName('head')[0] || document.documentElement;
              if (!head) return;
              var meta = document.querySelector('meta[name="viewport"]');
              if (!meta) {
                meta = document.createElement('meta');
                meta.setAttribute('name', 'viewport');
                meta.setAttribute('content', LOCK_CONTENT);
                head.appendChild(meta);
              } else if (meta.getAttribute('content') !== LOCK_CONTENT) {
                meta.setAttribute('content', LOCK_CONTENT);
              }
              if (!document.getElementById('__at_vp_style__')) {
                var st = document.createElement('style');
                st.id = '__at_vp_style__';
                st.textContent = 'html, body { max-width: 100vw !important; overflow-x: clip !important; -webkit-text-size-adjust: 100% !important; text-size-adjust: 100% !important; touch-action: manipulation; overscroll-behavior-x: none; }';
                head.appendChild(st);
              }
            } catch (e) {
            } finally {
              enforcing = false;
            }
          };

          window.__atEnsureViewport = ensureViewportMeta;
          ensureViewportMeta();
          if (window.__atViewportLocked) return;
          window.__atViewportLocked = true;

          var attachObs = function() {
            if (window.__atVpObsAttached) return;
            var obsTarget = document.head || document.documentElement;
            if (!obsTarget || typeof MutationObserver === 'undefined') return;
            window.__atVpObsAttached = true;
            try {
              var vpObs = new MutationObserver(function(mutations) {
                for (var i = 0; i < mutations.length; i++) {
                  var m = mutations[i];
                  if (m.type === 'attributes' && m.target && m.target.tagName === 'META') {
                    ensureViewportMeta();
                    break;
                  }
                  if (m.type === 'childList') {
                    var meta = document.querySelector('meta[name="viewport"]');
                    if (!meta || meta.getAttribute('content') !== LOCK_CONTENT || !document.getElementById('__at_vp_style__')) {
                      ensureViewportMeta();
                      break;
                    }
                  }
                }
              });
              vpObs.observe(obsTarget, { childList: true, subtree: true, attributes: true, attributeFilter: ['content'] });
            } catch (e) {}
          };

          if (typeof document !== 'undefined') {
            if (document.readyState === 'loading') {
              document.addEventListener('DOMContentLoaded', function() {
                ensureViewportMeta();
                attachObs();
              }, { once: true });
            }
            attachObs();
            if (!window.__atVpObsAttached && typeof setTimeout === 'function') {
              setTimeout(function() {
                ensureViewportMeta();
                attachObs();
              }, 50);
            }
          }
        })();
    """

    /**
     * Lightweight re-assertion script run after page finishes loading or container mode changes.
     */
    const val VIEWPORT_REASSERT_JS: String = """
        (function() {
          try {
            var LOCK_CONTENT = 'width=device-width, initial-scale=1.0, maximum-scale=1.0, minimum-scale=1.0, user-scalable=no, viewport-fit=cover';
            if (typeof window.__atEnsureViewport === 'function') {
              window.__atEnsureViewport();
            } else {
              var meta = document.querySelector('meta[name="viewport"]');
              if (meta && meta.getAttribute('content') !== LOCK_CONTENT) {
                meta.setAttribute('content', LOCK_CONTENT);
              }
            }
            if (window.scrollX && window.scrollX !== 0) {
              window.scrollTo(0, window.scrollY || window.pageYOffset || 0);
            }
            if (document.documentElement && document.documentElement.scrollLeft) {
              document.documentElement.scrollLeft = 0;
            }
            if (document.body && document.body.scrollLeft) {
              document.body.scrollLeft = 0;
            }
          } catch (e) {}
          return 'ok';
        })();
    """
}
