function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function isRunAborted() {
  return (
    typeof globalThis.__isAutomationAborted === "function" &&
    Boolean(globalThis.__isAutomationAborted())
  );
}

async function interruptibleDelay(ms) {
  const end = Date.now() + Math.max(0, Number(ms) || 0);
  while (Date.now() < end) {
    if (isRunAborted()) return false;
    await delay(Math.min(200, end - Date.now()));
  }
  return !isRunAborted();
}

function findByText(root, tag, text) {
  return [...root.querySelectorAll(tag)].find((el) =>
    el.textContent.trim().includes(text)
  );
}

function sendLog(message) {
  if (typeof globalThis.__recordAndSendLog === "function") {
    globalThis.__recordAndSendLog(message);
    return;
  }

  const timestamp = new Date().toLocaleTimeString([], {
    hour12: false,
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });

  if (typeof chrome !== "undefined" && chrome.runtime && chrome.runtime.sendMessage) {
    chrome.runtime
      .sendMessage({
        type: "log",
        timestamp,
        msg: String(message),
        message: String(message),
      })
      .catch(() => {});
  }
}

function buildFrameTarget(tabId, frameId) {
  if (typeof frameId === "number" && frameId !== 0) {
    return { tabId, frameIds: [frameId] };
  }
  return { tabId };
}

function withTimeout(promise, timeoutMs = 8000, fallbackValue = null) {
  let timerId = null;
  return Promise.race([
    Promise.resolve(promise),
    new Promise((resolve) => {
      timerId = setTimeout(() => resolve(fallbackValue), timeoutMs);
    }),
  ]).finally(() => {
    if (timerId !== null) {
      clearTimeout(timerId);
    }
  });
}

/**
 * Executes a script using a fast top-frame-first path (~15ms) so hung ads/auth
 * subframes never delay every poll by 2.5s; only queries `allFrames: true`
 * (with a tight 900ms timeout) if top frame did not satisfy `options.acceptResult`.
 */
async function executeInAllFrames(tabId, func, args = [], options = {}) {
  const acceptResult =
    typeof options.acceptResult === "function"
      ? options.acceptResult
      : (val) => val !== null && val !== undefined && val !== false && val !== -1;

  const topFrameExec = async () => {
    try {
      const res = await withTimeout(
        chrome.scripting.executeScript({
          target: { tabId },
          func,
          args,
        }),
        2500,
        []
      );
      return Array.isArray(res) ? res : [];
    } catch {
      return [];
    }
  };

  if (options.forceAllFrames !== true) {
    const topRes = await topFrameExec();
    if (topRes.some((entry) => entry && acceptResult(entry.result))) {
      return topRes;
    }

    try {
      const allRes = await withTimeout(
        chrome.scripting.executeScript({
          target: { tabId, allFrames: true },
          func,
          args,
        }),
        900,
        null
      );
      if (Array.isArray(allRes) && allRes.length > 0) {
        return allRes;
      }
    } catch {}

    return topRes;
  }

  try {
    const allRes = await withTimeout(
      chrome.scripting.executeScript({
        target: { tabId, allFrames: true },
        func,
        args,
      }),
      1200,
      null
    );
    if (Array.isArray(allRes) && allRes.length > 0) {
      return allRes;
    }
  } catch {}

  return await topFrameExec();
}

async function waitForTabComplete(tabId, timeoutMs = 12000) {
  const deadline = Date.now() + timeoutMs;

  while (Date.now() < deadline) {
    if (isRunAborted()) {
      return null;
    }
    try {
      const tab = await withTimeout(chrome.tabs.get(tabId), 3000, null);
      const tabUrl = (tab && tab.url) || "";
      const isHttp = tabUrl.startsWith("http://") || tabUrl.startsWith("https://");

      if (isHttp) {
        try {
          const check = await withTimeout(
            chrome.scripting.executeScript({
              target: { tabId },
              func: () => {
                const ready = document.readyState === "complete";
                const interactive = document.readyState === "interactive";
                const bodyText = (document.body && document.body.innerText) || "";
                const scripts = Array.from(document.querySelectorAll("script"))
                  .map((s) => s.textContent || "")
                  .join(" ");
                const isChallengeStub =
                  scripts.includes("__rd_verify") && bodyText.trim().length < 20;
                return {
                  ready,
                  interactive,
                  isChallengeStub,
                  hasContent: bodyText.trim().length > 20,
                };
              },
            }),
            2000,
            null
          );
          const info = check && check[0] && check[0].result;
          if (
            info &&
            !info.isChallengeStub &&
            (info.ready ||
              (tab && tab.status === "complete") ||
              (info.interactive && info.hasContent))
          ) {
            return tab;
          }
        } catch {
          if (tab && tab.status === "complete") {
            return tab;
          }
        }
      } else if (tab && tab.status === "complete") {
        return tab;
      }
    } catch {
      // Tab may be mid-navigation
    }
    if (!(await interruptibleDelay(100))) {
      return null;
    }
  }

  try {
    return await withTimeout(chrome.tabs.get(tabId), 2500, null);
  } catch {
    return null;
  }
}

function isExtensionPopupUrl(url) {
  if (!url) return false;
  return (
    url.startsWith("chrome-extension://") ||
    url.startsWith("moz-extension://") ||
    url.startsWith("devtools://") ||
    url.startsWith("extension://")
  );
}

function isWebTabUrl(url) {
  return !isExtensionPopupUrl(url);
}

function isProtectedNewTabUrl(url) {
  if (!url) return false;
  return (
    url.startsWith("chrome://") ||
    url.startsWith("chrome-native://") ||
    url.startsWith("chrome-search://") ||
    url.startsWith("edge://") ||
    url.startsWith("edge-native://") ||
    url.startsWith("quetta://") ||
    url.startsWith("kiwi://") ||
    url.startsWith("mises://") ||
    url.startsWith("lemur://") ||
    url.startsWith("yandex://") ||
    url.startsWith("browser://") ||
    url.startsWith("vivaldi://") ||
    url.startsWith("opera://") ||
    url.startsWith("about:newtab") ||
    url.startsWith("about:home")
  );
}

function scoreWebTab(tab) {
  if (!tab || tab.id === undefined || isExtensionPopupUrl(tab.url)) return -1;
  const u = String(tab.url || "").toLowerCase();
  if (u.includes("auth.meta.com") || u.includes("accountscenter.meta.com")) {
    return tab.active ? 110 : 90;
  }
  if (u.includes("meta.ai") || u.includes("muse.ai") || u.includes("facebook.com")) {
    return tab.active ? 95 : 75;
  }
  if ((u.startsWith("http://") || u.startsWith("https://")) && !isProtectedNewTabUrl(u)) {
    return tab.active ? 60 : 40;
  }
  return tab.active ? 20 : 10;
}

function isAuthPriorityUrl(url) {
  const u = String(url || "").toLowerCase();
  return (
    u.includes("auth.meta.com") ||
    u.includes("accountscenter.meta.com") ||
    u.includes("facebook.com/login") ||
    u.includes("facebook.com/checkpoint")
  );
}

function isPlainMetaLanding(url) {
  if (!url) return false;
  try {
    const parsed = new URL(url);
    const host = parsed.hostname.toLowerCase();
    return (host === "meta.ai" || host === "www.meta.ai") && !parsed.pathname.includes("login");
  } catch {
    return /^https?:\/\/(www\.)?meta\.ai\/?(\?.*)?(#.*)?$/i.test(String(url));
  }
}

/**
 * Resolves the target web tab.
 * CRITICAL FIX: When `preferredTabId` is already a valid web tab, never hijack
 * it to an unrelated background tab (e.g. an old muse.ai tab) or another tab
 * when Android floating popups cause `preferredTab.active === false`.
 * Only switch if `stickToPreferred` is false AND a child tab (`openerTabId`)
 * or newly-opened active Meta auth tab was spawned from `preferredTab`.
 */
async function findTargetWebTab(preferredTabId = null, options = {}) {
  const stickToPreferred = Boolean(options && options.stickToPreferred);
  const allowChildAuthSwitch = Boolean(options && options.allowChildAuthSwitch);
  const knownTabIds = options && options.knownTabIds instanceof Set ? options.knownTabIds : null;
  let preferredTab = null;

  if (preferredTabId !== null && preferredTabId !== undefined) {
    try {
      const existing = await withTimeout(chrome.tabs.get(preferredTabId), 3000, null);
      if (existing && existing.id !== undefined && !isExtensionPopupUrl(existing.url)) {
        preferredTab = existing;
        if (stickToPreferred) {
          return preferredTab;
        }
      }
    } catch {
      // Tab may have been closed
    }
  }

  const queries = [
    { active: true, currentWindow: true },
    { active: true, lastFocusedWindow: true },
    { active: true },
  ];

  let activeWebTab = null;
  for (const q of queries) {
    try {
      const list = await withTimeout(chrome.tabs.query(q), 3000, []);
      if (Array.isArray(list) && list.length > 0) {
        const match = list.find((t) => t && t.id !== undefined && !isExtensionPopupUrl(t.url));
        if (match) {
          activeWebTab = match;
          break;
        }
      }
    } catch {}
  }

  if (preferredTab) {
    if (activeWebTab && activeWebTab.id !== preferredTab.id) {
      const spawnedFromPreferred = activeWebTab.openerTabId === preferredTab.id;
      const isNewAuthTab =
        allowChildAuthSwitch &&
        isAuthPriorityUrl(activeWebTab.url) &&
        (!knownTabIds || !knownTabIds.has(activeWebTab.id));
      if (spawnedFromPreferred || isNewAuthTab) {
        return activeWebTab;
      }
    }

    if (allowChildAuthSwitch && isPlainMetaLanding(preferredTab.url)) {
      try {
        const allTabs = await withTimeout(chrome.tabs.query({}), 2500, []);
        if (Array.isArray(allTabs)) {
          const childAuthTab = allTabs.find(
            (t) =>
              t &&
              t.id !== undefined &&
              t.id !== preferredTab.id &&
              !isExtensionPopupUrl(t.url) &&
              (t.openerTabId === preferredTab.id ||
                (knownTabIds && !knownTabIds.has(t.id) && isAuthPriorityUrl(t.url)))
          );
          if (childAuthTab) {
            return childAuthTab;
          }
        }
      } catch {}
    }

    return preferredTab;
  }

  if (activeWebTab) {
    return activeWebTab;
  }

  try {
    const allTabs = await withTimeout(chrome.tabs.query({}), 3000, []);
    if (Array.isArray(allTabs) && allTabs.length > 0) {
      const scored = allTabs
        .map((t) => ({ tab: t, score: scoreWebTab(t) }))
        .filter((item) => item.score >= 0)
        .sort((a, b) => b.score - a.score);
      if (scored.length > 0) {
        return scored[0].tab;
      }
    }
  } catch {}

  return null;
}

async function syncActiveTabId(fallbackTabId, options = {}) {
  const best = await findTargetWebTab(fallbackTabId, options);
  if (best && best.id !== undefined) {
    return best.id;
  }
  return fallbackTabId;
}

async function getTabUrl(tabId) {
  try {
    const tab = await withTimeout(chrome.tabs.get(tabId), 3000, null);
    return (tab && tab.url) || "";
  } catch {
    return "";
  }
}

async function navigateAndWait(url, waitMs = 3000, preferredTabId = null) {
  let activeTab = await findTargetWebTab(preferredTabId, {
    stickToPreferred: preferredTabId !== null && preferredTabId !== undefined,
  });
  let tabId;

  let sawLoading = false;
  let sawCompleteAfterLoading = false;
  let listener = null;

  if (
    typeof chrome !== "undefined" &&
    chrome.tabs &&
    chrome.tabs.onUpdated &&
    typeof chrome.tabs.onUpdated.addListener === "function"
  ) {
    listener = (updatedTabId, changeInfo) => {
      if (tabId !== undefined && updatedTabId !== tabId) return;
      if (changeInfo.status === "loading") {
        sawLoading = true;
      } else if (changeInfo.status === "complete" && sawLoading) {
        sawCompleteAfterLoading = true;
      }
    };
    chrome.tabs.onUpdated.addListener(listener);
  }

  try {
    if (!activeTab || activeTab.id === undefined) {
      activeTab = await withTimeout(chrome.tabs.create({ url, active: true }), 5000, null);
      if (!activeTab || activeTab.id === undefined) {
        throw new Error(`Failed to create tab for ${url}`);
      }
      tabId = activeTab.id;
    } else {
      const initialUrl = activeTab.url || "";
      tabId = activeTab.id;

      try {
        activeTab = await withTimeout(chrome.tabs.update(tabId, { url, active: true }), 5000, null);
        if (!activeTab) throw new Error("tabs.update timeout");
      } catch {
        try {
          activeTab = await withTimeout(chrome.tabs.update(tabId, { url }), 5000, null);
          if (!activeTab) throw new Error("tabs.update fallback timeout");
        } catch {
          activeTab = await withTimeout(chrome.tabs.create({ url, active: true }), 5000, null);
          if (!activeTab || activeTab.id === undefined) {
            throw new Error(`Failed to navigate tab to ${url}`);
          }
          tabId = activeTab.id;
        }
      }

      if (isProtectedNewTabUrl(initialUrl)) {
        await interruptibleDelay(600);
        try {
          const checkTab = await withTimeout(chrome.tabs.get(tabId), 3000, null);
          if (
            checkTab &&
            checkTab.status !== "loading" &&
            isProtectedNewTabUrl(checkTab.url)
          ) {
            const created = await withTimeout(chrome.tabs.create({ url, active: true }), 5000, null);
            if (created && created.id !== undefined) tabId = created.id;
          }
        } catch {
          const created = await withTimeout(chrome.tabs.create({ url, active: true }), 5000, null);
          if (created && created.id !== undefined) tabId = created.id;
        }
      }
    }

    const navWaitDeadline = Date.now() + 650;
    while (!sawLoading && !sawCompleteAfterLoading && Date.now() < navWaitDeadline) {
      if (isRunAborted()) break;
      try {
        const current = await withTimeout(chrome.tabs.get(tabId), 2000, null);
        if (current && current.status === "loading") {
          sawLoading = true;
          break;
        }
        if (current && current.url && current.url.startsWith(url)) {
          break;
        }
      } catch {
        break;
      }
      await delay(60);
    }

    if (!isRunAborted()) {
      await waitForTabComplete(tabId, 12000);
    }
  } finally {
    if (
      listener &&
      typeof chrome !== "undefined" &&
      chrome.tabs &&
      chrome.tabs.onUpdated &&
      typeof chrome.tabs.onUpdated.removeListener === "function"
    ) {
      chrome.tabs.onUpdated.removeListener(listener);
    }
  }

  await interruptibleDelay(waitMs);
  return { tabId, url: (await getTabUrl(tabId)) || url };
}

async function waitForElement(tabId, selectorOrText, timeoutMs = 15000) {
  const pollIntervalMs = 130;
  const deadline = Date.now() + timeoutMs;
  const targets = Array.isArray(selectorOrText) ? selectorOrText : [selectorOrText];

  while (true) {
    if (isRunAborted()) {
      return null;
    }

    try {
      const results = await executeInAllFrames(
        tabId,
        (targetList) => {
          function findByText(root, tag, text) {
            return [...root.querySelectorAll(tag)].find((el) =>
              el.textContent.trim().includes(text)
            );
          }

          const queryDeep = (sel) => {
            const out = [];
            const visit = (root) => {
              if (!root || typeof root.querySelectorAll !== "function") return;
              try {
                out.push(...Array.from(root.querySelectorAll(sel)));
              } catch {
                return;
              }
              const all = root.querySelectorAll("*");
              for (let i = 0; i < all.length; i++) {
                if (all[i] && all[i].shadowRoot) {
                  visit(all[i].shadowRoot);
                }
              }
            };
            visit(document);
            return out;
          };

          const getEffectiveRect = (node) => {
            const rect = node.getBoundingClientRect();
            if (rect && rect.width >= 2 && rect.height >= 2) return rect;
            const style = window.getComputedStyle(node);
            if (style.display === "contents" && node.children) {
              for (const child of Array.from(node.children)) {
                const cRect = getEffectiveRect(child);
                if (cRect && cRect.width >= 2 && cRect.height >= 2) return cRect;
              }
            }
            return rect;
          };

          const isVisible = (node) => {
            if (!node) return false;
            if (node.id === "meta-ai-auto-task-overlay-host") return false;
            if (node.closest && node.closest("#meta-ai-auto-task-overlay-host")) return false;
            if (node.closest && node.closest('[aria-hidden="true"], [inert]')) return false;

            const selfStyle = window.getComputedStyle(node);
            if (selfStyle.display !== "contents" && typeof node.checkVisibility === "function") {
              try {
                if (!node.checkVisibility({ checkVisibilityCSS: true })) {
                  return false;
                }
              } catch {}
            }

            let cur = node;
            while (cur && cur.nodeType === 1) {
              const style = window.getComputedStyle(cur);
              if (
                style.display === "none" ||
                style.visibility === "hidden" ||
                style.visibility === "collapse" ||
                style.opacity === "0"
              ) {
                return false;
              }
              if (
                cur !== node &&
                (style.overflow === "hidden" ||
                  style.overflow === "clip" ||
                  style.overflowX === "hidden" ||
                  style.overflowY === "hidden")
              ) {
                const pr = cur.getBoundingClientRect();
                if (pr && (pr.width < 2 || pr.height < 2)) {
                  return false;
                }
              }
              cur = cur.parentElement;
            }

            const rect = getEffectiveRect(node);
            if (!rect || rect.width < 2 || rect.height < 2) return false;
            const vw = window.innerWidth || 1280;
            if (rect.right <= 2 || rect.left >= vw - 2) return false;
            return true;
          };

          const getLabel = (node) =>
            (
              node.innerText ||
              node.textContent ||
              node.value ||
              node.getAttribute("aria-label") ||
              ""
            )
              .replace(/\s+/g, " ")
              .trim()
              .toLowerCase();

          const accessDeniedBody = ((document.body && document.body.innerText) || "")
            .replace(/\s+/g, " ")
            .toLowerCase();
          if (
            accessDeniedBody.includes("you are not allowed to access this page at this time") ||
            (accessDeniedBody.includes("access denied") &&
              queryDeep("h1, h2, h3, h4, span, div, p").some(
                (n) => isVisible(n) && getLabel(n) === "access denied"
              ))
          ) {
            return "__META_ACCESS_DENIED__";
          }

          for (const target of targetList) {
            if (!target) continue;

            try {
              const allBySelector = queryDeep(target);
              const visibleMatch = allBySelector.find(isVisible);
              if (visibleMatch) {
                return target;
              }
            } catch {}

            const rawTarget = String(target).trim();
            const needle = rawTarget.replace(/\s+/g, " ").toLowerCase();
            if (!needle) continue;

            const interactiveTags =
              'a, button, [role="button"], [role="link"], input[type="button"], input[type="submit"], [tabindex="0"]';
            const interactiveNodes = queryDeep(interactiveTags).filter(isVisible);

            if (interactiveNodes.some((node) => getLabel(node) === needle)) {
              return target;
            }

            const interactivePartial = findByText(document, interactiveTags, rawTarget);
            if (
              (interactivePartial && isVisible(interactivePartial)) ||
              interactiveNodes.some((node) => getLabel(node).includes(needle))
            ) {
              return target;
            }

            const textTags = "h1, h2, h3, h4, p, span, label, div";
            const textNodes = queryDeep(textTags).filter(isVisible);

            if (textNodes.some((node) => getLabel(node) === needle)) {
              return target;
            }

            const looseMatch = textNodes.find((node) => getLabel(node).includes(needle));
            if (looseMatch) {
              return target;
            }
          }

          return null;
        },
        [targets],
        { acceptResult: (val) => Boolean(val) }
      );

      if (Array.isArray(results)) {
        const deniedHit = results.find(
          (entry) => entry && entry.result === "__META_ACCESS_DENIED__"
        );
        if (deniedHit) {
          throw new Error(
            "ACCESS_DENIED_RESET:You are not allowed to access this page at this time."
          );
        }
        const hit = results.find((entry) => entry && entry.result);
        if (hit && hit.result) {
          return hit.result;
        }
      }
    } catch (err) {
      if (err && err.message && err.message.startsWith("ACCESS_DENIED_RESET:")) {
        throw err;
      }
    }

    const remainingMs = deadline - Date.now();
    if (remainingMs <= 0) {
      break;
    }
    if (!(await interruptibleDelay(Math.min(pollIntervalMs, remainingMs)))) {
      return null;
    }
  }

  return null;
}

async function readInputValues(tabId, selector) {
  try {
    const res = await executeInAllFrames(
      tabId,
      (sel) => {
        const queryDeep = (s) => {
          const out = [];
          const visit = (root) => {
            if (!root || typeof root.querySelectorAll !== "function") return;
            try {
              out.push(...Array.from(root.querySelectorAll(s)));
            } catch {
              return;
            }
            const all = root.querySelectorAll("*");
            for (let i = 0; i < all.length; i++) {
              if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
            }
          };
          visit(document);
          return out;
        };
        const isVisible = (node) => {
          if (!node) return false;
          if (node.closest && node.closest('[aria-hidden="true"]')) return false;
          let cur = node;
          while (cur && cur.nodeType === 1) {
            const style = window.getComputedStyle(cur);
            if (
              style.display === "none" ||
              style.visibility === "hidden" ||
              style.visibility === "collapse" ||
              style.opacity === "0"
            ) {
              return false;
            }
            cur = cur.parentElement;
          }
          const rect = node.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0;
        };
        return queryDeep(sel)
          .filter((n) => isVisible(n) && !n.disabled)
          .map((n) => String(n.value ?? ""));
      },
      [selector]
    );
    const values = [];
    if (Array.isArray(res)) {
      for (const r of res) {
        if (r && Array.isArray(r.result)) {
          values.push(...r.result);
        }
      }
    }
    return values;
  } catch {
    return [];
  }
}

async function fillInput(tabId, selector, value, options = {}) {
  const targetVal = String(value ?? "");
  const verifyDelayMs = Number.isFinite(options.verifyDelayMs) ? options.verifyDelayMs : 450;
  const maxFillAttempts = Number.isFinite(options.maxFillAttempts) ? options.maxFillAttempts : 4;
  const matchDigitsOnly = Boolean(options && options.matchDigitsOnly);
  const targetDigits = matchDigitsOnly ? targetVal.replace(/\D/g, "") : "";

  const fillOnce = async (preferExecCommand = false) => {
    const probeResults = await executeInAllFrames(
      tabId,
      (sel) => {
        const queryDeep = (s) => {
          const out = [];
          const visit = (root) => {
            if (!root || typeof root.querySelectorAll !== "function") return;
            try {
              out.push(...Array.from(root.querySelectorAll(s)));
            } catch {
              return;
            }
            const all = root.querySelectorAll("*");
            for (let i = 0; i < all.length; i++) {
              if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
            }
          };
          visit(document);
          return out;
        };

        const isVisible = (node) => {
          if (!node) return false;
          if (node.closest && node.closest('[aria-hidden="true"]')) return false;
          let cur = node;
          while (cur && cur.nodeType === 1) {
            const style = window.getComputedStyle(cur);
            if (
              style.display === "none" ||
              style.visibility === "hidden" ||
              style.visibility === "collapse" ||
              style.opacity === "0"
            ) {
              return false;
            }
            cur = cur.parentElement;
          }
          const rect = node.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0;
        };

        const candidates = queryDeep(sel);
        if (candidates.some((n) => isVisible(n) && !n.disabled)) return 2;
        if (candidates.some((n) => !n.disabled)) return 1;
        return 0;
      },
      [selector]
    );

    let targetFrameId = 0;
    if (Array.isArray(probeResults)) {
      const best =
        probeResults.find((r) => r && r.result === 2) ||
        probeResults.find((r) => r && r.result === 1);
      if (best && typeof best.frameId === "number") {
        targetFrameId = best.frameId;
      }
    }

    const fillRunner = (sel, val, useExec) => {
      const queryDeep = (s) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(s)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const style = window.getComputedStyle(cur);
          if (
            style.display === "none" ||
            style.visibility === "hidden" ||
            style.visibility === "collapse" ||
            style.opacity === "0"
          ) {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const candidates = queryDeep(sel);
      const el =
        candidates.find((node) => isVisible(node) && !node.disabled && !node.readOnly) ||
        candidates.find((node) => isVisible(node) && !node.disabled) ||
        candidates.find((node) => !node.disabled) ||
        candidates[0];

      if (!el) {
        return { ok: false, error: `Element not found: ${sel}` };
      }

      if (typeof el.scrollIntoView === "function") {
        el.scrollIntoView({ block: "center", behavior: "instant" });
      }
      el.focus();
      if (typeof el.click === "function") {
        try {
          el.click();
        } catch {}
      }

      const proto =
        el instanceof window.HTMLTextAreaElement
          ? window.HTMLTextAreaElement.prototype
          : window.HTMLInputElement.prototype;
      const valueSetter = Object.getOwnPropertyDescriptor(proto, "value")?.set;

      const resetTracker = (node) => {
        try {
          if (node._valueTracker && typeof node._valueTracker.setValue === "function") {
            node._valueTracker.setValue("__reset__");
          }
        } catch {}
      };

      const dispatchInputEvents = (node, inputVal) => {
        try {
          if (typeof InputEvent === "function") {
            node.dispatchEvent(
              new InputEvent("beforeinput", {
                bubbles: true,
                cancelable: true,
                composed: true,
                inputType: "insertText",
                data: inputVal,
              })
            );
          }
        } catch {}
        try {
          if (typeof InputEvent === "function") {
            node.dispatchEvent(
              new InputEvent("input", {
                bubbles: true,
                cancelable: true,
                composed: true,
                inputType: "insertText",
                data: inputVal,
              })
            );
          } else {
            node.dispatchEvent(new Event("input", { bubbles: true }));
          }
        } catch {
          node.dispatchEvent(new Event("input", { bubbles: true }));
        }
        node.dispatchEvent(new Event("change", { bubbles: true }));
      };

      if (el.value) {
        resetTracker(el);
        if (valueSetter) {
          valueSetter.call(el, "");
        } else {
          el.value = "";
        }
        el.dispatchEvent(new Event("input", { bubbles: true }));
      }

      let execWorked = false;
      if (useExec && typeof document.execCommand === "function") {
        try {
          el.focus();
          if (typeof el.select === "function") el.select();
          document.execCommand("selectAll", false, null);
          document.execCommand("insertText", false, val);
          execWorked = String(el.value || "").trim() === String(val).trim();
        } catch {}
      }

      if (!execWorked) {
        resetTracker(el);
        if (valueSetter) {
          valueSetter.call(el, val);
        } else {
          el.value = val;
        }
        dispatchInputEvents(el, val);
      } else {
        el.dispatchEvent(new Event("change", { bubbles: true }));
      }
      return { ok: true, value: el.value };
    };

    let results = null;
    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    try {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func: fillRunner,
          args: [selector, targetVal, preferExecCommand],
        }),
        4000,
        null
      );
    } catch {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func: fillRunner,
          args: [selector, targetVal, preferExecCommand],
        }),
        4000,
        null
      );
    }

    const outcome = results && results[0] && results[0].result;
    if (!outcome || !outcome.ok) {
      throw new Error((outcome && outcome.error) || `Failed to fill input: ${selector}`);
    }
    return outcome;
  };

  let lastError = null;
  for (let attempt = 0; attempt < maxFillAttempts; attempt++) {
    if (isRunAborted()) throw new Error("Aborted");
    try {
      await fillOnce(attempt >= 1);
      if (verifyDelayMs > 0) {
        await interruptibleDelay(verifyDelayMs);
      }
      const currentValues = await readInputValues(tabId, selector);
      if (
        currentValues.some((v) => v.trim() === targetVal.trim()) ||
        (matchDigitsOnly &&
          targetDigits.length >= 6 &&
          currentValues.some((v) => {
            const digits = String(v).replace(/\D/g, "");
            return digits === targetDigits || digits.endsWith(targetDigits);
          })) ||
        (currentValues.length === 0 && targetVal === "")
      ) {
        return true;
      }
      lastError = new Error(
        `Input "${selector}" did not retain value after settle (got: ${JSON.stringify(currentValues)})`
      );
    } catch (err) {
      lastError = err;
    }

    if (attempt < maxFillAttempts - 1) {
      await interruptibleDelay(350);
    }
  }

  throw lastError || new Error(`Failed to verify filled input: ${selector}`);
}

async function fillDobFields(tabId, dob, options = { yearOnly: false }) {
  const probeResults = await executeInAllFrames(tabId, () => {
    const controls = document.querySelectorAll(
      "select, input:not([type='hidden']):not([type='password']), [role='combobox'], [role='button'], [aria-haspopup='listbox'], [aria-haspopup='menu'], button, [tabindex='0']"
    );
    return controls.length >= 1;
  });

  let targetFrameId = 0;
  if (Array.isArray(probeResults)) {
    const found =
      probeResults.find((r) => r && r.result === true && r.frameId === 0) ||
      probeResults.find((r) => r && r.result === true);
    if (found && typeof found.frameId === "number") {
      targetFrameId = found.frameId;
    }
  }

  const runInFrame = async (func, args) => {
    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    try {
      const res = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func,
          args,
        }),
        4000,
        null
      );
      return res && res[0] ? res[0].result : null;
    } catch {
      const res = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func,
          args,
        }),
        4000,
        null
      );
      return res && res[0] ? res[0].result : null;
    }
  };

  const selectComboOrField = async (roleType, targetCandidates, yearMatchRegex = null) => {
    const prep = await runInFrame(
      ({ role, candidates, yearRegexSource }) => {
        const MONTH_NAMES = [
          "january", "february", "march", "april", "may", "june",
          "july", "august", "september", "october", "november", "december",
        ];

        const queryDeep = (sel) => {
          const out = [];
          const visit = (root) => {
            if (!root || typeof root.querySelectorAll !== "function") return;
            try {
              out.push(...Array.from(root.querySelectorAll(sel)));
            } catch {
              return;
            }
            const all = root.querySelectorAll("*");
            for (let i = 0; i < all.length; i++) {
              if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
            }
          };
          visit(document);
          return out;
        };

        const getEffectiveRect = (node) => {
          const rect = node.getBoundingClientRect();
          if (rect && rect.width >= 2 && rect.height >= 2) return rect;
          const style = window.getComputedStyle(node);
          if (style.display === "contents" && node.children) {
            for (const child of Array.from(node.children)) {
              const cRect = getEffectiveRect(child);
              if (cRect && cRect.width >= 2 && cRect.height >= 2) return cRect;
            }
          }
          return rect;
        };

        const isVisible = (node) => {
          if (!node) return false;
          if (node.id === "meta-ai-auto-task-overlay-host") return false;
          if (node.closest && node.closest('[aria-hidden="true"]')) return false;
          let cur = node;
          while (cur && cur.nodeType === 1) {
            const style = window.getComputedStyle(cur);
            if (
              style.display === "none" ||
              style.visibility === "hidden" ||
              style.visibility === "collapse" ||
              style.opacity === "0"
            ) {
              return false;
            }
            cur = cur.parentElement;
          }
          const rect = getEffectiveRect(node);
          return rect && rect.width >= 2 && rect.height >= 2;
        };

        const resetTracker = (node) => {
          try {
            if (node._valueTracker && typeof node._valueTracker.setValue === "function") {
              node._valueTracker.setValue("__reset__");
            }
          } catch {}
        };

        const setInputVal = (el, val) => {
          el.focus();
          const setter = Object.getOwnPropertyDescriptor(
            window.HTMLInputElement.prototype,
            "value"
          )?.set;
          resetTracker(el);
          if (setter) {
            setter.call(el, "");
            el.dispatchEvent(new Event("input", { bubbles: true }));
            resetTracker(el);
            setter.call(el, String(val));
          } else {
            el.value = String(val);
          }
          el.dispatchEvent(new Event("input", { bubbles: true }));
          el.dispatchEvent(new Event("change", { bubbles: true }));
          try {
            el.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: "0" }));
          } catch {}
          el.dispatchEvent(new Event("blur", { bubbles: true }));
        };

        const setSelectVal = (el, candList) => {
          const lowerCands = candList.map((c) => String(c).trim().toLowerCase());
          const opts = Array.from(el.options || []);
          const match = opts.find((opt) => {
            const val = String(opt.value || "").trim().toLowerCase();
            const txt = String(opt.textContent || "").trim().toLowerCase();
            return lowerCands.some((c) => val === c || txt === c || txt.startsWith(c));
          });
          if (!match) return false;
          const setter = Object.getOwnPropertyDescriptor(
            window.HTMLSelectElement.prototype,
            "value"
          )?.set;
          if (setter) setter.call(el, match.value);
          else el.value = match.value;
          el.dispatchEvent(new Event("input", { bubbles: true }));
          el.dispatchEvent(new Event("change", { bubbles: true }));
          return true;
        };

        const dispatchFullClick = (clickable) => {
          if (!clickable) return;
          if (typeof clickable.scrollIntoView === "function") {
            clickable.scrollIntoView({ block: "center", inline: "center", behavior: "instant" });
          }
          if (typeof clickable.focus === "function") {
            clickable.focus();
          }
          const rect = getEffectiveRect(clickable);
          const cx = rect.left + rect.width / 2;
          const cy = rect.top + rect.height / 2;
          const baseInit = {
            bubbles: true,
            cancelable: true,
            composed: true,
            view: window,
            clientX: cx,
            clientY: cy,
            button: 0,
          };
          try {
            clickable.dispatchEvent(
              new PointerEvent("pointerdown", { ...baseInit, buttons: 1, pointerId: 1, isPrimary: true })
            );
          } catch {}
          clickable.dispatchEvent(new MouseEvent("mousedown", { ...baseInit, buttons: 1 }));
          try {
            clickable.dispatchEvent(
              new PointerEvent("pointerup", { ...baseInit, buttons: 0, pointerId: 1, isPrimary: true })
            );
          } catch {}
          clickable.dispatchEvent(new MouseEvent("mouseup", { ...baseInit, buttons: 0 }));
          clickable.click();
        };

        const maxAllowedWidth = Math.max(640, (window.innerWidth || 1280) * 0.96);
        const rawCombos = queryDeep(
          'select, input:not([type="hidden"]):not([type="password"]), [role="combobox"], [role="button"], [aria-haspopup="listbox"], [aria-haspopup="menu"], button, [tabindex="0"]'
        ).filter(isVisible);

        const isDedicatedPickerControl = (node) =>
          node.tagName === "SELECT" ||
          node.tagName === "INPUT" ||
          node.getAttribute("role") === "combobox" ||
          node.hasAttribute("aria-haspopup");

        const parsedControls = [];
        for (const c of rawCombos) {
          if (c.disabled) continue;
          if (
            c.getAttribute("role") !== "combobox" &&
            c.querySelector('[role="combobox"], [aria-haspopup="listbox"], [aria-haspopup="menu"], select')
          ) {
            continue;
          }
          const r = getEffectiveRect(c);
          if (
            c.tagName !== "SELECT" &&
            (r.height > 96 || r.height < 20 || r.width < 45 || r.width > maxAllowedWidth)
          ) {
            continue;
          }

          const t = [
            c.innerText || c.textContent || "",
            c.getAttribute("aria-label") || "",
            c.getAttribute("placeholder") || "",
            c.getAttribute("name") || "",
            c.getAttribute("id") || "",
            c.getAttribute("autocomplete") || "",
            c.value || "",
          ]
            .join(" ")
            .replace(/\s+/g, " ")
            .trim()
            .toLowerCase();

          if (
            !t ||
            t.includes("continue") ||
            t.includes("already have") ||
            t.includes("save login") ||
            t.includes("log in") ||
            t.includes("sign in") ||
            t.includes("sign up") ||
            t.includes("terms") ||
            t.includes("privacy") ||
            t.includes("cookie") ||
            t.includes("meta platforms") ||
            t.includes("©") ||
            t.includes("email") ||
            t.includes("password")
          ) {
            continue;
          }

          let detectedRole = "";
          if (
            /\byear\b|\byyyy\b|bday-year/.test(t) ||
            (/\b(19\d\d|20\d\d)\b/.test(t) && t.length < 40)
          ) {
            detectedRole = "year";
          } else if (
            /\bmonth\b|\bmm\b|bday-month/.test(t) ||
            MONTH_NAMES.some((mn) => t.includes(mn) || new RegExp(`\\b${mn.slice(0, 3)}\\b`).test(t))
          ) {
            detectedRole = "month";
          } else if (
            /\bday\b|\bdd\b|bday-day/.test(t) ||
            (/\b([12]?\d|3[01])\b/.test(t) &&
              (isDedicatedPickerControl(c) || c.getAttribute("role") === "button"))
          ) {
            detectedRole = "day";
          }

          parsedControls.push({
            el: c,
            role: detectedRole,
            text: t,
            rect: r,
            priority: isDedicatedPickerControl(c) ? 2 : 1,
          });
        }

        const roleMatches = parsedControls
          .filter((item) => item.role === role)
          .sort((a, b) => b.priority - a.priority);
        let targetEntry = roleMatches[0] || null;
        if (!targetEntry) {
          const dobSelects = parsedControls.filter((item) => isDedicatedPickerControl(item.el));
          if (dobSelects.length >= 3) {
            const idxMap = { month: 0, day: 1, year: 2 };
            if (role === "year") {
              const sortedByWidth = dobSelects.slice().sort((a, b) => b.rect.width - a.rect.width);
              const sortedByBottom = dobSelects.slice().sort((a, b) => b.rect.top - a.rect.top);
              targetEntry =
                sortedByWidth[0].rect.width > sortedByWidth[1].rect.width + 40
                  ? sortedByWidth[0]
                  : sortedByBottom[0].rect.top > sortedByBottom[1].rect.top + 12
                    ? sortedByBottom[0]
                    : dobSelects[2];
            } else {
              targetEntry = dobSelects[idxMap[role]] || null;
            }
          }
        }

        if (!targetEntry) {
          return { ok: false, missing: true };
        }

        const targetEl = targetEntry.el;
        const currentText = String(targetEl.value || targetEl.innerText || targetEl.textContent || "")
          .replace(/\s+/g, " ")
          .trim();
        const lowerText = currentText.toLowerCase();

        if (role === "year") {
          const ym = currentText.match(/\b(19\d\d|20\d\d)\b/);
          const parsedYear = ym ? Number(ym[1]) : NaN;
          if (
            Number.isFinite(parsedYear) &&
            parsedYear >= 1940 &&
            parsedYear <= 2006 &&
            (!yearRegexSource || new RegExp(yearRegexSource).test(currentText))
          ) {
            return { ok: true, done: true, valueText: currentText, extractedYear: parsedYear };
          }
        } else if (role === "month") {
          const hasValidMonth =
            lowerText &&
            !lowerText.includes("month") &&
            (MONTH_NAMES.some(
              (mn) => lowerText.includes(mn) || new RegExp(`\\b${mn.slice(0, 3)}\\b`).test(lowerText)
            ) ||
              /^(1[0-2]|0?[1-9])$/.test(lowerText));
          if (hasValidMonth) {
            return { ok: true, done: true, valueText: currentText };
          }
        } else if (role === "day") {
          const hasValidDay =
            lowerText &&
            !lowerText.includes("day") &&
            /\b([12]?\d|3[01])\b/.test(lowerText) &&
            !/\b(19\d\d|20\d\d)\b/.test(lowerText);
          if (hasValidDay) {
            return { ok: true, done: true, valueText: currentText };
          }
        }

        if (targetEl.tagName === "SELECT") {
          if (!setSelectVal(targetEl, candidates)) {
            return { ok: false, error: `Could not select ${role} option from <select>` };
          }
          const updatedVal = String(targetEl.value || "");
          const ym = updatedVal.match(/\b(19\d\d|20\d\d)\b/);
          return {
            ok: true,
            done: true,
            valueText: updatedVal,
            extractedYear: ym ? Number(ym[1]) : undefined,
          };
        }

        if (targetEl.tagName === "INPUT" && targetEl.getAttribute("role") !== "combobox") {
          setInputVal(targetEl, candidates[0]);
          const updatedVal = String(targetEl.value || "");
          const ym = updatedVal.match(/\b(19\d\d|20\d\d)\b/);
          return {
            ok: true,
            done: true,
            valueText: updatedVal,
            extractedYear: ym ? Number(ym[1]) : undefined,
          };
        }

        dispatchFullClick(targetEl);
        return { ok: true, done: false };
      },
      [{ role: roleType, candidates: targetCandidates, yearRegexSource: yearMatchRegex }]
    );

    if (!prep) {
      throw new Error(`Failed inspecting ${roleType} field`);
    }
    if (prep.missing) {
      return { missing: true };
    }
    if (!prep.ok) {
      throw new Error(prep.error || `Failed preparing ${roleType} field`);
    }
    if (prep.done) {
      return prep;
    }

    const pollDeadline = Date.now() + 6500;
    await interruptibleDelay(220);
    let scrollDirection = 1;

    while (Date.now() < pollDeadline) {
      if (isRunAborted()) throw new Error("Aborted");
      const pickOutcome = await runInFrame(
        ({ role, candidates, dir }) => {
          const lowerCands = candidates.map((c) => String(c).trim().toLowerCase());
          const queryDeep = (sel) => {
            const out = [];
            const visit = (root) => {
              if (!root || typeof root.querySelectorAll !== "function") return;
              try {
                out.push(...Array.from(root.querySelectorAll(sel)));
              } catch {
                return;
              }
              const all = root.querySelectorAll("*");
              for (let i = 0; i < all.length; i++) {
                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
              }
            };
            visit(document);
            return out;
          };

          const getEffectiveRect = (node) => {
            const rect = node.getBoundingClientRect();
            if (rect && rect.width >= 2 && rect.height >= 2) return rect;
            const style = window.getComputedStyle(node);
            if (style.display === "contents" && node.children) {
              for (const child of Array.from(node.children)) {
                const cRect = getEffectiveRect(child);
                if (cRect && cRect.width >= 2 && cRect.height >= 2) return cRect;
              }
            }
            return rect;
          };

          const isVisible = (node) => {
            if (!node) return false;
            if (node.id === "meta-ai-auto-task-overlay-host") return false;
            if (node.closest && node.closest('[aria-hidden="true"]')) return false;
            let cur = node;
            while (cur && cur.nodeType === 1) {
              const style = window.getComputedStyle(cur);
              if (
                style.display === "none" ||
                style.visibility === "hidden" ||
                style.visibility === "collapse" ||
                style.opacity === "0"
              ) {
                return false;
              }
              cur = cur.parentElement;
            }
            const rect = getEffectiveRect(node);
            return rect && rect.width >= 2 && rect.height >= 2;
          };

          const dispatchFullClick = (clickable) => {
            if (typeof clickable.scrollIntoView === "function") {
              clickable.scrollIntoView({ block: "center", inline: "center", behavior: "instant" });
            }
            if (typeof clickable.focus === "function") {
              clickable.focus();
            }
            const rect = getEffectiveRect(clickable);
            const cx = rect.left + rect.width / 2;
            const cy = rect.top + rect.height / 2;
            const baseInit = {
              bubbles: true,
              cancelable: true,
              composed: true,
              view: window,
              clientX: cx,
              clientY: cy,
              button: 0,
            };
            try {
              clickable.dispatchEvent(
                new PointerEvent("pointerdown", { ...baseInit, buttons: 1, pointerId: 1, isPrimary: true })
              );
            } catch {}
            clickable.dispatchEvent(new MouseEvent("mousedown", { ...baseInit, buttons: 1 }));
            try {
              clickable.dispatchEvent(
                new PointerEvent("pointerup", { ...baseInit, buttons: 0, pointerId: 1, isPrimary: true })
              );
            } catch {}
            clickable.dispatchEvent(new MouseEvent("mouseup", { ...baseInit, buttons: 0 }));
            clickable.click();
          };

          const optionQuery =
            '[role="option"], [role="menuitem"], [role="menuitemradio"], [role="radio"], [role="button"], li, button, a, span, div';
          const candidatesEls = queryDeep(optionQuery).filter((el) => {
            if (el.id === "meta-ai-auto-task-overlay-host") return false;
            const elRole = (el.getAttribute("role") || "").toLowerCase();
            // Skip combobox/haspopup triggers themselves, but allow options inside ARIA 1.1 [role="combobox"] wrappers
            if (el.hasAttribute("aria-haspopup") || elRole === "combobox") {
              return false;
            }
            if (
              el.closest &&
              el.closest('[aria-haspopup]') &&
              !el.closest('[role="listbox"], [role="menu"]')
            ) {
              return false;
            }
            let cur = el;
            while (cur && cur.nodeType === 1) {
              const st = window.getComputedStyle(cur);
              if (st.display === "none" || st.visibility === "hidden") return false;
              cur = cur.parentElement;
            }
            return true;
          });

          const matches = candidatesEls.filter((node) => {
            const txt = (node.innerText || node.textContent || "")
              .replace(/\s+/g, " ")
              .trim()
              .toLowerCase();
            const dataVal = (node.getAttribute("data-value") || "").trim().toLowerCase();
            const ariaLabel = (node.getAttribute("aria-label") || "").trim().toLowerCase();
            return lowerCands.some((c) => txt === c || dataVal === c || ariaLabel === c);
          });

          const exactMatch =
            matches.find(
              (n) =>
                ["OPTION", "LI", "BUTTON", "A"].includes((n.tagName || "").toUpperCase()) ||
                ["option", "menuitem", "menuitemradio", "radio", "button"].includes(
                  n.getAttribute("role") || ""
                )
            ) || matches[matches.length - 1];

          if (exactMatch) {
            const clickable =
              exactMatch.closest(
                '[role="option"], [role="menuitem"], [role="menuitemradio"], [role="radio"], [role="button"], li, button, a, [tabindex]'
              ) || exactMatch;
            if (
              !clickable.hasAttribute("aria-haspopup") &&
              clickable.getAttribute("role") !== "combobox"
            ) {
              dispatchFullClick(clickable);
              return { status: "clicked" };
            }
          }

          const sampleNode = candidatesEls.find((n) => {
            if (!isVisible(n)) return false;
            const t = (n.innerText || n.textContent || "").trim();
            if (role === "year") return /^(19\d\d|20[0-2]\d)$/.test(t);
            if (role === "day") return /^([12]?\d|3[01])$/.test(t);
            return /^(january|february|march|april|may|june|july|august|september|october|november|december)/i.test(
              t
            );
          });

          if (sampleNode) {
            let scroller = sampleNode.parentElement;
            while (scroller && scroller !== document.body && scroller !== document.documentElement) {
              const st = window.getComputedStyle(scroller);
              const overflowY = st.overflowY || st.overflow || "";
              if (
                scroller.scrollHeight > scroller.clientHeight + 8 &&
                /auto|scroll|overlay/i.test(overflowY)
              ) {
                const prevTop = scroller.scrollTop;
                const delta =
                  Math.max(200, Math.round(scroller.clientHeight * 0.65)) * (dir >= 0 ? 1 : -1);
                scroller.scrollTop = Math.max(0, prevTop + delta);
                scroller.dispatchEvent(new Event("scroll", { bubbles: true }));
                return { status: "scrolled", moved: scroller.scrollTop !== prevTop };
              }
              if (scroller.scrollHeight > scroller.clientHeight + 24) {
                const prevTop = scroller.scrollTop;
                const delta =
                  Math.max(200, Math.round(scroller.clientHeight * 0.65)) * (dir >= 0 ? 1 : -1);
                scroller.scrollTop = Math.max(0, prevTop + delta);
                if (scroller.scrollTop !== prevTop) {
                  scroller.dispatchEvent(new Event("scroll", { bubbles: true }));
                  return { status: "scrolled", moved: true };
                }
              }
              scroller = scroller.parentElement;
            }
            window.scrollBy(0, 220 * (dir >= 0 ? 1 : -1));
            return { status: "scrolled-window", moved: true };
          }

          return { status: "waiting" };
        },
        [{ role: roleType, candidates: targetCandidates, dir: scrollDirection }]
      );

      if (pickOutcome && pickOutcome.status === "scrolled" && pickOutcome.moved === false) {
        scrollDirection = scrollDirection * -1;
      }

      if (pickOutcome && pickOutcome.status === "clicked") {
        await interruptibleDelay(300);
        if (roleType === "year") {
          const check = await runInFrame((targetYearStr) => {
            const elems = Array.from(
              document.querySelectorAll(
                '[role="combobox"], [role="button"], [aria-haspopup="listbox"], [aria-haspopup="menu"], select, button, [tabindex="0"]'
              )
            );
            for (const el of elems) {
              if (
                el.getAttribute("role") !== "combobox" &&
                el.querySelector('[role="combobox"], [aria-haspopup="listbox"], select')
              ) {
                continue;
              }
              const elRole = (el.getAttribute("role") || "").toLowerCase();
              if (["option", "menuitem", "menuitemradio", "radio"].includes(elRole)) continue;
              if (el.closest && el.closest('[role="listbox"], [role="menu"]')) continue;
              const txt = (el.value || el.innerText || el.textContent || "").trim();
              if (txt.includes(targetYearStr)) {
                return { verified: true, extractedYear: Number(targetYearStr), valueText: txt };
              }
            }
            const openYears = Array.from(
              document.querySelectorAll('[role="option"], [role="menuitem"], li, span, div')
            ).filter((n) => {
              if (
                n.closest &&
                n.closest('[aria-haspopup]') &&
                !n.closest('[role="listbox"], [role="menu"]')
              ) {
                return false;
              }
              const t = (n.innerText || n.textContent || "").trim();
              return t === "2026" || t === "2025" || t === "2024" || t === "2023";
            }).length;
            return { verified: openYears < 3, extractedYear: Number(targetYearStr) };
          }, [String(targetCandidates[0])]);
          if (check && check.verified) {
            return { ok: true, done: true, extractedYear: check.extractedYear };
          }
        } else {
          return { ok: true, done: true };
        }
      }

      await interruptibleDelay(160);
    }

    throw new Error(`Could not select ${roleType} (${targetCandidates[0]}) from DOB picker`);
  };

  const MONTH_NAMES = [
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
  ];
  const targetYear = Math.min(2006, Math.max(1940, Number(dob && dob.year) || 1999));
  const targetMonth = Math.min(12, Math.max(1, Number(dob && dob.month) || 6));
  const targetDay = Math.min(28, Math.max(1, Number(dob && dob.day) || 15));

  const yearRes = await selectComboOrField("year", [String(targetYear)], `\\b${targetYear}\\b`);
  if (yearRes.missing) {
    throw new Error("Year field not found on DOB screen");
  }
  const finalYear =
    Number.isFinite(yearRes.extractedYear) && yearRes.extractedYear <= 2006
      ? yearRes.extractedYear
      : targetYear;

  await interruptibleDelay(150);

  let finalMonth = targetMonth;
  if (!(options && options.skipMonthDay)) {
    const mName = MONTH_NAMES[targetMonth - 1];
    const mShort = mName.slice(0, 3);
    const monthRes = await selectComboOrField("month", [
      mName,
      mShort,
      String(targetMonth),
      String(targetMonth).padStart(2, "0"),
    ]).catch(() => ({ missing: true }));
    if (monthRes && monthRes.valueText) {
      const mLower = monthRes.valueText.toLowerCase();
      const idx = MONTH_NAMES.findIndex(
        (mn) => mLower.includes(mn.toLowerCase()) || mLower.includes(mn.slice(0, 3).toLowerCase())
      );
      if (idx >= 0) finalMonth = idx + 1;
      else {
        const mNum = mLower.match(/\b(1[0-2]|0?[1-9])\b/);
        if (mNum) finalMonth = Number(mNum[1]);
      }
    }

    await interruptibleDelay(120);

    const dayRes = await selectComboOrField("day", [
      String(targetDay),
      String(targetDay).padStart(2, "0"),
    ]).catch(() => ({ missing: true }));
    let finalDay = targetDay;
    if (dayRes && dayRes.valueText) {
      const dNum = dayRes.valueText.match(/\b([12]?\d|3[01])\b/);
      if (dNum) finalDay = Number(dNum[1]);
    }
    return { month: finalMonth, day: finalDay, year: finalYear };
  }

  return { month: finalMonth, day: targetDay, year: finalYear };
}

async function findAndFillPasswordReactSafe(tabId, password, waitMs = 3200) {
  const cleanPwd = String(password || "");
  if (cleanPwd.length < 6) {
    throw new Error("Account password must be at least 6 characters.");
  }

  const pollDeadline = Date.now() + Math.max(0, Number(waitMs) || 0);

  const runAttempt = async (pwdVal) => {
    const probeResults = await executeInAllFrames(tabId, () => {
      const inputs = [];
      const visit = (root) => {
        if (!root || typeof root.querySelectorAll !== "function") return;
        inputs.push(...Array.from(root.querySelectorAll("input")));
        const all = root.querySelectorAll("*");
        for (let i = 0; i < all.length; i++) {
          if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
        }
      };
      visit(document);

      const getInputMeta = (i) => {
        const parts = [
          i.placeholder,
          i.getAttribute("aria-label"),
          i.name,
          i.id,
          i.getAttribute("autocomplete"),
        ];
        if (i.labels && i.labels.length > 0) {
          for (const lbl of Array.from(i.labels)) {
            parts.push(lbl.innerText || lbl.textContent || "");
          }
        }
        let box = i.parentElement;
        for (let d = 0; d < 2 && box; d++) {
          const txt = (box.innerText || box.textContent || "").trim();
          if (txt && txt.length < 60) parts.push(txt);
          box = box.parentElement;
        }
        return parts.filter(Boolean).join(" ").toLowerCase();
      };

      return inputs.some((i) => {
        const r = i.getBoundingClientRect();
        if (r.width <= 16 || r.height <= 8) return false;
        const type = (i.type || "").toLowerCase();
        const meta = getInputMeta(i);
        return type === "password" || meta.includes("password");
      });
    });

    let targetFrameId = -1;
    if (Array.isArray(probeResults)) {
      const hit = probeResults.find((r) => r && r.result === true);
      if (hit) targetFrameId = typeof hit.frameId === "number" ? hit.frameId : 0;
    }
    if (targetFrameId === -1) {
      return { found: false, filled: false, length: 0 };
    }

    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    const filler = (val) => {
      const inputs = [];
      const visit = (root) => {
        if (!root || typeof root.querySelectorAll !== "function") return;
        inputs.push(...Array.from(root.querySelectorAll("input")));
        const all = root.querySelectorAll("*");
        for (let i = 0; i < all.length; i++) {
          if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
        }
      };
      visit(document);

      const getInputMeta = (i) => {
        const parts = [
          i.placeholder,
          i.getAttribute("aria-label"),
          i.name,
          i.id,
          i.getAttribute("autocomplete"),
        ];
        if (i.labels && i.labels.length > 0) {
          for (const lbl of Array.from(i.labels)) {
            parts.push(lbl.innerText || lbl.textContent || "");
          }
        }
        let box = i.parentElement;
        for (let d = 0; d < 2 && box; d++) {
          const txt = (box.innerText || box.textContent || "").trim();
          if (txt && txt.length < 60) parts.push(txt);
          box = box.parentElement;
        }
        return parts.filter(Boolean).join(" ").toLowerCase();
      };

      const pwdEl = inputs.find((i) => {
        if (i.disabled || i.readOnly) return false;
        let cur = i;
        while (cur && cur.nodeType === 1) {
          const st = window.getComputedStyle(cur);
          if (st.display === "none" || st.visibility === "hidden" || st.opacity === "0") {
            return false;
          }
          cur = cur.parentElement;
        }
        const r = i.getBoundingClientRect();
        if (r.width <= 16 || r.height <= 8) return false;
        const type = (i.type || "").toLowerCase();
        const meta = getInputMeta(i);
        return type === "password" || meta.includes("password");
      });

      if (!pwdEl) {
        return { found: false, filled: false, length: 0 };
      }

      if (typeof pwdEl.scrollIntoView === "function") {
        pwdEl.scrollIntoView({ block: "center", behavior: "instant" });
      }
      pwdEl.focus();
      if (typeof pwdEl.click === "function") {
        try {
          pwdEl.click();
        } catch {}
      }

      try {
        if (pwdEl._valueTracker && typeof pwdEl._valueTracker.setValue === "function") {
          pwdEl._valueTracker.setValue("__reset__");
        }
      } catch {}

      const proto = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, "value");
      if (proto && proto.set) {
        proto.set.call(pwdEl, val);
      } else {
        pwdEl.value = val;
      }

      try {
        if (typeof InputEvent === "function") {
          pwdEl.dispatchEvent(
            new InputEvent("beforeinput", {
              bubbles: true,
              cancelable: true,
              composed: true,
              inputType: "insertText",
              data: val,
            })
          );
          pwdEl.dispatchEvent(
            new InputEvent("input", {
              bubbles: true,
              cancelable: true,
              composed: true,
              inputType: "insertText",
              data: val,
            })
          );
        } else {
          pwdEl.dispatchEvent(new Event("input", { bubbles: true }));
        }
      } catch {
        pwdEl.dispatchEvent(new Event("input", { bubbles: true }));
      }
      pwdEl.dispatchEvent(new Event("change", { bubbles: true }));
      try {
        pwdEl.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: "a" }));
      } catch {}

      return {
        found: true,
        filled: String(pwdEl.value || "") === val && val.length >= 6,
        length: String(pwdEl.value || "").length,
      };
    };

    let res = null;
    try {
      res = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func: filler,
          args: [pwdVal],
        }),
        3000,
        null
      );
    } catch {
      res = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func: filler,
          args: [pwdVal],
        }),
        3000,
        null
      );
    }
    return (res && res[0] && res[0].result) || { found: false, filled: false, length: 0 };
  };

  while (true) {
    if (isRunAborted()) {
      return { found: false, filled: false, length: 0 };
    }
    try {
      const outcome = await runAttempt(cleanPwd);
      if (outcome.found && outcome.filled) {
        await interruptibleDelay(200);
        return outcome;
      }
    } catch {}
    if (Date.now() >= pollDeadline) break;
    if (!(await interruptibleDelay(140))) {
      return { found: false, filled: false, length: 0 };
    }
  }

  return { found: false, filled: false, length: 0 };
}

async function checkDobContinueConditions(tabId) {
  try {
    const res = await executeInAllFrames(tabId, () => {
      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const maxAllowedWidth = Math.max(640, (window.innerWidth || 1280) * 0.96);
      const isVisible = (node) => {
        if (!node) return false;
        if (node.id === "meta-ai-auto-task-overlay-host") return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const st = window.getComputedStyle(cur);
          if (st.display === "none" || st.visibility === "hidden" || st.opacity === "0") {
            return false;
          }
          cur = cur.parentElement;
        }
        const r = node.getBoundingClientRect();
        return r && r.width > 0 && r.height > 0;
      };

      let detectedYear = null;
      const yearCandidates = queryDeep(
        'select, input:not([type="hidden"]):not([type="password"]), [role="combobox"], [role="button"], [aria-haspopup="listbox"], [aria-haspopup="menu"], button, [tabindex="0"]'
      )
        .filter((c) => {
          if (!isVisible(c)) return false;
          if (
            c.getAttribute("role") !== "combobox" &&
            c.querySelector('[role="combobox"], [aria-haspopup="listbox"], [aria-haspopup="menu"], select')
          ) {
            return false;
          }
          const cRole = (c.getAttribute("role") || "").toLowerCase();
          if (["option", "menuitem", "menuitemradio", "radio"].includes(cRole)) return false;
          if (c.closest && c.closest('[role="listbox"], [role="menu"]')) return false;
          const r = c.getBoundingClientRect();
          if (
            c.tagName !== "SELECT" &&
            (r.height > 96 || r.height < 20 || r.width < 45 || r.width > maxAllowedWidth)
          ) {
            return false;
          }
          return true;
        })
        .sort((a, b) => {
          const prio = (n) =>
            n.tagName === "SELECT" ||
            n.tagName === "INPUT" ||
            n.getAttribute("role") === "combobox" ||
            n.hasAttribute("aria-haspopup")
              ? 2
              : 1;
          return prio(b) - prio(a);
        });

      for (const c of yearCandidates) {
        const txt = (
          (c.value || "") +
          " " +
          (c.innerText || c.textContent || "") +
          " " +
          (c.getAttribute("aria-label") || "")
        )
          .replace(/\s+/g, " ")
          .trim()
          .toLowerCase();
        if (
          txt.includes("continue") ||
          txt.includes("already have") ||
          txt.includes("save login") ||
          txt.includes("terms") ||
          txt.includes("privacy") ||
          txt.includes("cookie") ||
          txt.includes("meta platforms") ||
          txt.includes("©")
        ) {
          continue;
        }
        const m = txt.match(/\b(19\d\d|20\d\d)\b/);
        if (m) {
          detectedYear = Number(m[1]);
          break;
        }
      }
      const yearOk = Number.isFinite(detectedYear) && detectedYear >= 1940 && detectedYear <= 2006;

      const pwdEl = queryDeep("input").find((i) => {
        if (!isVisible(i)) return false;
        const r = i.getBoundingClientRect();
        if (r.width <= 20 || r.height <= 12) return false;
        const type = (i.type || "").toLowerCase();
        const meta = (
          (i.placeholder || "") +
          " " +
          (i.getAttribute("aria-label") || "") +
          " " +
          (i.name || "") +
          " " +
          (i.getAttribute("autocomplete") || "")
        ).toLowerCase();
        return type === "password" || meta.includes("password");
      });
      const hasPwdInput = Boolean(pwdEl);
      const pwdLength = pwdEl ? String(pwdEl.value || "").length : 0;
      const pwdOk = hasPwdInput && pwdLength >= 6;

      const btns = queryDeep('button, [role="button"], input[type="submit"]').filter(isVisible);
      const contBtn = btns.find((b) => {
        const lbl = (b.innerText || b.textContent || b.value || b.getAttribute("aria-label") || "")
          .replace(/\s+/g, " ")
          .trim()
          .toLowerCase();
        return lbl === "continue" || lbl === "next" || (b.getAttribute("type") || "").toLowerCase() === "submit";
      });
      let continueEnabled = false;
      if (contBtn) {
        const pe = window.getComputedStyle(contBtn).pointerEvents;
        continueEnabled =
          !contBtn.disabled &&
          contBtn.getAttribute("aria-disabled") !== "true" &&
          pe !== "none";
      }

      return {
        yearOk,
        detectedYear,
        hasPwdInput,
        pwdLength,
        pwdOk,
        hasContinueBtn: Boolean(contBtn),
        continueEnabled,
        allReady: yearOk && pwdOk && continueEnabled,
      };
    });

    const combined = {
      yearOk: false,
      detectedYear: null,
      hasPwdInput: false,
      pwdLength: 0,
      pwdOk: false,
      hasContinueBtn: false,
      continueEnabled: false,
      allReady: false,
    };
    if (Array.isArray(res)) {
      for (const r of res) {
        if (!r || !r.result) continue;
        const s = r.result;
        if (s.detectedYear !== null) combined.detectedYear = s.detectedYear;
        if (s.yearOk) combined.yearOk = true;
        if (s.hasPwdInput) {
          combined.hasPwdInput = true;
          combined.pwdLength = Math.max(combined.pwdLength, s.pwdLength || 0);
        }
        if (s.pwdOk) combined.pwdOk = true;
        if (s.hasContinueBtn) combined.hasContinueBtn = true;
        if (s.continueEnabled) combined.continueEnabled = true;
      }
      combined.allReady = combined.yearOk && combined.pwdOk && combined.continueEnabled;
    }
    return combined;
  } catch {
    return {
      yearOk: false,
      detectedYear: null,
      hasPwdInput: false,
      pwdLength: 0,
      pwdOk: false,
      hasContinueBtn: false,
      continueEnabled: false,
      allReady: false,
    };
  }
}

async function clickElement(tabId, selectorOrText, waitForEnabledMs = 3500) {
  const targets = Array.isArray(selectorOrText) ? selectorOrText : [selectorOrText];
  const enabledDeadline = Date.now() + waitForEnabledMs;
  let lastOutcome = null;

  const clickRunner = (targetList) => {
    function findByText(root, tag, text) {
      return [...root.querySelectorAll(tag)].find((el) =>
        el.textContent.trim().includes(text)
      );
    }

    const queryDeep = (sel) => {
      const out = [];
      const visit = (root) => {
        if (!root || typeof root.querySelectorAll !== "function") return;
        try {
          out.push(...Array.from(root.querySelectorAll(sel)));
        } catch {
          return;
        }
        const all = root.querySelectorAll("*");
        for (let i = 0; i < all.length; i++) {
          if (all[i] && all[i].shadowRoot) {
            visit(all[i].shadowRoot);
          }
        }
      };
      visit(document);
      return out;
    };

    const getEffectiveRect = (node) => {
      const rect = node.getBoundingClientRect();
      if (rect && rect.width >= 2 && rect.height >= 2) return rect;
      const style = window.getComputedStyle(node);
      if (style.display === "contents" && node.children) {
        for (const child of Array.from(node.children)) {
          const cRect = getEffectiveRect(child);
          if (cRect && cRect.width >= 2 && cRect.height >= 2) return cRect;
        }
      }
      return rect;
    };

    const isVisible = (node) => {
      if (!node) return false;
      if (node.id === "meta-ai-auto-task-overlay-host") return false;
      if (node.closest && node.closest("#meta-ai-auto-task-overlay-host")) return false;
      if (node.closest && node.closest('[aria-hidden="true"], [inert]')) return false;
      const selfStyle = window.getComputedStyle(node);
      if (selfStyle.display !== "contents" && typeof node.checkVisibility === "function") {
        try {
          if (!node.checkVisibility({ checkVisibilityCSS: true })) {
            return false;
          }
        } catch {}
      }
      let cur = node;
      while (cur && cur.nodeType === 1) {
        const style = window.getComputedStyle(cur);
        if (
          style.display === "none" ||
          style.visibility === "hidden" ||
          style.visibility === "collapse" ||
          style.opacity === "0"
        ) {
          return false;
        }
        if (
          cur !== node &&
          (style.overflow === "hidden" ||
            style.overflow === "clip" ||
            style.overflowX === "hidden" ||
            style.overflowY === "hidden")
        ) {
          const pr = cur.getBoundingClientRect();
          if (pr && (pr.width < 2 || pr.height < 2)) {
            return false;
          }
        }
        cur = cur.parentElement;
      }
      const rect = getEffectiveRect(node);
      if (!rect || rect.width < 2 || rect.height < 2) return false;
      const vw = window.innerWidth || 1280;
      if (rect.right <= 2 || rect.left >= vw - 2) return false;
      return true;
    };

    const isEnabled = (node) =>
      !node.disabled && node.getAttribute("aria-disabled") !== "true";

    const isInViewport = (node) => {
      const rect = getEffectiveRect(node);
      return (
        rect.bottom > 0 &&
        rect.right > 0 &&
        rect.top < (window.innerHeight || 9999) &&
        rect.left < (window.innerWidth || 9999)
      );
    };

    const isUnoccluded = (node) => {
      if (typeof document.elementFromPoint !== "function") return true;
      const rect = getEffectiveRect(node);
      const cx = Math.min(Math.max(rect.left + rect.width / 2, 1), (window.innerWidth || 1280) - 1);
      const cy = Math.min(Math.max(rect.top + rect.height / 2, 1), (window.innerHeight || 800) - 1);
      const overlayHost = document.getElementById("meta-ai-auto-task-overlay-host");
      const prevDisplay = overlayHost ? overlayHost.style.display : "";
      try {
        if (overlayHost) overlayHost.style.display = "none";
        const hit = document.elementFromPoint(cx, cy);
        if (!hit) return true;
        return hit === node || node.contains(hit) || hit.contains(node);
      } finally {
        if (overlayHost) overlayHost.style.display = prevDisplay;
      }
    };

    const getLabel = (node) =>
      (
        node.innerText ||
        node.textContent ||
        node.value ||
        node.getAttribute("aria-label") ||
        ""
      )
        .replace(/\s+/g, " ")
        .trim()
        .toLowerCase();

    const pickBest = (candidates, exactTextNeedle = null) => {
      if (!candidates || candidates.length === 0) return null;
      const scored = candidates.map((node) => {
        let score = 0;
        if (exactTextNeedle && getLabel(node) === exactTextNeedle) score += 100;
        if (isInViewport(node)) score += 50;
        if (isUnoccluded(node)) score += 40;
        const tag = (node.tagName || "").toUpperCase();
        if (
          tag === "BUTTON" ||
          tag === "A" ||
          node.getAttribute("role") === "button" ||
          node.getAttribute("role") === "link"
        ) {
          score += 20;
        }
        return { node, score };
      });
      scored.sort((a, b) => b.score - a.score);
      return scored[0].node;
    };

    const interactiveTagQuery =
      'a, button, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [aria-haspopup], input[type="button"], input[type="submit"], [tabindex="0"]';

    let el = null;

    for (const target of targetList) {
      if (!target) continue;

      try {
        const matchedBySelector = queryDeep(target).filter(
          (node) => isVisible(node) && isEnabled(node)
        );
        const bestSel = pickBest(matchedBySelector, null);
        if (bestSel) {
          el = bestSel;
          break;
        }
      } catch {}

      const rawText = String(target).trim();
      const needle = rawText.replace(/\s+/g, " ").toLowerCase();
      if (!needle) continue;

      const interactiveCandidates = queryDeep(interactiveTagQuery).filter(
        (node) => isVisible(node) && isEnabled(node)
      );

      const exactInteractive = interactiveCandidates.filter(
        (node) => getLabel(node) === needle
      );
      if (exactInteractive.length > 0) {
        el = pickBest(exactInteractive, needle);
        break;
      }

      const partialInteractive = interactiveCandidates.filter((node) =>
        getLabel(node).includes(needle)
      );
      if (partialInteractive.length > 0) {
        el = pickBest(partialInteractive, needle);
        break;
      }

      const helperHit = findByText(document, interactiveTagQuery, rawText);
      if (helperHit && isVisible(helperHit) && isEnabled(helperHit)) {
        el = helperHit;
        break;
      }

      const fallbackTagQuery = "span, div, label, p";
      const fallbackCandidates = queryDeep(fallbackTagQuery).filter((node) => {
        if (!isVisible(node)) return false;
        const parentBtn = node.closest && node.closest(interactiveTagQuery);
        return !parentBtn || isEnabled(parentBtn);
      });

      const exactFallback = fallbackCandidates.filter((node) => getLabel(node) === needle);
      const partialFallback = fallbackCandidates.filter((node) =>
        getLabel(node).includes(needle)
      );
      const pool = exactFallback.length > 0 ? exactFallback : partialFallback;
      const bestMatch = pool.length > 0 ? pool[pool.length - 1] : null;

      if (bestMatch) {
        el = bestMatch.closest(interactiveTagQuery) || bestMatch;
        break;
      }
    }

    if (!el) {
      return {
        ok: false,
        error: `Visible clickable element not found: ${targetList.join(" | ")}`,
      };
    }

    const clickable = el.closest(interactiveTagQuery) || el;
    const anchorEl =
      clickable.tagName === "A" ? clickable : clickable.closest && clickable.closest("a");
    if (anchorEl && anchorEl.getAttribute("target") === "_blank") {
      try {
        anchorEl.setAttribute("target", "_self");
      } catch {}
    }

    if (typeof clickable.scrollIntoView === "function") {
      clickable.scrollIntoView({ block: "center", inline: "center", behavior: "instant" });
    }
    if (typeof clickable.focus === "function") {
      clickable.focus();
    }

    const rect = getEffectiveRect(clickable);
    const jitterX = (Math.random() - 0.5) * Math.min(6, Math.max(0, rect.width * 0.25));
    const jitterY = (Math.random() - 0.5) * Math.min(4, Math.max(0, rect.height * 0.25));
    const cx = rect.left + rect.width / 2 + jitterX;
    const cy = rect.top + rect.height / 2 + jitterY;

    const overlayHost = document.getElementById("meta-ai-auto-task-overlay-host");
    const prevOverlayDisplay = overlayHost ? overlayHost.style.display : "";

    try {
      if (overlayHost) overlayHost.style.display = "none";

      let dispatchTarget = clickable;
      if (typeof document.elementFromPoint === "function") {
        const hit = document.elementFromPoint(cx, cy);
        if (hit && (clickable.contains(hit) || hit === clickable)) {
          dispatchTarget = hit;
        }
      }

      const baseInit = {
        bubbles: true,
        cancelable: true,
        composed: true,
        view: window,
        clientX: cx,
        clientY: cy,
        button: 0,
        detail: 1,
        which: 1,
      };

      try {
        dispatchTarget.dispatchEvent(
          new PointerEvent("pointerover", {
            ...baseInit,
            pointerId: 1,
            pointerType: "mouse",
            isPrimary: true,
          })
        );
      } catch {}
      dispatchTarget.dispatchEvent(new MouseEvent("mouseover", baseInit));

      try {
        dispatchTarget.dispatchEvent(
          new PointerEvent("pointerdown", {
            ...baseInit,
            buttons: 1,
            pointerId: 1,
            pointerType: "mouse",
            isPrimary: true,
          })
        );
      } catch {}
      dispatchTarget.dispatchEvent(new MouseEvent("mousedown", { ...baseInit, buttons: 1 }));

      try {
        dispatchTarget.dispatchEvent(
          new PointerEvent("pointerup", {
            ...baseInit,
            buttons: 0,
            pointerId: 1,
            pointerType: "mouse",
            isPrimary: true,
          })
        );
      } catch {}
      dispatchTarget.dispatchEvent(new MouseEvent("mouseup", { ...baseInit, buttons: 0 }));

      clickable.click();
    } finally {
      if (overlayHost) overlayHost.style.display = prevOverlayDisplay;
    }

    return {
      ok: true,
      tag: clickable.tagName,
      text: (clickable.innerText || clickable.textContent || "").trim().slice(0, 60),
      href:
        (anchorEl && (anchorEl.href || anchorEl.getAttribute("href"))) ||
        clickable.href ||
        clickable.getAttribute("href") ||
        "",
    };
  };

  const runClickInFrame = async (frameId) => {
    const frameTarget = buildFrameTarget(tabId, frameId);
    let results = null;
    try {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func: clickRunner,
          args: [targets],
        }),
        2500,
        null
      );
    } catch {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func: clickRunner,
          args: [targets],
        }),
        2500,
        null
      );
    }
    return (results && results[0] && results[0].result) || null;
  };

  const probeSubframes = async () => {
    try {
      const res = await withTimeout(
        chrome.scripting.executeScript({
          target: { tabId, allFrames: true },
          func: clickRunner,
          args: [targets],
        }),
        1100,
        []
      );
      if (Array.isArray(res)) {
        const hit = res.find((r) => r && r.result && r.result.ok);
        if (hit) return hit.result;
      }
    } catch {}
    return null;
  };

  while (true) {
    if (isRunAborted()) throw new Error("Aborted");
    try {
      const topOutcome = await runClickInFrame(0);
      if (topOutcome && topOutcome.ok) {
        return topOutcome;
      }
      lastOutcome = topOutcome;

      const subOutcome = await probeSubframes();
      if (subOutcome && subOutcome.ok) {
        return subOutcome;
      }
    } catch (err) {
      lastOutcome = { ok: false, error: err && err.message ? err.message : String(err) };
    }

    if (Date.now() >= enabledDeadline) {
      break;
    }
    if (!(await interruptibleDelay(140))) {
      throw new Error("Aborted");
    }
  }

  throw new Error(
    (lastOutcome && lastOutcome.error) || `Failed to click element: ${targets.join(" | ")}`
  );
}

async function fillInputNearLabel(tabId, labelText, fallbackSelector, value, options = {}) {
  const targetVal = String(value ?? "");
  const verifyDelayMs = Number.isFinite(options.verifyDelayMs) ? options.verifyDelayMs : 450;
  const maxFillAttempts = Number.isFinite(options.maxFillAttempts) ? options.maxFillAttempts : 4;
  const matchDigitsOnly = Boolean(options && options.matchDigitsOnly);
  const targetDigits = matchDigitsOnly ? targetVal.replace(/\D/g, "") : "";

  const attemptNearFill = async () => {
    const probeResults = await executeInAllFrames(
      tabId,
      (fallbackSel) => {
        const inputs = document.querySelectorAll(
          `${fallbackSel || "input"}, input:not([type="hidden"]):not([type="password"])`
        );
        return inputs.length > 0;
      },
      [fallbackSelector]
    );

    let targetFrameId = 0;
    if (Array.isArray(probeResults)) {
      const found = probeResults.find((r) => r && r.result === true);
      if (found && typeof found.frameId === "number") {
        targetFrameId = found.frameId;
      }
    }

    const nearRunner = (labelNeedle, fallbackSel, val) => {
      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const style = window.getComputedStyle(cur);
          if (
            style.display === "none" ||
            style.visibility === "hidden" ||
            style.visibility === "collapse" ||
            style.opacity === "0"
          ) {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const needle = String(labelNeedle || "")
        .replace(/\s+/g, " ")
        .trim()
        .toLowerCase();

      let targetInput = null;

      if (fallbackSel) {
        const explicitMatches = queryDeep(fallbackSel).filter(
          (inp) => isVisible(inp) && !inp.disabled && !inp.readOnly
        );
        if (explicitMatches.length > 0) {
          targetInput = explicitMatches[0];
        }
      }

      if (!targetInput && needle) {
        const textNodes = queryDeep("label, span, p, div, h1, h2, h3, h4").filter(
          (node) => {
            if (!isVisible(node)) return false;
            const text = (node.innerText || node.textContent || "")
              .replace(/\s+/g, " ")
              .trim()
              .toLowerCase();
            return text.includes(needle);
          }
        );

        for (const labelEl of textNodes) {
          if (labelEl.tagName === "LABEL" && labelEl.htmlFor) {
            const byFor = document.getElementById(labelEl.htmlFor);
            if (byFor && isVisible(byFor) && !byFor.disabled) {
              targetInput = byFor;
              break;
            }
          }

          const innerInput = labelEl.querySelector(
            'input:not([type="hidden"]):not([type="password"])'
          );
          if (innerInput && isVisible(innerInput) && !innerInput.disabled) {
            targetInput = innerInput;
            break;
          }

          const parentInput = labelEl.parentElement?.querySelector(
            'input:not([type="hidden"]):not([type="password"])'
          );
          if (parentInput && isVisible(parentInput) && !parentInput.disabled) {
            targetInput = parentInput;
            break;
          }

          const allInputs = queryDeep(
            'input:not([type="hidden"]):not([type="password"])'
          ).filter((inp) => isVisible(inp) && !inp.disabled);
          const labelRect = labelEl.getBoundingClientRect();
          const belowInput = allInputs.find(
            (inp) => inp.getBoundingClientRect().top >= labelRect.top - 4
          );
          if (belowInput) {
            targetInput = belowInput;
            break;
          }
        }
      }

      if (!targetInput && fallbackSel) {
        const fallbackMatches = queryDeep(fallbackSel);
        targetInput =
          fallbackMatches.find((inp) => isVisible(inp) && !inp.disabled) ||
          fallbackMatches[0] ||
          null;
      }

      if (!targetInput) {
        return { ok: false, error: `Input near "${labelNeedle}" not found` };
      }

      if (typeof targetInput.scrollIntoView === "function") {
        targetInput.scrollIntoView({ block: "center", behavior: "instant" });
      }
      targetInput.focus();
      if (typeof targetInput.click === "function") {
        try {
          targetInput.click();
        } catch {}
      }
      const setter = Object.getOwnPropertyDescriptor(
        window.HTMLInputElement.prototype,
        "value"
      )?.set;

      const resetTracker = (node) => {
        try {
          if (node._valueTracker && typeof node._valueTracker.setValue === "function") {
            node._valueTracker.setValue("__reset__");
          }
        } catch {}
      };

      if (targetInput.value) {
        resetTracker(targetInput);
        if (setter) {
          setter.call(targetInput, "");
        } else {
          targetInput.value = "";
        }
        targetInput.dispatchEvent(new Event("input", { bubbles: true }));
      }

      resetTracker(targetInput);
      if (setter) {
        setter.call(targetInput, val);
      } else {
        targetInput.value = val;
      }

      try {
        if (typeof InputEvent === "function") {
          targetInput.dispatchEvent(
            new InputEvent("beforeinput", {
              bubbles: true,
              cancelable: true,
              composed: true,
              inputType: "insertText",
              data: val,
            })
          );
          targetInput.dispatchEvent(
            new InputEvent("input", {
              bubbles: true,
              cancelable: true,
              composed: true,
              inputType: "insertText",
              data: val,
            })
          );
        } else {
          targetInput.dispatchEvent(new Event("input", { bubbles: true }));
        }
      } catch {
        targetInput.dispatchEvent(new Event("input", { bubbles: true }));
      }
      targetInput.dispatchEvent(new Event("change", { bubbles: true }));
      return { ok: true, value: targetInput.value };
    };

    let results = null;
    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    try {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func: nearRunner,
          args: [labelText, fallbackSelector, targetVal],
        }),
        4000,
        null
      );
    } catch {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func: nearRunner,
          args: [labelText, fallbackSelector, targetVal],
        }),
        4000,
        null
      );
    }

    const outcome = results && results[0] && results[0].result;
    if (!outcome || !outcome.ok) {
      throw new Error(
        (outcome && outcome.error) || `Failed to fill input near "${labelText}"`
      );
    }
    return outcome;
  };

  const checkSelector =
    fallbackSelector || 'input:not([type="hidden"]):not([type="password"])';
  let lastError = null;

  for (let attempt = 0; attempt < maxFillAttempts; attempt++) {
    if (isRunAborted()) throw new Error("Aborted");
    try {
      await attemptNearFill();
      if (verifyDelayMs > 0) {
        await interruptibleDelay(verifyDelayMs);
      }
      const values = await readInputValues(tabId, checkSelector);
      const anyValues =
        values.length > 0
          ? values
          : await readInputValues(tabId, 'input:not([type="hidden"]):not([type="password"])');
      if (
        anyValues.some((v) => v.trim() === targetVal.trim()) ||
        (matchDigitsOnly &&
          targetDigits.length >= 6 &&
          anyValues.some((v) => {
            const digits = String(v).replace(/\D/g, "");
            return digits === targetDigits || digits.endsWith(targetDigits);
          }))
      ) {
        return true;
      }
      lastError = new Error(
        `Input near "${labelText}" was cleared after settle (got: ${JSON.stringify(anyValues)})`
      );
    } catch (err) {
      lastError = err;
    }

    if (attempt < maxFillAttempts - 1) {
      await interruptibleDelay(350);
    }
  }

  throw lastError || new Error(`Failed to verify input near "${labelText}"`);
}

async function focusAndFillContactEmailInput(tabId, email, labelHints = []) {
  const hints = Array.isArray(labelHints) && labelHints.length > 0
    ? labelHints
    : ["Mobile number or email", "Mobile number or email address", "email"];

  const probe = await executeInAllFrames(
    tabId,
    (hintList) => {
      const queryDeep = (s) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(s)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };
      const inputs = queryDeep(
        'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]), textarea, [role="textbox"], [contenteditable="true"]'
      );
      if (inputs.length > 0) return 2;
      const bodyLower = ((document.body && document.body.innerText) || "").toLowerCase();
      if (hintList.some((h) => bodyLower.includes(String(h || "").toLowerCase()))) return 1;
      return 0;
    },
    [hints]
  );

  let targetFrameId = 0;
  if (Array.isArray(probe)) {
    const best =
      probe.find((r) => r && r.result === 2) ||
      probe.find((r) => r && r.result === 1);
    if (best && typeof best.frameId === "number") {
      targetFrameId = best.frameId;
    }
  }

  const runner = (targetEmail, hintList) => {
    const queryDeep = (s) => {
      const out = [];
      const visit = (root) => {
        if (!root || typeof root.querySelectorAll !== "function") return;
        try {
          out.push(...Array.from(root.querySelectorAll(s)));
        } catch {
          return;
        }
        const all = root.querySelectorAll("*");
        for (let i = 0; i < all.length; i++) {
          if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
        }
      };
      visit(document);
      return out;
    };

    const isContainerDisplayed = (node) => {
      let cur = node;
      while (cur && cur.nodeType === 1) {
        const st = window.getComputedStyle(cur);
        if (st.display === "none" || st.visibility === "hidden" || st.visibility === "collapse") {
          return false;
        }
        cur = cur.parentElement;
      }
      return true;
    };

    const hasBoxArea = (node) => {
      let cur = node;
      for (let i = 0; i < 4 && cur; i++) {
        const r = cur.getBoundingClientRect();
        if (r && r.width >= 20 && r.height >= 16) return true;
        cur = cur.parentElement;
      }
      return false;
    };

    const loweredHints = hintList.map((h) => String(h || "").toLowerCase()).filter(Boolean);
    const labelCandidates = queryDeep("label, span, p, div").filter((el) => {
      if (!isContainerDisplayed(el) || !hasBoxArea(el)) return false;
      const t = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      return t.length > 0 && t.length <= 80 && loweredHints.some((h) => t.includes(h));
    });

    // Click visible label/box first to activate any floating-label / lazy-mounted input
    for (const lbl of labelCandidates) {
      const r = lbl.getBoundingClientRect();
      if (r && r.width >= 20 && r.height >= 12) {
        try {
          lbl.scrollIntoView({ block: "center", behavior: "instant" });
          lbl.click();
        } catch {}
        break;
      }
    }

    const candidates = queryDeep(
      'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]), textarea, [role="textbox"], [contenteditable="true"]'
    ).filter((n) => !n.disabled && !n.readOnly && isContainerDisplayed(n) && hasBoxArea(n));

    const scoreCandidate = (n) => {
      let s = 0;
      const attrs = [
        n.getAttribute("placeholder"),
        n.getAttribute("aria-label"),
        n.getAttribute("name"),
        n.getAttribute("id"),
        n.getAttribute("autocomplete"),
        n.getAttribute("inputmode"),
        n.getAttribute("type"),
      ]
        .filter(Boolean)
        .join(" ")
        .toLowerCase();
      if (attrs.includes("mobile number or email")) s += 100;
      if (attrs.includes("email")) s += 60;
      if (attrs.includes("mobile") || attrs.includes("contact")) s += 40;
      if (attrs.includes("code") || attrs.includes("otp")) s -= 200;
      const st = window.getComputedStyle(n);
      if (st.opacity !== "0") s += 15;
      const r = n.getBoundingClientRect();
      if (r.width >= 100 && r.height >= 24) s += 20;
      if (n.closest && n.closest("form")) s += 25;
      return s;
    };

    candidates.sort((a, b) => scoreCandidate(b) - scoreCandidate(a));

    let el = candidates[0] || null;
    if (!el && document.activeElement && /^(INPUT|TEXTAREA)$/i.test(document.activeElement.tagName)) {
      el = document.activeElement;
    }
    if (!el) {
      return { ok: false, error: "No contact email input found in DOM" };
    }

    try {
      el.scrollIntoView({ block: "center", behavior: "instant" });
    } catch {}
    try {
      el.click();
    } catch {}
    el.focus();

    if (el.isContentEditable) {
      el.textContent = targetEmail;
      el.dispatchEvent(new Event("input", { bubbles: true }));
      el.dispatchEvent(new Event("change", { bubbles: true }));
      return { ok: true, value: el.textContent || "" };
    }

    const proto =
      el instanceof window.HTMLTextAreaElement
        ? window.HTMLTextAreaElement.prototype
        : window.HTMLInputElement.prototype;
    const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;

    const resetTracker = (node) => {
      try {
        if (node._valueTracker && typeof node._valueTracker.setValue === "function") {
          node._valueTracker.setValue("__reset__");
        }
      } catch {}
    };

    if (el.value) {
      resetTracker(el);
      if (setter) setter.call(el, "");
      else el.value = "";
      el.dispatchEvent(new Event("input", { bubbles: true }));
    }

    let execDone = false;
    if (typeof document.execCommand === "function") {
      try {
        el.focus();
        document.execCommand("selectAll", false, null);
        document.execCommand("insertText", false, targetEmail);
        execDone = String(el.value || "").trim() === String(targetEmail).trim();
      } catch {}
    }

    if (!execDone) {
      resetTracker(el);
      if (setter) setter.call(el, targetEmail);
      else el.value = targetEmail;
      try {
        el.dispatchEvent(
          new InputEvent("input", {
            bubbles: true,
            cancelable: true,
            composed: true,
            inputType: "insertText",
            data: targetEmail,
          })
        );
      } catch {
        el.dispatchEvent(new Event("input", { bubbles: true }));
      }
    }
    el.dispatchEvent(new Event("change", { bubbles: true }));

    return { ok: true, value: String(el.value || "") };
  };

  const frameTarget = buildFrameTarget(tabId, targetFrameId);
  let results = null;
  try {
    results = await withTimeout(
      chrome.scripting.executeScript({
        target: frameTarget,
        world: "MAIN",
        func: runner,
        args: [email, hints],
      }),
      4000,
      null
    );
  } catch {
    results = await withTimeout(
      chrome.scripting.executeScript({
        target: frameTarget,
        func: runner,
        args: [email, hints],
      }),
      4000,
      null
    );
  }

  const outcome = results && results[0] && results[0].result;
  if (!outcome || !outcome.ok) {
    throw new Error((outcome && outcome.error) || "Resilient contact email fill failed");
  }
  return outcome.value;
}

async function fillOtpCode(tabId, code, options = {}) {
  const cleanCode = String(code || "").trim();
  const verifyDelayMs = Number.isFinite(options.verifyDelayMs) ? options.verifyDelayMs : 400;
  const maxFillAttempts = Number.isFinite(options.maxFillAttempts) ? options.maxFillAttempts : 3;

  const attemptOtpFill = async () => {
    const probeResults = await executeInAllFrames(tabId, () => {
      const inputs = document.querySelectorAll(
        'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"])'
      );
      return inputs.length > 0;
    });

    let targetFrameId = 0;
    if (Array.isArray(probeResults)) {
      const found = probeResults.find((r) => r && r.result === true);
      if (found && typeof found.frameId === "number") {
        targetFrameId = found.frameId;
      }
    }

    const otpRunner = (otp) => {
      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const style = window.getComputedStyle(cur);
          if (
            style.display === "none" ||
            style.visibility === "hidden" ||
            style.visibility === "collapse" ||
            style.opacity === "0"
          ) {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const setVal = (el, val) => {
        el.focus();
        const setter = Object.getOwnPropertyDescriptor(
          window.HTMLInputElement.prototype,
          "value"
        )?.set;
        const resetTracker = (node) => {
          try {
            if (node._valueTracker && typeof node._valueTracker.setValue === "function") {
              node._valueTracker.setValue("__reset__");
            }
          } catch {}
        };
        resetTracker(el);
        if (setter) {
          setter.call(el, "");
          el.dispatchEvent(new Event("input", { bubbles: true }));
          resetTracker(el);
          setter.call(el, val);
        } else {
          el.value = val;
        }
        try {
          if (typeof InputEvent === "function") {
            el.dispatchEvent(
              new InputEvent("input", {
                bubbles: true,
                cancelable: true,
                composed: true,
                inputType: "insertText",
                data: val,
              })
            );
          } else {
            el.dispatchEvent(new Event("input", { bubbles: true }));
          }
        } catch {
          el.dispatchEvent(new Event("input", { bubbles: true }));
        }
        el.dispatchEvent(new Event("change", { bubbles: true }));
        try {
          el.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: val.slice(-1) || "0" }));
        } catch {}
      };

      const allInputs = queryDeep(
        'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"])'
      ).filter((el) => isVisible(el) && !el.disabled && !el.readOnly);

      const singleCharInputs = allInputs.filter(
        (el) => el.maxLength === 1 || el.getAttribute("maxlength") === "1"
      );

      if (singleCharInputs.length >= otp.length) {
        for (let i = 0; i < otp.length; i++) {
          setVal(singleCharInputs[i], otp[i]);
        }
        return { ok: true, mode: "multi" };
      }

      if (allInputs.length >= otp.length && allInputs.length <= 8) {
        for (let i = 0; i < otp.length; i++) {
          setVal(allInputs[i], otp[i]);
        }
        return { ok: true, mode: "multi-fallback" };
      }

      const singleInput =
        allInputs.find((el) => {
          const meta = [
            el.name,
            el.id,
            el.placeholder,
            el.getAttribute("aria-label"),
            el.getAttribute("autocomplete"),
            el.getAttribute("inputmode"),
          ]
            .filter(Boolean)
            .join(" ")
            .toLowerCase();
          return (
            meta.includes("code") ||
            meta.includes("otp") ||
            meta.includes("one-time-code") ||
            meta.includes("numeric")
          );
        }) || allInputs[0];

      if (!singleInput) {
        return { ok: false, error: "Verification code input field not found" };
      }

      setVal(singleInput, otp);
      return { ok: true, mode: "single" };
    };

    let results = null;
    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    try {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func: otpRunner,
          args: [cleanCode],
        }),
        4000,
        null
      );
    } catch {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func: otpRunner,
          args: [cleanCode],
        }),
        4000,
        null
      );
    }

    const outcome = results && results[0] && results[0].result;
    if (!outcome || !outcome.ok) {
      throw new Error((outcome && outcome.error) || "Failed to fill OTP code");
    }
    return outcome;
  };

  const inspectOtpAfterFill = async () => {
    try {
      const res = await executeInAllFrames(tabId, () => {
        const queryDeep = (sel) => {
          const out = [];
          const visit = (root) => {
            if (!root || typeof root.querySelectorAll !== "function") return;
            try {
              out.push(...Array.from(root.querySelectorAll(sel)));
            } catch {
              return;
            }
            const all = root.querySelectorAll("*");
            for (let i = 0; i < all.length; i++) {
              if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
            }
          };
          visit(document);
          return out;
        };
        const isVisible = (node) => {
          if (!node) return false;
          if (node.closest && node.closest('[aria-hidden="true"]')) return false;
          let cur = node;
          while (cur && cur.nodeType === 1) {
            const style = window.getComputedStyle(cur);
            if (
              style.display === "none" ||
              style.visibility === "hidden" ||
              style.visibility === "collapse" ||
              style.opacity === "0"
            ) {
              return false;
            }
            cur = cur.parentElement;
          }
          const rect = node.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0;
        };

        const inputs = queryDeep(
          'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"])'
        ).filter(isVisible);

        const allValues = inputs.map((n) => String(n.value ?? ""));
        const enabledInputs = inputs.filter((n) => !n.disabled && !n.readOnly);
        const disabledCount = inputs.filter((n) => n.disabled).length;
        const hasLoading =
          disabledCount > 0 ||
          document.readyState !== "complete" ||
          queryDeep('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"]').some(
            isVisible
          );
        const bodyText = ((document.body && document.body.innerText) || "").toLowerCase();
        const url = window.location.href || "";
        const transitioned =
          url.includes("/access") ||
          bodyText.includes("join the waiting list") ||
          bodyText.includes("join the waitlist") ||
          bodyText.includes("isn't available in your country");

        return {
          allValues,
          enabledCount: enabledInputs.length,
          totalCount: inputs.length,
          hasLoading,
          transitioned,
        };
      });

      const merged = {
        allValues: [],
        enabledCount: 0,
        totalCount: 0,
        hasLoading: false,
        transitioned: false,
      };
      if (Array.isArray(res)) {
        for (const r of res) {
          if (!r || !r.result) continue;
          merged.allValues.push(...(r.result.allValues || []));
          merged.enabledCount += r.result.enabledCount || 0;
          merged.totalCount += r.result.totalCount || 0;
          if (r.result.hasLoading) merged.hasLoading = true;
          if (r.result.transitioned) merged.transitioned = true;
        }
      }
      return merged;
    } catch {
      return {
        allValues: [],
        enabledCount: 0,
        totalCount: 0,
        hasLoading: true,
        transitioned: false,
      };
    }
  };

  let lastError = null;
  for (let attempt = 0; attempt < maxFillAttempts; attempt++) {
    if (isRunAborted()) throw new Error("Aborted");
    try {
      await attemptOtpFill();
      if (verifyDelayMs > 0) {
        await interruptibleDelay(verifyDelayMs);
      }
      const state = await inspectOtpAfterFill();
      const joined = state.allValues.join("");
      if (state.allValues.some((v) => v.trim() === cleanCode) || joined.includes(cleanCode)) {
        return true;
      }
      if (state.transitioned || state.hasLoading || state.enabledCount === 0) {
        return true;
      }
      lastError = new Error(
        `OTP code did not stick after settle (got: ${JSON.stringify(state.allValues)})`
      );
    } catch (err) {
      lastError = err;
    }

    if (attempt < maxFillAttempts - 1) {
      await interruptibleDelay(300);
    }
  }

  throw lastError || new Error("Failed to verify OTP code input");
}

async function fillDetailsNameAndReadUsername(tabId, nameValue, options = {}) {
  const targetName = String(nameValue ?? "").trim();
  const verifyDelayMs = Number.isFinite(options.verifyDelayMs) ? options.verifyDelayMs : 450;
  const maxFillAttempts = Number.isFinite(options.maxFillAttempts) ? options.maxFillAttempts : 3;

  const attemptFillOnce = async () => {
    const probeResults = await executeInAllFrames(tabId, () => {
      const inputs = document.querySelectorAll(
        'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"])'
      );
      return inputs.length > 0;
    });

    let targetFrameId = 0;
    if (Array.isArray(probeResults)) {
      const found =
        probeResults.find((r) => r && r.result === true && r.frameId === 0) ||
        probeResults.find((r) => r && r.result === true);
      if (found && typeof found.frameId === "number") {
        targetFrameId = found.frameId;
      }
    }

    const runner = (val) => {
      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const style = window.getComputedStyle(cur);
          if (
            style.display === "none" ||
            style.visibility === "hidden" ||
            style.visibility === "collapse" ||
            style.opacity === "0"
          ) {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const getMeta = (inp) => {
        const parts = [
          inp.name,
          inp.id,
          inp.placeholder,
          inp.getAttribute("aria-label"),
          inp.getAttribute("autocomplete"),
        ];
        if (inp.labels && inp.labels.length > 0) {
          for (const lbl of Array.from(inp.labels)) {
            parts.push(lbl.innerText || lbl.textContent || "");
          }
        }
        let box = inp.parentElement;
        for (let depth = 0; depth < 3 && box; depth++) {
          const txt = (box.innerText || box.textContent || "").trim();
          if (txt && txt.length < 80) {
            parts.push(txt);
            break;
          }
          box = box.parentElement;
        }
        return parts.filter(Boolean).join(" ").replace(/\s+/g, " ").toLowerCase();
      };

      const visibleInputs = queryDeep(
        'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"])'
      ).filter(isVisible);

      visibleInputs.sort(
        (a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top
      );

      let usernameInput =
        visibleInputs.find((inp) => getMeta(inp).includes("username")) || null;

      if (!usernameInput && visibleInputs.length >= 2 && (visibleInputs[0].value || "").trim()) {
        usernameInput = visibleInputs[0];
      }

      const detectedUsername = usernameInput ? String(usernameInput.value || "").trim() : "";

      let nameInput =
        visibleInputs.find((inp) => {
          if (inp === usernameInput || inp.disabled || inp.readOnly) return false;
          const m = getMeta(inp);
          return (
            m.includes("name (optional)") ||
            m.includes("full name") ||
            inp.getAttribute("autocomplete") === "name" ||
            (m.includes("name") && !m.includes("username"))
          );
        }) || null;

      if (!nameInput && usernameInput) {
        const uTop = usernameInput.getBoundingClientRect().top;
        nameInput =
          visibleInputs.find(
            (inp) =>
              inp !== usernameInput &&
              !inp.disabled &&
              !inp.readOnly &&
              inp.getBoundingClientRect().top >= uTop - 4
          ) || null;
      }

      if (!nameInput && !usernameInput && visibleInputs.length > 0) {
        nameInput =
          visibleInputs.find(
            (inp) => !inp.disabled && !inp.readOnly && !(inp.value || "").trim()
          ) || null;
      }

      if (!nameInput) {
        return {
          ok: true,
          hasNameField: false,
          username: detectedUsername,
          filledName: "",
        };
      }

      if (typeof nameInput.scrollIntoView === "function") {
        nameInput.scrollIntoView({ block: "center", behavior: "instant" });
      }
      nameInput.focus();
      if (typeof nameInput.click === "function") {
        try {
          nameInput.click();
        } catch {}
      }

      const setter = Object.getOwnPropertyDescriptor(
        window.HTMLInputElement.prototype,
        "value"
      )?.set;
      const resetTracker = (node) => {
        try {
          if (node._valueTracker && typeof node._valueTracker.setValue === "function") {
            node._valueTracker.setValue("__reset__");
          }
        } catch {}
      };

      if (nameInput.value) {
        resetTracker(nameInput);
        if (setter) setter.call(nameInput, "");
        else nameInput.value = "";
        nameInput.dispatchEvent(new Event("input", { bubbles: true }));
      }

      resetTracker(nameInput);
      if (setter) setter.call(nameInput, val);
      else nameInput.value = val;

      try {
        if (typeof InputEvent === "function") {
          nameInput.dispatchEvent(
            new InputEvent("beforeinput", {
              bubbles: true,
              cancelable: true,
              composed: true,
              inputType: "insertText",
              data: val,
            })
          );
          nameInput.dispatchEvent(
            new InputEvent("input", {
              bubbles: true,
              cancelable: true,
              composed: true,
              inputType: "insertText",
              data: val,
            })
          );
        } else {
          nameInput.dispatchEvent(new Event("input", { bubbles: true }));
        }
      } catch {
        nameInput.dispatchEvent(new Event("input", { bubbles: true }));
      }
      nameInput.dispatchEvent(new Event("change", { bubbles: true }));

      return {
        ok: true,
        hasNameField: true,
        username: detectedUsername,
        filledName: String(nameInput.value || ""),
      };
    };

    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    let results = null;
    try {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func: runner,
          args: [targetName],
        }),
        4000,
        null
      );
    } catch {
      results = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func: runner,
          args: [targetName],
        }),
        4000,
        null
      );
    }

    const outcome = results && results[0] && results[0].result;
    if (!outcome || !outcome.ok) {
      throw new Error((outcome && outcome.error) || "Failed on Meta details screen");
    }
    return outcome;
  };

  let lastOutcome = null;
  for (let attempt = 0; attempt < maxFillAttempts; attempt++) {
    if (isRunAborted()) throw new Error("Aborted");
    lastOutcome = await attemptFillOnce();
    if (!lastOutcome.hasNameField) {
      return {
        username: lastOutcome.username || "",
        name: "",
        hasNameField: false,
      };
    }

    if (verifyDelayMs > 0) {
      await interruptibleDelay(verifyDelayMs);
    }

    const values = await readInputValues(
      tabId,
      'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"])'
    );
    if (values.some((v) => v.trim() === targetName)) {
      return {
        username: lastOutcome.username || "",
        name: targetName,
        hasNameField: true,
      };
    }

    if (attempt < maxFillAttempts - 1) {
      await interruptibleDelay(300);
    }
  }

  throw new Error(`Name field did not retain "${targetName}" after settle`);
}

async function getMuseVerificationState(tabId) {
  const defaultState = {
    url: "",
    onWaitlist: false,
    hasError: false,
    errorText: "",
    isLoading: true,
    hasEnabledOtpInputs: false,
    otpValues: [],
    hasEnabledSubmitBtn: false,
  };

  try {
    const tabUrl = await getTabUrl(tabId);
    const res = await executeInAllFrames(tabId, () => {
      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const style = window.getComputedStyle(cur);
          if (
            style.display === "none" ||
            style.visibility === "hidden" ||
            style.visibility === "collapse" ||
            style.opacity === "0"
          ) {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const url = window.location.href || "";
      const rawText = (document.body && document.body.innerText) || "";
      const bodyLower = rawText.replace(/\s+/g, " ").toLowerCase();

      const waitlistPhrases = [
        "join the waiting list for muse",
        "join waiting list",
        "join the waitlist for muse",
        "join the waitlist",
        "you're on the waiting list",
        "you've joined the waiting list",
        "isn't available in your country",
        "not available in your country or region",
      ];
      const onWaitlist =
        waitlistPhrases.some((p) => bodyLower.includes(p)) ||
        (url.toLowerCase().includes("muse.ai/access") &&
          !bodyLower.includes("enter your code") &&
          !bodyLower.includes("confirmation code"));

      const errorPhrases = [
        "incorrect code",
        "invalid code",
        "wrong code",
        "code has expired",
        "code expired",
        "that code didn't work",
        "something went wrong",
      ];
      const matchedError = errorPhrases.find((p) => bodyLower.includes(p)) || "";

      const otpInputs = queryDeep(
        'input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"])'
      ).filter(isVisible);
      const enabledOtpInputs = otpInputs.filter((n) => !n.disabled && !n.readOnly);
      const disabledOtpCount = otpInputs.filter((n) => n.disabled).length;
      const otpValues = otpInputs.map((n) => String(n.value ?? ""));

      const submitLabels = ["confirm", "verify", "continue", "next"];
      const interactiveBtns = queryDeep(
        'button, [role="button"], input[type="submit"]'
      ).filter(isVisible);
      const submitBtns = interactiveBtns.filter((node) => {
        const lbl = (
          node.innerText ||
          node.textContent ||
          node.value ||
          node.getAttribute("aria-label") ||
          ""
        )
          .replace(/\s+/g, " ")
          .trim()
          .toLowerCase();
        const isSubmitType = (node.getAttribute("type") || "").toLowerCase() === "submit";
        return isSubmitType || submitLabels.some((s) => lbl === s || lbl.includes(s));
      });
      const hasEnabledSubmitBtn = submitBtns.some(
        (btn) => !btn.disabled && btn.getAttribute("aria-disabled") !== "true"
      );
      const hasDisabledSubmitBtn = submitBtns.some(
        (btn) => btn.disabled || btn.getAttribute("aria-disabled") === "true"
      );

      const hasSpinner = queryDeep(
        '[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], .spinner, .loading'
      ).some(isVisible);

      const isLoading =
        document.readyState !== "complete" ||
        hasSpinner ||
        disabledOtpCount > 0 ||
        (hasDisabledSubmitBtn && otpInputs.length > 0 && otpValues.every((v) => v.length > 0)) ||
        bodyLower.includes("verifying") ||
        bodyLower.includes("confirming");

      return {
        url,
        onWaitlist,
        hasError: Boolean(matchedError),
        errorText: matchedError,
        isLoading,
        hasEnabledOtpInputs: enabledOtpInputs.length > 0,
        otpValues,
        hasEnabledSubmitBtn,
      };
    });

    const out = { ...defaultState, url: tabUrl, isLoading: false };
    if (Array.isArray(res)) {
      for (const r of res) {
        if (!r || !r.result) continue;
        const s = r.result;
        if (s.url && !out.url) out.url = s.url;
        if (s.onWaitlist) out.onWaitlist = true;
        if (s.hasError) {
          out.hasError = true;
          out.errorText = s.errorText || out.errorText;
        }
        if (s.isLoading) out.isLoading = true;
        if (s.hasEnabledOtpInputs) out.hasEnabledOtpInputs = true;
        if (Array.isArray(s.otpValues) && s.otpValues.length > 0) {
          out.otpValues.push(...s.otpValues);
        }
        if (s.hasEnabledSubmitBtn) out.hasEnabledSubmitBtn = true;
      }
    }
    if (tabUrl.toLowerCase().includes("muse.ai/access") && !out.hasEnabledOtpInputs) {
      out.onWaitlist = true;
    }
    return out;
  } catch {
    return defaultState;
  }
}

/**
 * Checks contact phone screen state.
 * CRITICAL FIX: Do NOT treat a disabled "Next" button (`hasDisabledNextBtn`) as `isLoading: true`!
 * A disabled Next button on an open phone screen means validation/input wasn't registered yet and
 * requires immediate re-fill instead of resetting `idleSince` forever.
 */
async function getContactPhoneSubmitState(tabId, previousUrl = "") {
  const defaultState = {
    url: previousUrl,
    urlChanged: false,
    movedOff: false,
    onConfirmScreen: false,
    returnedToContactInfo: false,
    hasAddMobileScreen: false,
    hasTelInput: false,
    hasEnabledNextBtn: false,
    hasError: false,
    errorText: "",
    isLoading: true,
  };

  try {
    const tabUrl = await getTabUrl(tabId);
    const urlChanged =
      Boolean(previousUrl) &&
      Boolean(tabUrl) &&
      tabUrl !== previousUrl &&
      !tabUrl.startsWith("about:blank");

    const res = await executeInAllFrames(tabId, () => {
      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const style = window.getComputedStyle(cur);
          if (
            style.display === "none" ||
            style.visibility === "hidden" ||
            style.visibility === "collapse" ||
            style.opacity === "0"
          ) {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const bodyLower = ((document.body && document.body.innerText) || "")
        .replace(/\s+/g, " ")
        .toLowerCase();

      const telInputs = queryDeep(
        'input[type="tel"], input[name*="phone" i], input[name*="mobile" i], input[autocomplete="tel"], input[inputmode="tel"], input[inputmode="numeric"], input[aria-label*="phone" i], input[aria-label*="mobile" i], input[placeholder*="phone" i], input[placeholder*="mobile" i]'
      ).filter(isVisible);

      const hasAddMobileHeading =
        bodyLower.includes("add mobile number") ||
        bodyLower.includes("add a mobile number");
      const hasEnterMobileLabel = bodyLower.includes("enter mobile number");

      const visibleInputs = queryDeep(
        'input:not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="password"])'
      ).filter(isVisible);

      const effectiveTelInputs =
        telInputs.length > 0
          ? telInputs
          : hasAddMobileHeading && hasEnterMobileLabel
            ? visibleInputs
            : [];

      const hasTelInput = effectiveTelInputs.length > 0;
      const hasAddMobileScreen =
        hasTelInput || (hasAddMobileHeading && hasEnterMobileLabel);
      const hasDisabledTel = effectiveTelInputs.some((n) => n.disabled);

      const confirmPhrases = [
        "enter confirmation code",
        "confirmation code",
        "confirm your mobile",
        "confirm your number",
        "confirm your phone",
        "we sent a code",
        "enter the 6-digit code",
        "enter the code",
        "check your sms",
        "phone number added",
        "mobile number added",
      ];
      const otpInputs = queryDeep(
        'input[autocomplete="one-time-code"], input[name*="code" i], input[aria-label*="code" i], input[placeholder*="code" i]'
      ).filter(isVisible);
      const onConfirmScreen =
        !hasTelInput &&
        (confirmPhrases.some((p) => bodyLower.includes(p)) || otpInputs.length > 0);

      const returnedToContactInfo =
        !hasTelInput &&
        !hasEnterMobileLabel &&
        (bodyLower.includes("contact info") ||
          bodyLower.includes("add new contact info") ||
          bodyLower.includes("meta account"));

      const errorPhrases = [
        "enter a valid",
        "invalid phone",
        "invalid mobile",
        "invalid number",
        "already in use",
        "try again",
        "unable to",
        "something went wrong",
      ];
      const matchedError = hasAddMobileScreen
        ? errorPhrases.find((p) => bodyLower.includes(p)) || ""
        : "";

      const nextLabels = ["next", "continue"];
      const interactiveBtns = queryDeep(
        'button, [role="button"], input[type="submit"]'
      ).filter(isVisible);
      const nextBtns = interactiveBtns.filter((node) => {
        const lbl = (
          node.innerText ||
          node.textContent ||
          node.value ||
          node.getAttribute("aria-label") ||
          ""
        )
          .replace(/\s+/g, " ")
          .trim()
          .toLowerCase();
        const isSubmitType = (node.getAttribute("type") || "").toLowerCase() === "submit";
        return isSubmitType || nextLabels.some((s) => lbl === s || lbl.includes(s));
      });

      const hasEnabledNextBtn = nextBtns.some(
        (b) => !b.disabled && b.getAttribute("aria-disabled") !== "true"
      );

      const hasSpinner = queryDeep(
        '[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], .spinner, .loading'
      ).some(isVisible);

      const isLoading =
        document.readyState !== "complete" || hasSpinner || hasDisabledTel;

      return {
        hasTelInput,
        hasAddMobileScreen,
        onConfirmScreen,
        returnedToContactInfo,
        hasEnabledNextBtn,
        hasError: Boolean(matchedError),
        errorText: matchedError,
        isLoading,
      };
    });

    const out = {
      url: tabUrl,
      urlChanged,
      movedOff: false,
      onConfirmScreen: false,
      returnedToContactInfo: false,
      hasAddMobileScreen: false,
      hasTelInput: false,
      hasEnabledNextBtn: false,
      hasError: false,
      errorText: "",
      isLoading: false,
    };

    if (Array.isArray(res)) {
      for (const r of res) {
        if (!r || !r.result) continue;
        const s = r.result;
        if (s.hasTelInput) out.hasTelInput = true;
        if (s.hasAddMobileScreen) out.hasAddMobileScreen = true;
        if (s.onConfirmScreen) out.onConfirmScreen = true;
        if (s.returnedToContactInfo) out.returnedToContactInfo = true;
        if (s.hasEnabledNextBtn) out.hasEnabledNextBtn = true;
        if (s.hasError) {
          out.hasError = true;
          out.errorText = s.errorText || out.errorText;
        }
        if (s.isLoading) out.isLoading = true;
      }
    }

    if (out.onConfirmScreen) {
      out.movedOff = true;
    } else if (
      !out.hasTelInput &&
      !out.hasAddMobileScreen &&
      !out.isLoading &&
      (urlChanged || out.returnedToContactInfo)
    ) {
      out.movedOff = true;
    }

    return out;
  } catch {
    return defaultState;
  }
}

async function detectRateLimitOrBlock(tabId) {
  if (!tabId) {
    return { limited: false, accessDenied: false, reason: "" };
  }
  try {
    const res = await executeInAllFrames(tabId, () => {
      const url = (window.location.href || "").toLowerCase();
      const bodyLower = ((document.body && document.body.innerText) || "")
        .replace(/\s+/g, " ")
        .toLowerCase();

      if (
        bodyLower.includes("join the waiting list for muse") ||
        bodyLower.includes("isn't available in your country")
      ) {
        return { limited: false, accessDenied: false, reason: "" };
      }

      const accessDeniedPhrases = [
        "you are not allowed to access this page at this time",
        "not allowed to access this page",
        "access denied",
      ];

      const matchedDenied = accessDeniedPhrases.find((p) => bodyLower.includes(p));
      if (matchedDenied) {
        return { limited: true, accessDenied: true, reason: matchedDenied };
      }

      const limitPhrases = [
        "too many requests",
        "you're temporarily blocked",
        "temporarily blocked",
        "temporarily restricted",
        "we limit how often",
        "rate limit",
        "http 429",
        "error 429",
        "please wait a few minutes before you try again",
        "wait a few minutes before trying again",
        "unusual activity detected",
        "suspicious activity",
        "action blocked",
        "try again later",
      ];

      const matched = limitPhrases.find((p) => bodyLower.includes(p));
      if (matched) {
        return { limited: true, accessDenied: false, reason: matched };
      }

      if (url.includes("/checkpoint/") || url.includes("rate_limit")) {
        return { limited: true, accessDenied: false, reason: `url:${url}` };
      }

      return { limited: false, accessDenied: false, reason: "" };
    });

    if (Array.isArray(res)) {
      const deniedHit = res.find((r) => r && r.result && r.result.accessDenied);
      if (deniedHit && deniedHit.result) {
        return deniedHit.result;
      }
      const hit = res.find((r) => r && r.result && r.result.limited);
      if (hit && hit.result) {
        return hit.result;
      }
    }
  } catch {}
  return { limited: false, accessDenied: false, reason: "" };
}

const SESSION_COOKIE_DOMAINS = [
  "meta.ai",
  "meta.com",
  "auth.meta.com",
  "accountscenter.meta.com",
  "facebook.com",
  "muse.ai",
  "instagram.com",
  "threads.net",
  "messenger.com",
  "whatsapp.com",
  "fbsbx.com",
  "oculus.com",
];
const SESSION_DNR_RULE_ID = 9401;
const MEDIA_BLOCK_RULE_IDS = [9402, 9403, 9404];

function matchesCookieDomain(cookieDomain, targetDomains) {
  const clean = String(cookieDomain || "")
    .toLowerCase()
    .replace(/^\.+/, "");
  if (!clean) return false;
  return targetDomains.some((d) => {
    const base = String(d || "")
      .toLowerCase()
      .replace(/^\.+/, "");
    return clean === base || clean.endsWith("." + base);
  });
}

async function clearCookiesForTargetDomains(domains = SESSION_COOKIE_DOMAINS) {
  if (!chrome.cookies || typeof chrome.cookies.getAll !== "function") {
    return { removed: 0 };
  }

  let removed = 0;

  for (let pass = 0; pass < 2; pass++) {
    const candidates = new Map();

    try {
      const allCookies = await withTimeout(chrome.cookies.getAll({}), 3000, []);
      if (Array.isArray(allCookies)) {
        for (const c of allCookies) {
          if (c && c.name && matchesCookieDomain(c.domain, domains)) {
            const pk = c.partitionKey ? JSON.stringify(c.partitionKey) : "";
            const key = `${c.name}|${c.domain}|${c.path}|${c.storeId || ""}|${pk}`;
            candidates.set(key, c);
          }
        }
      }
    } catch {}

    for (const domain of domains) {
      try {
        const domainCookies = await withTimeout(chrome.cookies.getAll({ domain }), 1800, []);
        if (Array.isArray(domainCookies)) {
          for (const c of domainCookies) {
            if (!c || !c.name) continue;
            const pk = c.partitionKey ? JSON.stringify(c.partitionKey) : "";
            const key = `${c.name}|${c.domain}|${c.path}|${c.storeId || ""}|${pk}`;
            candidates.set(key, c);
          }
        }
      } catch {}
    }

    if (candidates.size === 0) break;

    const removeTasks = [];
    for (const c of candidates.values()) {
      const host = String(c.domain || "").replace(/^\.+/, "");
      if (!host) continue;
      const protocols = c.secure ? ["https://"] : ["https://", "http://"];
      for (const proto of protocols) {
        const url = `${proto}${host}${c.path || "/"}`;
        const details = {
          url,
          name: c.name,
        };
        if (c.storeId) details.storeId = c.storeId;
        if (c.partitionKey) details.partitionKey = c.partitionKey;

        removeTasks.push(
          Promise.resolve(chrome.cookies.remove(details))
            .then((res) => {
              if (res) removed += 1;
            })
            .catch(() => {})
        );
      }
    }

    if (removeTasks.length > 0) {
      await withTimeout(Promise.allSettled(removeTasks), 3500, []);
    }
  }

  return { removed };
}

async function clearPageStorage(tabId) {
  if (!tabId) return false;
  try {
    await executeInAllFrames(
      tabId,
      async () => {
        try {
          localStorage.clear();
          sessionStorage.clear();
          document.cookie.split(";").forEach((c) => {
            const name = c.split("=")[0].trim();
            if (!name) return;
            document.cookie = `${name}=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/`;
            const hostParts = (window.location.hostname || "").split(".");
            if (hostParts.length >= 2) {
              const rootDomain = "." + hostParts.slice(-2).join(".");
              document.cookie = `${name}=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/;domain=${rootDomain}`;
            }
          });
          if (typeof caches !== "undefined" && typeof caches.keys === "function") {
            const keys = await caches.keys();
            await Promise.all(keys.map((k) => caches.delete(k)));
          }
          if (typeof indexedDB !== "undefined" && typeof indexedDB.databases === "function") {
            const dbs = await indexedDB.databases();
            for (const db of dbs) {
              if (db && db.name) indexedDB.deleteDatabase(db.name);
            }
          }
          if (
            typeof navigator !== "undefined" &&
            navigator.serviceWorker &&
            typeof navigator.serviceWorker.getRegistrations === "function"
          ) {
            const regs = await navigator.serviceWorker.getRegistrations();
            await Promise.all(regs.map((r) => r.unregister()));
          }
        } catch {}
        return true;
      },
      [],
      { forceAllFrames: true }
    );
    return true;
  } catch {
    return false;
  }
}

async function applySessionNetworkProfile(blockMediaOnly = false) {
  if (
    !chrome.declarativeNetRequest ||
    typeof chrome.declarativeNetRequest.updateSessionRules !== "function"
  ) {
    return false;
  }

  const removeRuleIds = [SESSION_DNR_RULE_ID, ...MEDIA_BLOCK_RULE_IDS];
  try {
    if (!blockMediaOnly) {
      await withTimeout(
        chrome.declarativeNetRequest.updateSessionRules({ removeRuleIds }),
        2000,
        null
      );
      return true;
    }

    const mediaFilters = ["*.mp4", "*.webm", "*.mp3"];
    const addRules = mediaFilters.map((filter, idx) => ({
      id: MEDIA_BLOCK_RULE_IDS[idx],
      priority: 1,
      action: { type: "block" },
      condition: {
        urlFilter: filter,
        resourceTypes: ["media"],
      },
    }));

    await withTimeout(
      chrome.declarativeNetRequest.updateSessionRules({
        removeRuleIds,
        addRules,
      }),
      2000,
      null
    );
    return true;
  } catch {
    return false;
  }
}

async function warmUpAndVerifySessionCookies(tabId, maxWaitMs = 900) {
  const deadline = Date.now() + Math.max(0, Number(maxWaitMs) || 0);
  let lastNames = [];

  do {
    if (isRunAborted()) break;
    if (chrome.cookies && typeof chrome.cookies.getAll === "function") {
      try {
        const [metaAiCookies, metaComCookies] = await Promise.all([
          withTimeout(chrome.cookies.getAll({ domain: "meta.ai" }), 1000, []),
          withTimeout(chrome.cookies.getAll({ domain: "meta.com" }), 1000, []),
        ]);
        const combined = [
          ...(Array.isArray(metaAiCookies) ? metaAiCookies : []),
          ...(Array.isArray(metaComCookies) ? metaComCookies : []),
        ];
        const names = Array.from(new Set(combined.map((c) => c && c.name).filter(Boolean)));
        lastNames = names;
        if (names.length > 0) {
          return {
            totalCookies: names.length,
            cookieNames: names,
            hasSiteCookie: true,
          };
        }
      } catch {}
    } else {
      break;
    }

    if (Date.now() < deadline) {
      if (!(await interruptibleDelay(180))) break;
    }
  } while (Date.now() < deadline);

  return {
    totalCookies: lastNames.length,
    cookieNames: lastNames,
    hasSiteCookie: lastNames.length > 0,
  };
}

async function selectPhoneCountryOnPage(tabId, countryConfig) {
  if (!tabId || !countryConfig || !countryConfig.code) {
    return { hasPicker: false, selected: false };
  }

  const probeResults = await executeInAllFrames(tabId, () => {
    const inputs = document.querySelectorAll(
      'input[type="tel"], input[name*="phone" i], input[name*="mobile" i], input[autocomplete="tel"], input[inputmode="tel"], input[inputmode="numeric"]'
    );
    return inputs.length > 0;
  });

  let targetFrameId = 0;
  if (Array.isArray(probeResults)) {
    const found =
      probeResults.find((r) => r && r.result === true && r.frameId === 0) ||
      probeResults.find((r) => r && r.result === true);
    if (found && typeof found.frameId === "number") {
      targetFrameId = found.frameId;
    }
  }

  const runInFrame = async (func, args) => {
    const frameTarget = buildFrameTarget(tabId, targetFrameId);
    try {
      const res = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          world: "MAIN",
          func,
          args,
        }),
        4000,
        null
      );
      return res && res[0] ? res[0].result : null;
    } catch {
      const res = await withTimeout(
        chrome.scripting.executeScript({
          target: frameTarget,
          func,
          args,
        }),
        4000,
        null
      );
      return res && res[0] ? res[0].result : null;
    }
  };

  const prep = await runInFrame(
    (cfg) => {
      const targetCode = String(cfg.code || "").toUpperCase();
      const targetName = String(cfg.name || "").toLowerCase();
      const targetDial = String(cfg.dialCode || "");

      const queryDeep = (sel) => {
        const out = [];
        const visit = (root) => {
          if (!root || typeof root.querySelectorAll !== "function") return;
          try {
            out.push(...Array.from(root.querySelectorAll(sel)));
          } catch {
            return;
          }
          const all = root.querySelectorAll("*");
          for (let i = 0; i < all.length; i++) {
            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
          }
        };
        visit(document);
        return out;
      };

      const isVisible = (node) => {
        if (!node) return false;
        if (node.id === "meta-ai-auto-task-overlay-host") return false;
        if (node.closest && node.closest("#meta-ai-auto-task-overlay-host")) return false;
        if (node.closest && node.closest('[aria-hidden="true"]')) return false;
        let cur = node;
        while (cur && cur.nodeType === 1) {
          const st = window.getComputedStyle(cur);
          if (st.display === "none" || st.visibility === "hidden" || st.opacity === "0") {
            return false;
          }
          cur = cur.parentElement;
        }
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      };

      const matchesCountryLabel = (rawText) => {
        const t = String(rawText || "")
          .replace(/\s+/g, " ")
          .trim()
          .toLowerCase();
        if (!t) return false;
        if (targetCode === "CA") {
          return t.includes("canada") || (/\bca\b/.test(t) && t.includes("+1"));
        }
        if (targetCode === "US") {
          if (t.includes("minor outlying") || t.includes("virgin islands")) return false;
          return (
            t.includes("united states") ||
            (/\b(us|usa)\b/.test(t) && t.includes("+1"))
          );
        }
        if (targetCode === "JP") {
          return t.includes("japan") || t.includes("+81") || (/\bjp\b/.test(t) && t.includes("81"));
        }
        if (targetCode === "BD") {
          return t.includes("bangladesh") || t.includes("+880") || (/\bbd\b/.test(t) && t.includes("880"));
        }
        return t.includes(targetName);
      };

      const selects = queryDeep("select").filter((s) => isVisible(s) && !s.disabled);
      for (const sel of selects) {
        const opts = Array.from(sel.options || []);
        const looksLikeCountrySelect = opts.some((o) =>
          /\+\d{1,4}|bangladesh|united states|canada|japan/i.test(
            `${o.textContent || ""} ${o.value || ""}`
          )
        );
        if (!looksLikeCountrySelect) continue;

        const matchOpt = opts.find((o) =>
          matchesCountryLabel(`${o.textContent || ""} ${o.value || ""}`)
        );
        if (matchOpt) {
          const setter = Object.getOwnPropertyDescriptor(
            window.HTMLSelectElement.prototype,
            "value"
          )?.set;
          if (setter) setter.call(sel, matchOpt.value);
          else sel.value = matchOpt.value;
          sel.dispatchEvent(new Event("input", { bubbles: true }));
          sel.dispatchEvent(new Event("change", { bubbles: true }));
          return { hasPicker: true, selected: true };
        }
      }

      const telInput = queryDeep(
        'input[type="tel"], input[name*="phone" i], input[name*="mobile" i], input[autocomplete="tel"], input[inputmode="tel"], input[inputmode="numeric"]'
      ).find(isVisible);
      const telRect = telInput ? telInput.getBoundingClientRect() : null;

      const triggerCandidates = queryDeep(
        '[role="combobox"], [role="button"], button, [aria-haspopup="listbox"], [aria-haspopup="menu"], [aria-haspopup="dialog"]'
      ).filter((el) => {
        if (!isVisible(el) || el.disabled || el.getAttribute("aria-disabled") === "true") {
          return false;
        }
        const r = el.getBoundingClientRect();
        if (r.height > 90 || r.width < 24) return false;
        const meta = [
          el.innerText || el.textContent || "",
          el.getAttribute("aria-label") || "",
          el.getAttribute("title") || "",
        ]
          .join(" ")
          .replace(/\s+/g, " ")
          .trim();
        const lower = meta.toLowerCase();
        if (
          lower === "next" ||
          lower === "continue" ||
          lower === "cancel" ||
          lower === "close" ||
          lower === "back"
        ) {
          return false;
        }
        const looksLikeCountryBtn =
          /\+\d{1,4}/.test(meta) ||
          /\b(bd|us|usa|ca|jp)\b/i.test(meta) ||
          /country|calling code|dial code|phone code|bangladesh|united states|canada|japan/i.test(
            lower
          );
        if (!looksLikeCountryBtn) return false;
        if (telRect) {
          const vDist = Math.abs(r.top + r.height / 2 - (telRect.top + telRect.height / 2));
          if (vDist > 160) return false;
        }
        return true;
      });

      if (triggerCandidates.length === 0) {
        return { hasPicker: false, selected: false };
      }

      const trigger = triggerCandidates[0];
      const currentMeta = [
        trigger.innerText || trigger.textContent || "",
        trigger.getAttribute("aria-label") || "",
      ]
        .join(" ")
        .replace(/\s+/g, " ")
        .trim();

      if (matchesCountryLabel(currentMeta)) {
        return { hasPicker: true, selected: true, alreadySelected: true };
      }

      if (typeof trigger.scrollIntoView === "function") {
        trigger.scrollIntoView({ block: "center", behavior: "instant" });
      }
      if (typeof trigger.focus === "function") {
        trigger.focus();
      }
      const rect = trigger.getBoundingClientRect();
      const cx = rect.left + rect.width / 2;
      const cy = rect.top + rect.height / 2;
      const baseInit = {
        bubbles: true,
        cancelable: true,
        composed: true,
        view: window,
        clientX: cx,
        clientY: cy,
        button: 0,
      };
      try {
        trigger.dispatchEvent(
          new PointerEvent("pointerdown", { ...baseInit, buttons: 1, pointerId: 1, isPrimary: true })
        );
      } catch {}
      trigger.dispatchEvent(new MouseEvent("mousedown", { ...baseInit, buttons: 1 }));
      try {
        trigger.dispatchEvent(
          new PointerEvent("pointerup", { ...baseInit, buttons: 0, pointerId: 1, isPrimary: true })
        );
      } catch {}
      trigger.dispatchEvent(new MouseEvent("mouseup", { ...baseInit, buttons: 0 }));
      trigger.click();

      return { hasPicker: true, selected: false, targetDial };
    },
    [countryConfig]
  );

  if (!prep || !prep.hasPicker) {
    return { hasPicker: false, selected: false };
  }
  if (prep.selected) {
    return prep;
  }

  await interruptibleDelay(320);

  let searched = false;
  const deadline = Date.now() + 4500;
  while (Date.now() < deadline) {
    if (isRunAborted()) throw new Error("Aborted");

    const stepRes = await runInFrame(
      ({ cfg, didSearch }) => {
        const targetCode = String(cfg.code || "").toUpperCase();
        const targetName = String(cfg.name || "").toLowerCase();
        const searchTerm = String(cfg.searchTerm || cfg.name || "");

        const queryDeep = (sel) => {
          const out = [];
          const visit = (root) => {
            if (!root || typeof root.querySelectorAll !== "function") return;
            try {
              out.push(...Array.from(root.querySelectorAll(sel)));
            } catch {
              return;
            }
            const all = root.querySelectorAll("*");
            for (let i = 0; i < all.length; i++) {
              if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
            }
          };
          visit(document);
          return out;
        };

        const isVisible = (node) => {
          if (!node) return false;
          if (node.id === "meta-ai-auto-task-overlay-host") return false;
          if (node.closest && node.closest("#meta-ai-auto-task-overlay-host")) return false;
          if (node.closest && node.closest('[aria-hidden="true"]')) return false;
          let cur = node;
          while (cur && cur.nodeType === 1) {
            const st = window.getComputedStyle(cur);
            if (st.display === "none" || st.visibility === "hidden" || st.opacity === "0") {
              return false;
            }
            cur = cur.parentElement;
          }
          const rect = node.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0;
        };

        if (!didSearch) {
          const searchInputs = queryDeep(
            'input[type="search"], input[placeholder*="search" i], input[aria-label*="search" i], input[placeholder*="country" i], input[aria-label*="country" i], [role="dialog"] input:not([type="tel"]):not([type="hidden"]), [role="listbox"] input:not([type="tel"]):not([type="hidden"])'
          ).filter((inp) => isVisible(inp) && !inp.disabled && !inp.readOnly);

          if (searchInputs.length > 0) {
            const sInput = searchInputs[0];
            sInput.focus();
            const setter = Object.getOwnPropertyDescriptor(
              window.HTMLInputElement.prototype,
              "value"
            )?.set;
            if (setter) setter.call(sInput, searchTerm);
            else sInput.value = searchTerm;
            sInput.dispatchEvent(new Event("input", { bubbles: true }));
            sInput.dispatchEvent(new Event("change", { bubbles: true }));
            return { status: "searched" };
          }
        }

        const isOptionMatch = (rawText) => {
          const t = String(rawText || "")
            .replace(/\s+/g, " ")
            .trim()
            .toLowerCase();
          if (!t || t.length > 80) return false;
          if (targetCode === "CA") {
            return t.includes("canada");
          }
          if (targetCode === "US") {
            if (t.includes("minor outlying") || t.includes("virgin islands")) return false;
            return (
              t.includes("united states") ||
              t === "usa (+1)" ||
              t === "us (+1)" ||
              (/\b(us|usa)\b/.test(t) && t.includes("+1"))
            );
          }
          if (targetCode === "JP") {
            return t.includes("japan");
          }
          if (targetCode === "BD") {
            return t.includes("bangladesh");
          }
          return t.includes(targetName);
        };

        const optionEls = queryDeep(
          '[role="option"], [role="menuitem"], [role="menuitemradio"], [role="radio"], [role="button"], li, button, div, span'
        ).filter((el) => {
          if (!isVisible(el)) return false;
          if (el.hasAttribute("aria-haspopup") || el.getAttribute("role") === "combobox") {
            return false;
          }
          const txt = (el.innerText || el.textContent || "").trim();
          return isOptionMatch(txt);
        });

        const preferred =
          optionEls.find((el) =>
            ["option", "menuitem", "menuitemradio", "radio", "button"].includes(
              (el.getAttribute("role") || "").toLowerCase()
            ) || ["LI", "BUTTON"].includes(el.tagName)
          ) || optionEls[optionEls.length - 1];

        if (preferred) {
          const clickable =
            preferred.closest(
              '[role="option"], [role="menuitem"], [role="menuitemradio"], [role="radio"], [role="button"], li, button, [tabindex]'
            ) || preferred;
          if (typeof clickable.scrollIntoView === "function") {
            clickable.scrollIntoView({ block: "center", behavior: "instant" });
          }
          const rect = clickable.getBoundingClientRect();
          const cx = rect.left + rect.width / 2;
          const cy = rect.top + rect.height / 2;
          const baseInit = {
            bubbles: true,
            cancelable: true,
            composed: true,
            view: window,
            clientX: cx,
            clientY: cy,
            button: 0,
          };
          try {
            clickable.dispatchEvent(
              new PointerEvent("pointerdown", { ...baseInit, buttons: 1, pointerId: 1, isPrimary: true })
            );
          } catch {}
          clickable.dispatchEvent(new MouseEvent("mousedown", { ...baseInit, buttons: 1 }));
          try {
            clickable.dispatchEvent(
              new PointerEvent("pointerup", { ...baseInit, buttons: 0, pointerId: 1, isPrimary: true })
            );
          } catch {}
          clickable.dispatchEvent(new MouseEvent("mouseup", { ...baseInit, buttons: 0 }));
          clickable.click();
          return { status: "clicked" };
        }

        const listContainers = queryDeep('[role="listbox"], [role="menu"], [role="dialog"]').filter(
          isVisible
        );
        for (const container of listContainers) {
          const scrollables = [container, ...Array.from(container.querySelectorAll("div, ul"))];
          for (const sc of scrollables) {
            if (sc.scrollHeight > sc.clientHeight + 20) {
              const prev = sc.scrollTop;
              sc.scrollTop = prev + Math.max(180, Math.round(sc.clientHeight * 0.7));
              if (sc.scrollTop !== prev) {
                sc.dispatchEvent(new Event("scroll", { bubbles: true }));
                return { status: "scrolled" };
              }
            }
          }
        }

        return { status: "waiting" };
      },
      [{ cfg: countryConfig, didSearch: searched }]
    );

    if (stepRes && stepRes.status === "searched") {
      searched = true;
      await interruptibleDelay(320);
      continue;
    }
    if (stepRes && stepRes.status === "clicked") {
      await interruptibleDelay(300);
      return { hasPicker: true, selected: true };
    }

    await interruptibleDelay(200);
  }

  return { hasPicker: true, selected: false };
}

if (typeof globalThis !== "undefined") {
  globalThis.ExtensionHelpers = {
    delay,
    interruptibleDelay,
    withTimeout,
    findByText,
    waitForTabComplete,
    findTargetWebTab,
    syncActiveTabId,
    getTabUrl,
    navigateAndWait,
    waitForElement,
    readInputValues,
    fillInput,
    fillInputNearLabel,
    fillDobFields,
    findAndFillPasswordReactSafe,
    checkDobContinueConditions,
    fillOtpCode,
    fillDetailsNameAndReadUsername,
    getMuseVerificationState,
    getContactPhoneSubmitState,
    detectRateLimitOrBlock,
    clearCookiesForTargetDomains,
    clearPageStorage,
    applySessionNetworkProfile,
    warmUpAndVerifySessionCookies,
    selectPhoneCountryOnPage,
    clickElement,
    sendLog,
  };
}

if (typeof module !== "undefined" && module.exports) {
  module.exports = globalThis.ExtensionHelpers;
}
