// popup.js — key UI removed, settings-only
(function () {
  "use strict";

  const DEFAULTS = {
    recaptcha_auto_open: true,
    recaptcha_auto_solve: true,
    recaptcha_click_delay_time: 300,
    recaptcha_solve_delay_time: 1000,
    VIP_ACTIVE: true
  };

  document.addEventListener("DOMContentLoaded", async () => {
    // Load current settings
    const stored = await chrome.storage.local.get(Object.keys(DEFAULTS));
    const settings = { ...DEFAULTS, ...stored };

    // Toggles
    document.querySelectorAll("div.settings_toggle").forEach((el) => {
      const key = el.getAttribute("data-settings");
      if (settings[key]) {
        el.classList.add("on");
        el.classList.remove("off");
      } else {
        el.classList.remove("on");
        el.classList.add("off");
      }
      el.onclick = () => {
        const isOn = el.classList.toggle("on");
        el.classList.toggle("off", !isOn);
        chrome.storage.local.set({ [key]: isOn });
      };
    });

    // Text/number inputs
    document.querySelectorAll("input.settings_text").forEach((el) => {
      const key = el.getAttribute("data-settings");
      if (settings[key] !== undefined) el.value = settings[key];
      el.oninput = () => {
        const val = parseInt(el.value, 10) || 0;
        chrome.storage.local.set({ [key]: val });
      };
    });
  });
})();