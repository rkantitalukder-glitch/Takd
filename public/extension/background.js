// background.js — VIP defaults removed, always-on behavior
(() => {
  "use strict";

  const defaults = {
    recaptcha_auto_open: true,
    recaptcha_auto_solve: true,
    recaptcha_click_delay_time: 300,
    recaptcha_solve_delay_time: 1000,
    VIP_ACTIVE: true
  };

  chrome.runtime.onInstalled.addListener(async () => {
    for (const [key, val] of Object.entries(defaults)) {
      const got = await chrome.storage.local.get(key);
      if (got[key] === undefined) {
        await chrome.storage.local.set({ [key]: val });
      }
    }
    const isFirefox = chrome.runtime.getURL("").startsWith("moz");
    const hasPerms = await chrome.permissions.contains({
      origins: ["<all_urls>", "*://*.google.com/recaptcha/*", "*://*.recaptcha.net/recaptcha/*"]
    });
    if (isFirefox && !hasPerms) {
      chrome.tabs.create({ url: chrome.runtime.getURL("setup.html") });
    }
  });

  const memStore = {};

  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    (async () => {
      const { type, label } = msg || {};
      if (type === "KV_SET") {
        let key = label.key;
        if (label.tab_specific && sender.tab) key = `${sender.tab.id}_${key}`;
        memStore[key] = label.value;
        sendResponse({ status: "success" });
      } else if (type === "KV_GET") {
        let key = label.key;
        if (label.tab_specific && sender.tab) key = `${sender.tab.id}_${key}`;
        sendResponse({ status: "success", value: memStore[key] });
      }
    })();
    return true;
  });
})();