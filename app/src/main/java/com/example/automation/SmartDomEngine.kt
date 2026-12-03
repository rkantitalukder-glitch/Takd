package com.example.automation

import org.json.JSONArray
import org.json.JSONObject

/**
 * Multi-signal Smart DOM, Accessibility Tree, and Visual Geometry Detection & Precision Click Engine.
 * Combines:
 * 1. Deep DOM + Shadow DOM + Same-Origin Iframe traversal
 * 2. Accessibility Tree / ARIA name & role resolution
 * 3. Ancestor-clipped visual geometry + multi-point elementFromPoint occlusion verification
 */
object SmartDomEngine {

    /**
     * Installs or ensures `window.__AT_SMART__` in the current page context.
     * Safe and idempotent: returns immediately if already installed.
     */
    const val ENSURE_RUNTIME_JS: String = """
        (function() {
          if (window.__AT_SMART__ && window.__AT_SMART__.v === 2) return window.__AT_SMART__;
          var elemMap = typeof WeakMap !== 'undefined' ? new WeakMap() : null;
          var idToRef = Object.create(null);
          var seq = 1;

          var getRoots = function() {
            var roots = [document];
            var seen = typeof Set !== 'undefined' ? new Set([document]) : null;
            var queue = [document];
            var depth = 0;
            while (queue.length > 0 && depth < 3) {
              var next = [];
              for (var qi = 0; qi < queue.length; qi++) {
                var curRoot = queue[qi];
                try {
                  var all = curRoot.querySelectorAll('*');
                  var cap = Math.min(all.length, 320);
                  for (var i = 0; i < cap; i++) {
                    var el = all[i];
                    if (el.shadowRoot && (!seen || !seen.has(el.shadowRoot))) {
                      if (seen) seen.add(el.shadowRoot);
                      roots.push(el.shadowRoot);
                      next.push(el.shadowRoot);
                    }
                    if (el.tagName === 'IFRAME') {
                      try {
                        var idoc = el.contentDocument || (el.contentWindow && el.contentWindow.document);
                        if (idoc && (!seen || !seen.has(idoc))) {
                          if (seen) seen.add(idoc);
                          roots.push(idoc);
                          next.push(idoc);
                        }
                      } catch (e) {}
                    }
                  }
                } catch (e) {}
              }
              queue = next;
              depth++;
            }
            return roots;
          };

          var queryDeep = function(sel, cachedRoots) {
            var out = [];
            var seenNodes = typeof Set !== 'undefined' ? new Set() : null;
            var addAll = function(list) {
              for (var i = 0; i < list.length; i++) {
                var n = list[i];
                if (!seenNodes || !seenNodes.has(n)) {
                  if (seenNodes) seenNodes.add(n);
                  out.push(n);
                }
              }
            };
            try { addAll(document.querySelectorAll(sel)); } catch (e) {}
            var roots = cachedRoots || getRoots();
            for (var r = 1; r < roots.length; r++) {
              try { addAll(roots[r].querySelectorAll(sel)); } catch (e) {}
            }
            return out;
          };

          var normText = function(s) {
            return String(s || '').replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
          };

          var getAccessibleName = function(node) {
            if (!node) return '';
            var parts = [];
            try {
              var aria = node.getAttribute && node.getAttribute('aria-label');
              if (aria) parts.push(aria);
              var labelledBy = node.getAttribute && node.getAttribute('aria-labelledby');
              if (labelledBy) {
                var doc = node.ownerDocument || document;
                labelledBy.split(/\s+/).forEach(function(id) {
                  var ref = doc.getElementById(id);
                  if (ref) parts.push(ref.innerText || ref.textContent || '');
                });
              }
              var txt = node.innerText || node.textContent || '';
              if (txt) parts.push(txt);
              if (node.value && node.tagName !== 'OPTION') parts.push(node.value);
              var ph = node.getAttribute && node.getAttribute('placeholder');
              if (ph) parts.push(ph);
              var title = node.getAttribute && node.getAttribute('title');
              if (title) parts.push(title);
              var ariaDesc = node.getAttribute && node.getAttribute('aria-description');
              if (ariaDesc) parts.push(ariaDesc);
              if (!txt && !aria && node.querySelector) {
                var imgAlt = node.querySelector('img[alt], svg[aria-label], svg title');
                if (imgAlt) {
                  parts.push(imgAlt.getAttribute('alt') || imgAlt.getAttribute('aria-label') || imgAlt.textContent || '');
                }
              }
            } catch (e) {}
            for (var i = 0; i < parts.length; i++) {
              var n = normText(parts[i]);
              if (n) return n;
            }
            return '';
          };

          var getFrameViewportOffsets = function(doc) {
            var ox = 0, oy = 0;
            try {
              var curWin = doc.defaultView;
              while (curWin && curWin !== window && curWin.frameElement) {
                var fr = curWin.frameElement.getBoundingClientRect();
                ox += fr.left;
                oy += fr.top;
                curWin = curWin.parent;
              }
            } catch (e) {}
            return { x: ox, y: oy };
          };

          var getClippedRect = function(node) {
            if (!node || !node.isConnected) return null;
            var doc = node.ownerDocument || document;
            var win = doc.defaultView || window;
            if (node.getClientRects && node.getClientRects().length === 0) return null;
            var r = node.getBoundingClientRect();
            if (!r || r.width < 3 || r.height < 3) return null;
            if (node.closest && node.closest('[aria-hidden="true"], [inert]')) return null;

            var cur = node;
            var clipLeft = r.left;
            var clipTop = r.top;
            var clipRight = r.right;
            var clipBottom = r.bottom;
            for (var d = 0; d < 8 && cur && cur.nodeType === 1 && cur.tagName !== 'HTML'; d++) {
              try {
                var st = win.getComputedStyle(cur);
                if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || parseFloat(st.opacity || '1') <= 0.04) {
                  return null;
                }
                if (d > 0 && (st.overflow === 'hidden' || st.overflow === 'clip' || st.overflowX === 'hidden' || st.overflowY === 'hidden')) {
                  var cr = cur.getBoundingClientRect();
                  if (cr && cr.width > 0 && cr.height > 0) {
                    clipLeft = Math.max(clipLeft, cr.left);
                    clipTop = Math.max(clipTop, cr.top);
                    clipRight = Math.min(clipRight, cr.right);
                    clipBottom = Math.min(clipBottom, cr.bottom);
                  }
                }
              } catch (e) {}
              cur = cur.parentElement;
            }
            if (clipRight - clipLeft < 3 || clipBottom - clipTop < 3) return null;

            var frameOff = doc !== document ? getFrameViewportOffsets(doc) : { x: 0, y: 0 };
            return {
              left: clipLeft + frameOff.x,
              top: clipTop + frameOff.y,
              right: clipRight + frameOff.x,
              bottom: clipBottom + frameOff.y,
              width: clipRight - clipLeft,
              height: clipBottom - clipTop,
              localLeft: clipLeft,
              localTop: clipTop,
              localRight: clipRight,
              localBottom: clipBottom,
              frameOffX: frameOff.x,
              frameOffY: frameOff.y
            };
          };

          var isVisible = function(node) {
            var rect = getClippedRect(node);
            if (!rect) return false;
            var vv = window.visualViewport;
            var vw = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 1080);
            if (rect.right <= 1 || rect.left >= vw - 1) return false;
            return true;
          };

          var isEnabled = function(node) {
            return !node.disabled &&
              node.getAttribute('aria-disabled') !== 'true' &&
              !(node.closest && node.closest('[aria-disabled="true"]'));
          };

          var findBestHitPoint = function(node) {
            var rect = getClippedRect(node);
            if (!rect) return null;
            var doc = node.ownerDocument || document;
            var vv = window.visualViewport;
            var ox = vv ? (vv.offsetLeft || 0) : 0;
            var oy = vv ? (vv.offsetTop || 0) : 0;
            var iw = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 1080);
            var ih = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);

            var visL = Math.max(rect.localLeft, 1 - rect.frameOffX);
            var visT = Math.max(rect.localTop, 1 - rect.frameOffY);
            var visR = Math.min(rect.localRight, iw - 1 - rect.frameOffX);
            var visB = Math.min(rect.localBottom, ih - 1 - rect.frameOffY);
            if (visR <= visL || visB <= visT) {
              return {
                onTop: false,
                tapX: rect.left + rect.width / 2 - ox,
                tapY: rect.top + rect.height / 2 - oy,
                left: rect.left - ox,
                top: rect.top - oy,
                right: rect.right - ox,
                bottom: rect.bottom - oy,
                iw: iw,
                ih: ih,
                occludedBy: 'offscreen'
              };
            }

            var w = visR - visL;
            var h = visB - visT;
            var probes = [
              [visL + w * 0.5, visT + h * 0.5],
              [visL + w * 0.25, visT + h * 0.5],
              [visL + w * 0.75, visT + h * 0.5],
              [visL + w * 0.5, visT + h * 0.25],
              [visL + w * 0.5, visT + h * 0.75]
            ];
            var belongs = function(topEl) {
              if (!topEl) return true;
              if (node === topEl || (node.contains && node.contains(topEl)) || (topEl.contains && topEl.contains(node))) return true;
              if (node.tagName === 'INPUT' && node.id && topEl.tagName === 'LABEL' && topEl.getAttribute('for') === node.id) return true;
              return false;
            };
            var chosen = null;
            var firstOccludedTag = '';
            for (var pi = 0; pi < probes.length; pi++) {
              var px = probes[pi][0];
              var py = probes[pi][1];
              var topEl = null;
              try { topEl = doc.elementFromPoint(px, py); } catch (e) {}
              if (belongs(topEl)) {
                var parentOk = true;
                if (doc !== document && doc.defaultView && doc.defaultView.frameElement) {
                  try {
                    var outerTop = document.elementFromPoint(px + rect.frameOffX, py + rect.frameOffY);
                    var frEl = doc.defaultView.frameElement;
                    if (outerTop && outerTop !== frEl && !frEl.contains(outerTop)) parentOk = false;
                  } catch (e) {}
                }
                if (parentOk) {
                  chosen = [px, py];
                  break;
                }
              } else if (!firstOccludedTag && topEl) {
                firstOccludedTag = String(topEl.tagName || '') + (topEl.id ? ('#' + topEl.id) : '');
              }
            }
            var finalLocalX = chosen ? chosen[0] : (visL + w * 0.5);
            var finalLocalY = chosen ? chosen[1] : (visT + h * 0.5);
            return {
              onTop: !!chosen,
              localTapX: finalLocalX,
              localTapY: finalLocalY,
              tapX: finalLocalX + rect.frameOffX - ox,
              tapY: finalLocalY + rect.frameOffY - oy,
              left: rect.left - ox,
              top: rect.top - oy,
              right: rect.right - ox,
              bottom: rect.bottom - oy,
              iw: iw,
              ih: ih,
              occludedBy: chosen ? '' : firstOccludedTag
            };
          };

          var resetHorizontalDrift = function(node) {
            try {
              if (window.scrollX && window.scrollX !== 0) {
                window.scrollTo(0, window.scrollY || window.pageYOffset || 0);
              }
              if (document.documentElement && document.documentElement.scrollLeft) document.documentElement.scrollLeft = 0;
              if (document.body && document.body.scrollLeft) document.body.scrollLeft = 0;
              var cur = node ? node.parentElement : null;
              while (cur && cur.nodeType === 1) {
                if (cur.scrollLeft && cur.scrollLeft !== 0) {
                  var cs = window.getComputedStyle(cur);
                  if (cs && cs.overflowX !== 'auto' && cs.overflowX !== 'scroll') cur.scrollLeft = 0;
                }
                cur = cur.parentElement;
              }
            } catch (e) {}
          };

          var scrollIntoSafeZone = function(node) {
            var rect = getClippedRect(node);
            if (!rect) return false;
            var vv = window.visualViewport;
            var ih = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);
            var safeTop = ih * 0.16;
            var safeBottom = ih * 0.84;
            var cy = (rect.top + rect.bottom) * 0.5;
            if (rect.top >= 12 && rect.bottom <= ih - 12 && cy >= safeTop && cy <= safeBottom) {
              resetHorizontalDrift(node);
              return false;
            }
            var deltaY = cy - (ih * 0.45);
            var scrolledAnc = false;
            var doc = node.ownerDocument || document;
            var win = doc.defaultView || window;
            var cur = node.parentElement;
            while (cur && cur !== doc.body && cur !== doc.documentElement) {
              try {
                var st = win.getComputedStyle(cur);
                if (st && (st.overflowY === 'auto' || st.overflowY === 'scroll') && cur.scrollHeight > cur.clientHeight + 4) {
                  cur.scrollTop += deltaY;
                  scrolledAnc = true;
                  break;
                }
              } catch (e) {}
              cur = cur.parentElement;
            }
            if (!scrolledAnc) {
              try { win.scrollBy(0, deltaY); } catch (e) {}
            }
            resetHorizontalDrift(node);
            return true;
          };

          var interactiveQuery = 'a[href], button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="menuitemradio"], [role="menuitemcheckbox"], [role="tab"], [role="switch"], [role="checkbox"], [role="listitem"], [aria-haspopup], input[type="button"], input[type="submit"], input[type="radio"], input[type="checkbox"], [tabindex]:not([tabindex="-1"])';
          var clickableClosest = 'a[href], button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="menuitemradio"], [role="menuitemcheckbox"], [role="tab"], [role="switch"], [role="checkbox"], [role="listitem"], [tabindex]:not([tabindex="-1"]), input[type="button"], input[type="submit"], input[type="radio"], input[type="checkbox"]';

          var pickBest = function(candidates, targetNeedle) {
            if (!candidates || candidates.length === 0) return null;
            var scored = [];
            for (var i = 0; i < candidates.length; i++) {
              var n = candidates[i];
              var hit = findBestHitPoint(n);
              var r = n.getBoundingClientRect();
              var label = getAccessibleName(n);
              var score = 0;
              if (hit && hit.onTop) score += 40;
              if (targetNeedle && label === targetNeedle) score += 30;
              else if (targetNeedle && label.indexOf(targetNeedle) >= 0) score += 12;
              if (n.matches && n.matches(interactiveQuery)) score += 20;
              var area = Math.max(1, (r.width || 1) * (r.height || 1));
              scored.push({ node: n, score: score, labelLen: label.length, area: area });
            }
            scored.sort(function(a, b) {
              if (b.score !== a.score) return b.score - a.score;
              if (a.labelLen !== b.labelLen) return a.labelLen - b.labelLen;
              return a.area - b.area;
            });
            return scored[0];
          };

          var findCandidate = function(targetList, requireEnabled) {
            var roots = getRoots();
            var interactive = queryDeep(interactiveQuery, roots).filter(function(n) {
              return isVisible(n) && (!requireEnabled || isEnabled(n));
            });

            for (var i = 0; i < targetList.length; i++) {
              var target = targetList[i];
              if (!target) continue;
              var looksLikeCss = target.indexOf('[') >= 0 || target.indexOf('.') >= 0 || target.indexOf('#') >= 0 || target.indexOf('>') >= 0 || target.startsWith('input') || target.startsWith('button') || target.startsWith('select') || target.startsWith('a[');
              if (looksLikeCss) {
                try {
                  var bySel = queryDeep(target, roots).filter(function(n) {
                    return isVisible(n) && (!requireEnabled || isEnabled(n));
                  });
                  if (bySel.length > 0) {
                    var bestSel = pickBest(bySel, '');
                    return { node: bestSel.node, matchedTarget: target, confidence: bestSel.score + 20 };
                  }
                } catch (e) {}
              }
              var needle = normText(target);
              if (!needle) continue;
              var exactHits = interactive.filter(function(n) { return getAccessibleName(n) === needle; });
              if (exactHits.length > 0) {
                var bestExact = pickBest(exactHits, needle);
                return { node: bestExact.node, matchedTarget: target, confidence: bestExact.score + 15 };
              }
            }

            for (var j = 0; j < targetList.length; j++) {
              var t2 = targetList[j];
              if (!t2) continue;
              var n2 = normText(t2);
              if (!n2) continue;
              var incHits = interactive.filter(function(n) { return getAccessibleName(n).indexOf(n2) >= 0; });
              if (incHits.length > 0) {
                var bestInc = pickBest(incHits, n2);
                return { node: bestInc.node, matchedTarget: t2, confidence: bestInc.score + 5 };
              }
            }

            var fbNodes = null;
            for (var k = 0; k < targetList.length; k++) {
              var t3 = targetList[k];
              if (!t3) continue;
              var n3 = normText(t3);
              if (!n3) continue;
              if (!fbNodes) fbNodes = queryDeep('span, div, label, p, strong, b, small, svg, img', roots);
              var fbExact = [];
              var fbInc = [];
              for (var fi = 0; fi < fbNodes.length; fi++) {
                var fn = fbNodes[fi];
                var fl = getAccessibleName(fn);
                if (!fl) continue;
                if (fl === n3) { if (isVisible(fn)) fbExact.push(fn); }
                else if (fl.indexOf(n3) >= 0) { if (isVisible(fn)) fbInc.push(fn); }
              }
              var hitEntry = pickBest(fbExact, n3) || pickBest(fbInc, n3);
              if (hitEntry && hitEntry.node) {
                var hit = hitEntry.node;
                var anc = hit.closest && hit.closest(clickableClosest);
                if (anc && isVisible(anc) && (!requireEnabled || isEnabled(anc))) {
                  return { node: anc, matchedTarget: t3, confidence: hitEntry.score };
                }
                var p = hit;
                var vwLimit = (window.innerWidth || 1080) * 0.99;
                var vhLimit = Math.max((window.innerHeight || 800) * 0.58, 160);
                for (var d = 0; d < 4 && p && p !== document.body; d++) {
                  try {
                    var doc = p.ownerDocument || document;
                    var win = doc.defaultView || window;
                    var pst = win.getComputedStyle(p);
                    var pr = p.getBoundingClientRect();
                    if ((pst.cursor === 'pointer' || d === 0) && isVisible(p) && (!requireEnabled || isEnabled(p)) && pr.width >= 8 && pr.height >= 8 && pr.width <= vwLimit && pr.height <= vhLimit) {
                      return { node: p, matchedTarget: t3, confidence: hitEntry.score };
                    }
                  } catch (e) {}
                  p = p.parentElement;
                }
              }
            }
            return null;
          };

          var captureState = function(node) {
            var txt = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim();
            return {
              url: String(window.location.href || ''),
              textLen: txt.length,
              textHead: txt.slice(0, 100),
              checked: !!(node && (node.checked || node.getAttribute('aria-checked') === 'true')),
              expanded: node ? String(node.getAttribute('aria-expanded') || '') : '',
              disabled: node ? !!node.disabled : false
            };
          };

          var assignId = function(node) {
            if (elemMap && elemMap.has(node)) return elemMap.get(node);
            var id = seq++;
            if (seq > 10000) {
              idToRef = Object.create(null);
              seq = 1;
              id = 1;
            }
            if (elemMap) elemMap.set(node, id);
            idToRef[id] = node;
            return id;
          };

          window.__AT_SMART__ = {
            v: 2,
            getRoots: getRoots,
            queryDeep: queryDeep,
            getAccessibleName: getAccessibleName,
            isVisible: isVisible,
            isEnabled: isEnabled,
            findBestHitPoint: findBestHitPoint,
            scrollIntoSafeZone: scrollIntoSafeZone,
            findCandidate: findCandidate,
            captureState: captureState,
            assignId: assignId,
            getById: function(id) { return idToRef[id] || null; }
          };
          return window.__AT_SMART__;
        })();
    """

    fun buildWaitForElementJs(targets: List<String>): String {
        val targetsJson = JSONArray(targets).toString()
        return """
            (function() {
              $ENSURE_RUNTIME_JS
              var smart = window.__AT_SMART__;
              var bodyLower = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              if (bodyLower.includes('you are not allowed to access this page at this time') ||
                  bodyLower.includes('not allowed to access this page') ||
                  (bodyLower.includes('access denied') && bodyLower.length < 320)) {
                return '__META_ACCESS_DENIED__';
              }
              var targetList = $targetsJson;
              var found = smart.findCandidate(targetList, false);
              if (found && found.matchedTarget) return found.matchedTarget;
              for (var i = 0; i < targetList.length; i++) {
                var t = String(targetList[i] || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (!t || t.indexOf('[') >= 0 || t.indexOf('#') >= 0 || t.indexOf('>') >= 0) continue;
                if (bodyLower.includes(t)) {
                  var tc = smart.queryDeep('h1, h2, h3, h4, p, span, label, div, strong, small');
                  for (var ti = 0; ti < tc.length; ti++) {
                    var lbl = smart.getAccessibleName(tc[ti]);
                    if ((lbl === t || lbl.indexOf(t) >= 0) && smart.isVisible(tc[ti])) return targetList[i];
                  }
                }
              }
              return null;
            })();
        """.trimIndent()
    }

    fun buildClickElementJs(targets: List<String>): String {
        val targetsJson = JSONArray(targets).toString()
        return """
            (function() {
              $ENSURE_RUNTIME_JS
              var smart = window.__AT_SMART__;
              var targetList = $targetsJson;
              var found = smart.findCandidate(targetList, true);
              if (!found || !found.node) {
                return JSON.stringify({ ok: false, error: 'Element not found: ' + targetList.join(' | ') });
              }
              var clickable = found.node;
              if (clickable.tagName === 'A' && clickable.getAttribute('target') === '_blank') {
                clickable.setAttribute('target', '_self');
              }
              var scrolled = smart.scrollIntoSafeZone(clickable);
              try { clickable.focus({ preventScroll: true }); } catch (e) { try { clickable.focus(); } catch (e2) {} }
              var hit = smart.findBestHitPoint(clickable);
              if (!hit) {
                return JSON.stringify({ ok: false, error: 'Element clipped/hidden after scroll: ' + targetList.join(' | ') });
              }
              var preState = smart.captureState(clickable);
              var targetId = smart.assignId(clickable);
              var doc = clickable.ownerDocument || document;
              var win = doc.defaultView || window;
              var r = clickable.getBoundingClientRect();
              var rawClientX = (typeof hit.localTapX === 'number') ? hit.localTapX : (r.left + r.width / 2);
              var rawClientY = (typeof hit.localTapY === 'number') ? hit.localTapY : (r.top + r.height / 2);
              var safeClientX = Math.max(r.left + 1, Math.min(r.right - 1, rawClientX));
              var safeClientY = Math.max(r.top + 1, Math.min(r.bottom - 1, rawClientY));
              var opts = { bubbles: true, cancelable: true, composed: true, view: win, clientX: safeClientX, clientY: safeClientY, button: 0 };
              try {
                if (typeof win.Touch !== 'undefined' && typeof win.TouchEvent !== 'undefined') {
                  var tObj = new win.Touch({ identifier: 1, target: clickable, clientX: safeClientX, clientY: safeClientY, pageX: safeClientX + win.scrollX, pageY: safeClientY + win.scrollY });
                  clickable.dispatchEvent(new win.TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
                  clickable.dispatchEvent(new win.TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
                }
              } catch (e) {}
              try { clickable.dispatchEvent(new win.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch (e) {}
              try { clickable.dispatchEvent(new win.MouseEvent('mousedown', opts)); } catch (e) {}
              try { clickable.dispatchEvent(new win.PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch (e) {}
              try { clickable.dispatchEvent(new win.MouseEvent('mouseup', opts)); } catch (e) {}
              try { clickable.click(); } catch (e) {}
              var linkEl = clickable.tagName === 'A' ? clickable : (clickable.querySelector && clickable.querySelector('a[href]')) || (clickable.closest && clickable.closest('a[href]'));
              var resolvedHref = (linkEl && (linkEl.href || linkEl.getAttribute('href'))) || clickable.href || (clickable.getAttribute && clickable.getAttribute('href')) || '';
              return JSON.stringify({
                ok: true,
                targetId: targetId,
                scrolled: scrolled,
                onTop: hit.onTop,
                occludedBy: hit.occludedBy || '',
                confidence: found.confidence,
                matchedTarget: found.matchedTarget,
                tag: clickable.tagName || '',
                text: (clickable.innerText || clickable.textContent || '').trim().slice(0, 60),
                href: resolvedHref,
                cx: hit.tapX,
                cy: hit.tapY,
                left: hit.left,
                top: hit.top,
                right: hit.right,
                bottom: hit.bottom,
                iw: hit.iw,
                ih: hit.ih,
                preUrl: preState.url,
                preTextLen: preState.textLen,
                preTextHead: preState.textHead,
                preChecked: preState.checked,
                preExpanded: preState.expanded
              });
            })();
        """.trimIndent()
    }

    fun buildMeasureElementJs(targets: List<String>, allowScroll: Boolean): String {
        val targetsJson = JSONArray(targets).toString()
        return """
            (function() {
              $ENSURE_RUNTIME_JS
              var smart = window.__AT_SMART__;
              var targetList = $targetsJson;
              var found = smart.findCandidate(targetList, true) || smart.findCandidate(targetList, false);
              if (!found || !found.node) return JSON.stringify({ ok: false });
              var clickable = found.node;
              var scrolled = ${if (allowScroll) "smart.scrollIntoSafeZone(clickable)" else "false"};
              var hit = smart.findBestHitPoint(clickable);
              if (!hit) return JSON.stringify({ ok: false });
              var linkEl = clickable.tagName === 'A' ? clickable : (clickable.querySelector && clickable.querySelector('a[href]')) || (clickable.closest && clickable.closest('a[href]'));
              var resolvedHref = (linkEl && (linkEl.href || linkEl.getAttribute('href'))) || clickable.href || (clickable.getAttribute && clickable.getAttribute('href')) || '';
              return JSON.stringify({
                ok: true,
                targetId: smart.assignId(clickable),
                scrolled: scrolled,
                onTop: hit.onTop,
                occludedBy: hit.occludedBy || '',
                confidence: found.confidence,
                text: (clickable.innerText || clickable.textContent || '').trim().slice(0, 60),
                href: resolvedHref,
                cx: hit.tapX,
                cy: hit.tapY,
                left: hit.left,
                top: hit.top,
                right: hit.right,
                bottom: hit.bottom,
                iw: hit.iw,
                ih: hit.ih
              });
            })();
        """.trimIndent()
    }

    /**
     * Checks whether a previously clicked target caused a DOM/URL/state transition,
     * and if not, reports fresh coordinates for safe retry.
     */
    fun buildPostClickVerifyJs(clickResult: JSONObject, nextTargets: List<String>): String {
        val targetId = clickResult.optInt("targetId", -1)
        val preUrl = JSONObject.quote(clickResult.optString("preUrl", ""))
        val preTextLen = clickResult.optInt("preTextLen", -1)
        val preTextHead = JSONObject.quote(clickResult.optString("preTextHead", ""))
        val preChecked = clickResult.optBoolean("preChecked", false)
        val preExpanded = JSONObject.quote(clickResult.optString("preExpanded", ""))
        val nextJson = JSONArray(nextTargets).toString()

        return """
            (function() {
              $ENSURE_RUNTIME_JS
              var smart = window.__AT_SMART__;
              var curUrl = String(window.location.href || '');
              var txt = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim();
              var nextArr = $nextJson;
              var nextHit = nextArr.length > 0 ? smart.findCandidate(nextArr, false) : null;
              var target = smart.getById($targetId);
              var targetChanged = false;
              var targetStillPresent = !!(target && target.isConnected && smart.isVisible(target));
              if (!targetStillPresent && $targetId > 0) {
                targetChanged = true;
              } else if (target) {
                var nowChecked = !!(target.checked || target.getAttribute('aria-checked') === 'true');
                var nowExpanded = String(target.getAttribute('aria-expanded') || '');
                if (nowChecked !== $preChecked || nowExpanded !== $preExpanded || target.disabled) {
                  targetChanged = true;
                }
              }
              var domChanged = curUrl !== $preUrl ||
                Math.abs(txt.length - $preTextLen) > 4 ||
                txt.slice(0, 100) !== $preTextHead;
              return JSON.stringify({
                effectDetected: !!(nextHit || domChanged || targetChanged),
                nextFound: !!(nextHit && nextHit.matchedTarget),
                nextTarget: (nextHit && nextHit.matchedTarget) || '',
                domChanged: domChanged,
                targetChanged: targetChanged,
                targetStillPresent: targetStillPresent
              });
            })();
        """.trimIndent()
    }
}
