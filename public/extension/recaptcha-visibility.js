// recaptcha-visibility.js — key verification removed
// Just polls and reports whether recaptcha widget/image is visible on page.
(function () {
  'use strict';

  async function kvSet(key, value, tabSpecific) {
    return new Promise((resolve) => {
      try {
        chrome.runtime.sendMessage({
          type: 'KV_SET',
          label: { key, value, tab_specific: !!tabSpecific }
        }, () => resolve(true));
      } catch (e) {
        resolve(true);
      }
    });
  }

  async function checkVisibility() {
    const imageIframe = document.querySelector('iframe[src*="/recaptcha/api2/bframe"], iframe[src*="/recaptcha/enterprise/bframe"]');
    const anchorIframe = document.querySelector('iframe[src*="/recaptcha/api2/anchor"], iframe[src*="/recaptcha/enterprise/anchor"]');

    if (imageIframe && imageIframe.offsetHeight > 0) {
      await kvSet('recaptcha_image_visible', true, true);
    }
    if (anchorIframe && anchorIframe.offsetHeight > 0) {
      await kvSet('recaptcha_widget_visible', true, true);
    }
  }

  (async () => {
    while (true) {
      await new Promise(r => setTimeout(r, 1000));
      if (chrome.runtime && chrome.runtime.id) {
        try { await checkVisibility(); } catch (e) {}
      }
    }
  })();
})();