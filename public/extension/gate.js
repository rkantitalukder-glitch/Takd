// gate.js — key verification removed
// Always marks extension as VIP_ACTIVE so captcha solver runs freely.
(function () {
  'use strict';
  try {
    chrome.storage.local.set({
      VIP_ACTIVE: true,
      recaptcha_auto_open: true,
      recaptcha_auto_solve: true
    });
  } catch (e) {
    // ignore — storage may not be ready yet at document_end
  }
})();