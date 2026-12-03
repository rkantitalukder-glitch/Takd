package com.example.automation

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata

data class SimulatedBrowserProfile(
    val id: String,
    val displayName: String,
    val brandName: String,
    val majorVersionOverride: String? = null,
    val fullVersionOverride: String? = null,
    val uaToken: String? = null,
    val uaTokenBeforeChrome: Boolean = false,
    val vendor: String = "Google Inc."
) {
    fun resolveMajorVersion(chromeMajor: String): String =
        majorVersionOverride?.takeIf { it.isNotBlank() } ?: chromeMajor

    fun resolveFullVersion(chromeFull: String): String =
        fullVersionOverride?.takeIf { it.isNotBlank() } ?: chromeFull
}

object BrowserProfileCatalog {
    val CHROME = SimulatedBrowserProfile(
        id = "chrome",
        displayName = "Chrome",
        brandName = "Google Chrome"
    )

    // 4 disjoint per-tab pools (3 browsers per tab) so at any rotation combination
    // all 4 tabs run 4 completely distinct Chromium-based mobile browsers, and every
    // Access Denied / cycle rotation transitions to a different browser identity.
    private val TAB_POOLS: List<List<SimulatedBrowserProfile>> = listOf(
        // Tab 1 pool
        listOf(
            CHROME,
            SimulatedBrowserProfile(
                id = "brave",
                displayName = "Brave",
                brandName = "Brave"
            ),
            SimulatedBrowserProfile(
                id = "whale",
                displayName = "Naver Whale",
                brandName = "Whale",
                majorVersionOverride = "3",
                fullVersionOverride = "3.6.2.2",
                uaToken = "Whale/3.6.2.2"
            )
        ),
        // Tab 2 pool
        listOf(
            SimulatedBrowserProfile(
                id = "samsung_internet",
                displayName = "Samsung Internet",
                brandName = "Samsung Internet",
                majorVersionOverride = "27",
                fullVersionOverride = "27.0.0.0",
                uaToken = "SamsungBrowser/27.0",
                uaTokenBeforeChrome = true
            ),
            SimulatedBrowserProfile(
                id = "vivaldi",
                displayName = "Vivaldi",
                brandName = "Vivaldi",
                majorVersionOverride = "7",
                fullVersionOverride = "7.1.3580.95",
                uaToken = "Vivaldi/7.1.3580.95"
            ),
            SimulatedBrowserProfile(
                id = "samsung_beta",
                displayName = "Samsung Beta",
                brandName = "Samsung Internet",
                majorVersionOverride = "28",
                fullVersionOverride = "28.0.0.0",
                uaToken = "SamsungBrowser/28.0",
                uaTokenBeforeChrome = true
            )
        ),
        // Tab 3 pool
        listOf(
            SimulatedBrowserProfile(
                id = "edge",
                displayName = "Edge Mobile",
                brandName = "Microsoft Edge",
                uaToken = "EdgA/{CHROME_FULL}"
            ),
            SimulatedBrowserProfile(
                id = "duckduckgo",
                displayName = "DuckDuckGo",
                brandName = "DuckDuckGo",
                majorVersionOverride = "5",
                fullVersionOverride = "5.224.0.0",
                uaToken = "DuckDuckGo/5"
            ),
            SimulatedBrowserProfile(
                id = "ecosia",
                displayName = "Ecosia",
                brandName = "Ecosia",
                majorVersionOverride = "1",
                fullVersionOverride = "1.0.14.0",
                uaToken = "Ecosia android/1.0"
            )
        ),
        // Tab 4 pool
        listOf(
            SimulatedBrowserProfile(
                id = "opera",
                displayName = "Opera",
                brandName = "Opera",
                majorVersionOverride = "86",
                fullVersionOverride = "86.2.4547.82665",
                uaToken = "OPR/86.2.4547.82665"
            ),
            SimulatedBrowserProfile(
                id = "opera_gx",
                displayName = "Opera GX",
                brandName = "Opera GX",
                majorVersionOverride = "2",
                fullVersionOverride = "2.8.0.0",
                uaToken = "OPX/2.8"
            ),
            SimulatedBrowserProfile(
                id = "opera_beta",
                displayName = "Opera Beta",
                brandName = "Opera",
                majorVersionOverride = "87",
                fullVersionOverride = "87.0.4581.82901",
                uaToken = "OPR/87.0.4581.82901"
            )
        )
    )

    fun browserFor(tabIndex: Int, rotation: Int): SimulatedBrowserProfile {
        val safeTab = tabIndex.coerceAtLeast(0) % TAB_POOLS.size
        val pool = TAB_POOLS[safeTab]
        val safeRot = rotation.coerceAtLeast(0) % pool.size
        return pool[safeRot]
    }
}

data class SimulatedDeviceProfile(
    val id: String,
    val model: String,
    val androidVersion: String,
    val hardwareConcurrency: Int,
    val deviceMemoryGb: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val dpr: Float,
    val glVendor: String,
    val glRenderer: String,
    val locale: String = "en-US"
) {
    private fun jsQuote(value: String): String {
        val sb = StringBuilder(value.length + 4)
        sb.append('\'')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('\'')
        return sb.toString()
    }

    fun acceptLanguageHeader(): String {
        val cleanLocale = locale.ifBlank { "en-US" }
        val lang = cleanLocale.substringBefore('-').ifBlank { "en" }
        return if (cleanLocale.equals(lang, ignoreCase = true)) {
            "$cleanLocale;q=0.9"
        } else {
            "$cleanLocale,$lang;q=0.9"
        }
    }

    fun buildUserAgent(
        chromeVersion: String,
        browser: SimulatedBrowserProfile = BrowserProfileCatalog.CHROME
    ): String {
        val cleanChrome = chromeVersion.ifBlank { "134.0.0.0" }
        val resolvedToken = browser.uaToken?.replace("{CHROME_FULL}", cleanChrome)?.trim().orEmpty()
        return if (resolvedToken.isEmpty()) {
            "Mozilla/5.0 (Linux; Android $androidVersion; $model) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cleanChrome Mobile Safari/537.36"
        } else if (browser.uaTokenBeforeChrome) {
            "Mozilla/5.0 (Linux; Android $androidVersion; $model) AppleWebKit/537.36 (KHTML, like Gecko) $resolvedToken Chrome/$cleanChrome Mobile Safari/537.36"
        } else {
            "Mozilla/5.0 (Linux; Android $androidVersion; $model) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cleanChrome Mobile Safari/537.36 $resolvedToken"
        }
    }

    fun buildUserAgentMetadata(
        chromeFullVersion: String,
        chromeMajorVersion: String,
        includeFormFactors: Boolean = false,
        browser: SimulatedBrowserProfile = BrowserProfileCatalog.CHROME
    ): UserAgentMetadata {
        val cleanFull = chromeFullVersion.ifBlank { "134.0.0.0" }
        val cleanMajor = chromeMajorVersion.ifBlank { cleanFull.substringBefore('.') }.ifBlank { "134" }
        val (greaseBrand, greaseVer) = greaseBrandForChromeMajor(cleanMajor)
        val browserMajor = browser.resolveMajorVersion(cleanMajor)
        val browserFull = browser.resolveFullVersion(cleanFull)
        val brands = listOf(
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand(greaseBrand)
                .setMajorVersion(greaseVer)
                .setFullVersion("$greaseVer.0.0.0")
                .build(),
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Chromium")
                .setMajorVersion(cleanMajor)
                .setFullVersion(cleanFull)
                .build(),
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand(browser.brandName)
                .setMajorVersion(browserMajor)
                .setFullVersion(browserFull)
                .build()
        )
        val builder = UserAgentMetadata.Builder()
            .setBrandVersionList(brands)
            .setFullVersion(browserFull)
            .setPlatform("Android")
            .setPlatformVersion("$androidVersion.0.0")
            .setArchitecture("arm")
            .setModel(model)
            .setMobile(true)
            .setBitness(64)
            .setWow64(false)
        if (includeFormFactors) {
            runCatching {
                builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_MOBILE))
            }
        }
        return builder.build()
    }

    fun buildDocumentStartStealthJs(
        chromeFullVersion: String,
        chromeMajorVersion: String,
        sessionSeed: Int,
        browser: SimulatedBrowserProfile = BrowserProfileCatalog.CHROME,
        macAddress: String = "02:00:00:00:00:01",
        timezoneId: String = "America/New_York",
        utcOffsetMinutes: Int = 300,
        deviceId: String = "",
        canvasNoiseSeed: Int = 0
    ): String {
        val cleanFull = chromeFullVersion.ifBlank { "134.0.0.0" }
        val cleanMajor = chromeMajorVersion.ifBlank { cleanFull.substringBefore('.') }.ifBlank { "134" }
        val (greaseBrand, greaseVer) = greaseBrandForChromeMajor(cleanMajor)
        val browserMajor = browser.resolveMajorVersion(cleanMajor)
        val browserFull = browser.resolveFullVersion(cleanFull)

        val greaseBrandJson = jsQuote(greaseBrand)
        val greaseVerJson = jsQuote(greaseVer)
        val greaseFullJson = jsQuote("$greaseVer.0.0.0")
        val browserBrandJson = jsQuote(browser.brandName)
        val browserMajorJson = jsQuote(browserMajor)
        val browserFullJson = jsQuote(browserFull)
        val vendorJson = jsQuote(browser.vendor)
        val modelJson = jsQuote(model)
        val androidVerJson = jsQuote("$androidVersion.0.0")
        val fullVerJson = jsQuote(cleanFull)
        val majorVerJson = jsQuote(cleanMajor)
        val glVendorJson = jsQuote(glVendor)
        val glRendererJson = jsQuote(glRenderer)
        val localeJson = jsQuote(locale)
        val timezoneIdJson = jsQuote(timezoneId.ifBlank { "America/New_York" })

        val macHash = DeviceProfileCatalog.macEntropy(macAddress)
        val devIdHash = if (deviceId.isNotBlank()) DeviceProfileCatalog.macEntropy(deviceId) else 0
        val combinedSeed = ((sessionSeed xor macHash xor devIdHash xor canvasNoiseSeed) and 0x7FFF).coerceAtLeast(1)
        val netRtt = listOf(50, 75, 100, 125)[combinedSeed % 4]
        val netDownlink = "%.2f".format(java.util.Locale.US, 6.4 + ((combinedSeed % 115) / 10.0))
        val storageQuotaMb = 32_768L + ((combinedSeed % 48) * 512L)
        val storageUsageKb = 1_200L + (combinedSeed % 6_400L)
        val mediaIdPrefix = jsQuote(
            if (deviceId.isNotBlank()) {
                "${deviceId.take(8).lowercase()}%08x".format(macHash)
            } else {
                "%08x%08x".format(macHash, (sessionSeed * 2654435761L).toInt())
            }
        )

        return """
            (function() {
              var __atSentinelKey = typeof Symbol === 'function' ? Symbol.for('__at_s_v3') : null;
              if (__atSentinelKey ? window[__atSentinelKey] : window.__atStealthApplied) return;
              if (__atSentinelKey) {
                try {
                  Object.defineProperty(window, __atSentinelKey, { value: true, configurable: true });
                } catch(e) {}
              }
              try {
                Object.defineProperty(window, '__atStealthApplied', { value: true, enumerable: false, configurable: true });
              } catch(e) {
                window.__atStealthApplied = true;
              }
              var __atPatchedSet = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
              var __atIsPatched = function(obj) {
                try { return !!(__atPatchedSet && obj && __atPatchedSet.has(obj)); } catch(e) { return false; }
              };
              var __atMarkPatched = function(obj) {
                try { if (__atPatchedSet && obj) __atPatchedSet.add(obj); } catch(e) {}
              };
              var __atNativeMap = typeof WeakMap !== 'undefined' ? new WeakMap() : null;
              var __atMask = function(fn, fnName) {
                try {
                  if (__atNativeMap && typeof fn === 'function') {
                    __atNativeMap.set(fn, 'function ' + (fnName || fn.name || '') + '() { [native code] }');
                  }
                } catch(e) {}
                return fn;
              };
              try {
                if (__atNativeMap) {
                  var __atOrigToString = Function.prototype.toString;
                  var __atPatchedToString = function toString() {
                    if (typeof this === 'function' && __atNativeMap.has(this)) {
                      return __atNativeMap.get(this);
                    }
                    return __atOrigToString.apply(this, arguments);
                  };
                  __atMask(__atPatchedToString, 'toString');
                  Object.defineProperty(Function.prototype, 'toString', {
                    value: __atPatchedToString,
                    writable: true,
                    configurable: true
                  });
                }
              } catch(e) {}

              var defProtoGetter = function(proto, prop, getterFn, fnName) {
                if (!proto) return;
                try {
                  __atMask(getterFn, fnName || ('get ' + prop));
                  Object.defineProperty(proto, prop, {
                    get: getterFn,
                    enumerable: true,
                    configurable: true
                  });
                } catch(e) {}
              };

              try {
                var navProto = (typeof Navigator !== 'undefined' && Navigator.prototype) || Object.getPrototypeOf(navigator);
                ['webdriver', 'platform', 'vendor', 'pdfViewerEnabled', 'hardwareConcurrency', 'deviceMemory', 'maxTouchPoints', 'languages', 'language', 'userAgentData', 'connection'].forEach(function(p) {
                  try {
                    if (Object.prototype.hasOwnProperty.call(navigator, p)) {
                      delete navigator[p];
                    }
                  } catch(e) {}
                });
                defProtoGetter(navProto, 'webdriver', function webdriver() { return false; }, 'get webdriver');
                defProtoGetter(navProto, 'platform', function platform() { return 'Linux armv8l'; }, 'get platform');
                defProtoGetter(navProto, 'vendor', function vendor() { return $vendorJson; }, 'get vendor');
                defProtoGetter(navProto, 'pdfViewerEnabled', function pdfViewerEnabled() { return false; }, 'get pdfViewerEnabled');
                defProtoGetter(navProto, 'hardwareConcurrency', function hardwareConcurrency() { return $hardwareConcurrency; }, 'get hardwareConcurrency');
                defProtoGetter(navProto, 'deviceMemory', function deviceMemory() { return $deviceMemoryGb; }, 'get deviceMemory');
                defProtoGetter(navProto, 'maxTouchPoints', function maxTouchPoints() { return 5; }, 'get maxTouchPoints');
                var langsFrozen = Object.freeze([$localeJson, 'en']);
                defProtoGetter(navProto, 'languages', function languages() { return langsFrozen; }, 'get languages');
                defProtoGetter(navProto, 'language', function language() { return $localeJson; }, 'get language');

                var netInfoObj = {
                  effectiveType: '4g',
                  rtt: $netRtt,
                  downlink: $netDownlink,
                  saveData: false,
                  onchange: null
                };
                defProtoGetter(navProto, 'connection', function connection() { return netInfoObj; }, 'get connection');

                var brands = [
                  { brand: $greaseBrandJson, version: $greaseVerJson },
                  { brand: 'Chromium', version: $majorVerJson },
                  { brand: $browserBrandJson, version: $browserMajorJson }
                ];
                var fullBrands = [
                  { brand: $greaseBrandJson, version: $greaseFullJson },
                  { brand: 'Chromium', version: $fullVerJson },
                  { brand: $browserBrandJson, version: $browserFullJson }
                ];
                var getHighEntropyValuesFn = __atMask(function getHighEntropyValues(hints) {
                  return Promise.resolve({
                    architecture: 'arm',
                    bitness: '64',
                    brands: brands,
                    formFactors: ['Mobile'],
                    fullVersionList: fullBrands,
                    mobile: true,
                    model: $modelJson,
                    platform: 'Android',
                    platformVersion: $androidVerJson,
                    uaFullVersion: $browserFullJson,
                    wow64: false
                  });
                }, 'getHighEntropyValues');
                var uaToJsonFn = __atMask(function toJSON() {
                  return { brands: brands, mobile: true, platform: 'Android' };
                }, 'toJSON');
                var uaDataObj = {
                  brands: brands,
                  mobile: true,
                  platform: 'Android',
                  getHighEntropyValues: getHighEntropyValuesFn,
                  toJSON: uaToJsonFn
                };
                defProtoGetter(navProto, 'userAgentData', function userAgentData() { return uaDataObj; }, 'get userAgentData');
              } catch(e) {}

              try {
                if (navigator.mediaDevices && typeof navigator.mediaDevices.enumerateDevices === 'function' && !__atIsPatched(navigator.mediaDevices)) {
                  var mdProto = Object.getPrototypeOf(navigator.mediaDevices);
                  var mediaHashPrefix = $mediaIdPrefix;
                  var syntheticDevices = [
                    { deviceId: 'default', kind: 'audioinput', label: '', groupId: mediaHashPrefix + 'a1' },
                    { deviceId: mediaHashPrefix + 'mic01', kind: 'audioinput', label: '', groupId: mediaHashPrefix + 'a1' },
                    { deviceId: mediaHashPrefix + 'cam01', kind: 'videoinput', label: '', groupId: mediaHashPrefix + 'v1' },
                    { deviceId: 'default', kind: 'audiooutput', label: '', groupId: mediaHashPrefix + 'a2' }
                  ];
                  Object.defineProperty(mdProto, 'enumerateDevices', {
                    value: __atMask(function enumerateDevices() {
                      return Promise.resolve(syntheticDevices.map(function(d) {
                        return {
                          deviceId: d.deviceId,
                          kind: d.kind,
                          label: d.label,
                          groupId: d.groupId,
                          toJSON: function() { return this; }
                        };
                      }));
                    }, 'enumerateDevices'),
                    writable: true,
                    configurable: true
                  });
                  __atMarkPatched(navigator.mediaDevices);
                }
              } catch(e) {}

              try {
                if (navigator.storage && typeof navigator.storage.estimate === 'function' && !__atIsPatched(navigator.storage)) {
                  var stProto = Object.getPrototypeOf(navigator.storage);
                  var origEstimate = navigator.storage.estimate.bind(navigator.storage);
                  Object.defineProperty(stProto, 'estimate', {
                    value: __atMask(function estimate() {
                      return origEstimate().then(function() {
                        return {
                          quota: $storageQuotaMb * 1024 * 1024,
                          usage: $storageUsageKb * 1024
                        };
                      }).catch(function() {
                        return {
                          quota: $storageQuotaMb * 1024 * 1024,
                          usage: $storageUsageKb * 1024
                        };
                      });
                    }, 'estimate'),
                    writable: true,
                    configurable: true
                  });
                  __atMarkPatched(navigator.storage);
                }
              } catch(e) {}

              try {
                var guardRtc = function(propName) {
                  var OrigRtc = window[propName];
                  if (typeof OrigRtc !== 'function' || __atIsPatched(OrigRtc)) return;
                  var isPrivateCand = function(candStr) {
                    if (!candStr) return false;
                    return /\b(10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+|fe80:[0-9a-f:]+)\b/i.test(candStr);
                  };
                  var WrappedRtc = function(cfg, constraints) {
                    var pc = new OrigRtc(cfg, constraints);
                    try {
                      var origAddListener = pc.addEventListener.bind(pc);
                      pc.addEventListener = __atMask(function addEventListener(type, listener, opts) {
                        if (type === 'icecandidate' && typeof listener === 'function') {
                          return origAddListener(type, function(ev) {
                            if (ev && ev.candidate && isPrivateCand(ev.candidate.candidate)) {
                              return listener.call(this, { candidate: null });
                            }
                            return listener.call(this, ev);
                          }, opts);
                        }
                        return origAddListener(type, listener, opts);
                      }, 'addEventListener');
                      var handler = null;
                      Object.defineProperty(pc, 'onicecandidate', {
                        get: function() { return handler; },
                        set: function(fn) {
                          handler = fn;
                          origAddListener('icecandidate', function(ev) {
                            if (typeof handler !== 'function') return;
                            if (ev && ev.candidate && isPrivateCand(ev.candidate.candidate)) {
                              handler.call(pc, { candidate: null });
                            } else {
                              handler.call(pc, ev);
                            }
                          });
                        },
                        configurable: true
                      });
                    } catch(e) {}
                    return pc;
                  };
                  WrappedRtc.prototype = OrigRtc.prototype;
                  __atMask(WrappedRtc, propName);
                  __atMarkPatched(WrappedRtc);
                  window[propName] = WrappedRtc;
                };
                guardRtc('RTCPeerConnection');
                guardRtc('webkitRTCPeerConnection');
              } catch(e) {}

              try {
                if (navigator.permissions && typeof navigator.permissions.query === 'function' && !__atIsPatched(navigator.permissions)) {
                  var origPermQuery = navigator.permissions.query.bind(navigator.permissions);
                  var wrappedPermQuery = __atMask(function query(desc) {
                    return origPermQuery(desc).then(function(status) {
                      if (desc && desc.name === 'notifications' && status && status.state === 'denied') {
                        return { state: 'prompt', onchange: null };
                      }
                      return status;
                    }).catch(function() {
                      return { state: 'prompt', onchange: null };
                    });
                  }, 'query');
                  Object.defineProperty(Object.getPrototypeOf(navigator.permissions), 'query', {
                    value: wrappedPermQuery,
                    writable: true,
                    configurable: true
                  });
                  __atMarkPatched(navigator.permissions);
                }
              } catch(e) {}

              try {
                var sw = $screenWidth;
                var sh = $screenHeight;
                var scrProto = (typeof Screen !== 'undefined' && Screen.prototype) || (window.screen ? Object.getPrototypeOf(window.screen) : null);
                defProtoGetter(scrProto, 'width', function width() { return sw; }, 'get width');
                defProtoGetter(scrProto, 'height', function height() { return sh; }, 'get height');
                defProtoGetter(scrProto, 'availWidth', function availWidth() { return sw; }, 'get availWidth');
                defProtoGetter(scrProto, 'availHeight', function availHeight() { return sh; }, 'get availHeight');
                defProtoGetter(scrProto, 'colorDepth', function colorDepth() { return 24; }, 'get colorDepth');
                defProtoGetter(scrProto, 'pixelDepth', function pixelDepth() { return 24; }, 'get pixelDepth');
                var dprGetter = __atMask(function devicePixelRatio() { return $dpr; }, 'get devicePixelRatio');
                Object.defineProperty(window, 'devicePixelRatio', { get: dprGetter, configurable: true });
                if (window.outerWidth < 300) {
                  Object.defineProperty(window, 'outerWidth', { get: __atMask(function() { return sw; }, 'get outerWidth'), configurable: true });
                  Object.defineProperty(window, 'outerHeight', { get: __atMask(function() { return sh; }, 'get outerHeight'), configurable: true });
                }
              } catch(e) {}

              try {
                var patchGl = function(proto) {
                  if (!proto || !proto.getParameter || __atIsPatched(proto)) return;
                  var orig = proto.getParameter;
                  proto.getParameter = __atMask(function getParameter(p) {
                    if (p === 37445) return $glVendorJson;
                    if (p === 37446) return $glRendererJson;
                    return orig.apply(this, arguments);
                  }, 'getParameter');
                  __atMarkPatched(proto);
                };
                if (typeof WebGLRenderingContext !== 'undefined') patchGl(WebGLRenderingContext.prototype);
                if (typeof WebGL2RenderingContext !== 'undefined') patchGl(WebGL2RenderingContext.prototype);
              } catch(e) {}

              try {
                var seedVal = $combinedSeed;
                var ctx2dProto = typeof CanvasRenderingContext2D !== 'undefined' ? CanvasRenderingContext2D.prototype : null;
                var origGetImageData = ctx2dProto && ctx2dProto.getImageData;
                if (origGetImageData && !__atIsPatched(ctx2dProto)) {
                  ctx2dProto.getImageData = __atMask(function getImageData() {
                    var imgData = origGetImageData.apply(this, arguments);
                    try {
                      if (imgData && imgData.width >= 16 && imgData.height >= 16 && imgData.data && imgData.data.length >= 64) {
                        var d = imgData.data;
                        var uniform = d[0] === d[4] && d[1] === d[5] && d[2] === d[6] && d[0] === d[16] && d[1] === d[17];
                        if (!uniform) {
                          d[0] = d[0] ^ (seedVal & 1);
                          d[4] = d[4] ^ ((seedVal >> 1) & 1);
                          d[8] = d[8] ^ ((seedVal >> 2) & 1);
                        }
                      }
                    } catch(e) {}
                    return imgData;
                  }, 'getImageData');
                  __atMarkPatched(ctx2dProto);
                }
                if (typeof HTMLCanvasElement !== 'undefined' && HTMLCanvasElement.prototype.toDataURL && !__atIsPatched(HTMLCanvasElement.prototype)) {
                  var origToDataURL = HTMLCanvasElement.prototype.toDataURL;
                  HTMLCanvasElement.prototype.toDataURL = __atMask(function toDataURL() {
                    try {
                      if (this.width >= 16 && this.height >= 16 && this.width <= 600 && this.height <= 400) {
                        var c2 = document.createElement('canvas');
                        c2.width = this.width;
                        c2.height = this.height;
                        var g2 = c2.getContext('2d');
                        if (g2) {
                          g2.drawImage(this, 0, 0);
                          var probe = origGetImageData ? origGetImageData.call(g2, 0, 0, Math.min(8, this.width), Math.min(8, this.height)) : null;
                          if (probe && probe.data && probe.data.length >= 32) {
                            var pd = probe.data;
                            var uniform = pd[0] === pd[4] && pd[1] === pd[5] && pd[0] === pd[16];
                            if (!uniform) {
                              pd[0] = pd[0] ^ (seedVal & 1);
                              pd[4] = pd[4] ^ ((seedVal >> 1) & 1);
                              g2.putImageData(probe, 0, 0);
                              return origToDataURL.apply(c2, arguments);
                            }
                          }
                        }
                      }
                    } catch(e) {}
                    return origToDataURL.apply(this, arguments);
                  }, 'toDataURL');
                  __atMarkPatched(HTMLCanvasElement.prototype);
                }
              } catch(e) {}

              try {
                var seedA = (($combinedSeed % 19) + 1) * 1e-7;
                if (typeof AudioBuffer !== 'undefined' && AudioBuffer.prototype.getChannelData && !__atIsPatched(AudioBuffer.prototype)) {
                  var origChannelData = AudioBuffer.prototype.getChannelData;
                  AudioBuffer.prototype.getChannelData = __atMask(function getChannelData() {
                    var arr = origChannelData.apply(this, arguments);
                    try {
                      if (arr && arr.length > 0 && !__atIsPatched(arr)) {
                        arr[0] = arr[0] + seedA;
                        __atMarkPatched(arr);
                      }
                    } catch(e) {}
                    return arr;
                  }, 'getChannelData');
                  __atMarkPatched(AudioBuffer.prototype);
                }
              } catch(e) {}

              try {
                if (typeof Intl !== 'undefined' && Intl.DateTimeFormat && Intl.DateTimeFormat.prototype &&
                    typeof Intl.DateTimeFormat.prototype.resolvedOptions === 'function' &&
                    !__atIsPatched(Intl.DateTimeFormat.prototype)) {
                  var origResolvedOpts = Intl.DateTimeFormat.prototype.resolvedOptions;
                  Intl.DateTimeFormat.prototype.resolvedOptions = __atMask(function resolvedOptions() {
                    var res = origResolvedOpts.apply(this, arguments);
                    try {
                      if (res && typeof res === 'object') {
                        res.timeZone = $timezoneIdJson;
                        if (!res.locale) res.locale = $localeJson;
                      }
                    } catch(e) {}
                    return res;
                  }, 'resolvedOptions');
                  __atMarkPatched(Intl.DateTimeFormat.prototype);
                }
                if (typeof Date !== 'undefined' && Date.prototype && typeof Date.prototype.getTimezoneOffset === 'function' &&
                    !__atIsPatched(Date.prototype)) {
                  Date.prototype.getTimezoneOffset = __atMask(function getTimezoneOffset() {
                    return $utcOffsetMinutes;
                  }, 'getTimezoneOffset');
                  __atMarkPatched(Date.prototype);
                }
              } catch(e) {}
            })();
        """.trimIndent()
    }

    companion object {
        fun greaseBrandForChromeMajor(majorVersion: String): Pair<String, String> {
            val major = majorVersion.toIntOrNull() ?: 134
            return when (major % 3) {
                0 -> "Not(A:Brand" to "99"
                1 -> "Not_A Brand" to "24"
                else -> "Not A(Brand" to "8"
            }
        }
    }
}

object DeviceProfileCatalog {
    // Ordered so each group of 4 consecutive entries (Tab 0, Tab 1, Tab 2, Tab 3 at rotation R)
    // uses 4 distinct OEMs, distinct GPUs, distinct Android versions, and distinct screen metrics.
    val PROFILES: List<SimulatedDeviceProfile> = listOf(
        // Rotation 0
        SimulatedDeviceProfile("Samsung S24", "SM-S921B", "14", 8, 8, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US"),
        SimulatedDeviceProfile("Pixel 8", "Pixel 8", "15", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        SimulatedDeviceProfile("Samsung A54", "SM-A546B", "13", 8, 6, 360, 800, 3.0f, "ARM", "Mali-G68 MP5", "en-GB"),
        SimulatedDeviceProfile("Motorola Edge 50", "motorola edge 50 pro", "14", 8, 12, 412, 915, 2.75f, "Qualcomm", "Adreno (TM) 720", "en-US"),
        // Rotation 1
        SimulatedDeviceProfile("OnePlus 12", "CPH2581", "14", 8, 12, 412, 919, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US"),
        SimulatedDeviceProfile("Samsung S24 FE", "SM-S721B", "15", 8, 8, 384, 832, 2.8125f, "Samsung", "Samsung Xclipse 940", "en-US"),
        SimulatedDeviceProfile("Redmi Note 13", "23129RA5FL", "13", 8, 6, 393, 873, 2.75f, "Qualcomm", "Adreno (TM) 610", "en-GB"),
        SimulatedDeviceProfile("Pixel 9 Pro", "Pixel 9 Pro", "16", 8, 16, 412, 924, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        // Rotation 2
        SimulatedDeviceProfile("Oppo Reno 11", "CPH2599", "14", 8, 8, 360, 800, 3.0f, "ARM", "Mali-G610 MC6", "en-US"),
        SimulatedDeviceProfile("Samsung S23", "SM-S911B", "14", 8, 8, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 740", "en-CA"),
        SimulatedDeviceProfile("Pixel 7", "Pixel 7", "13", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G710 MP7", "en-US"),
        SimulatedDeviceProfile("OnePlus 13", "CPH2653", "15", 8, 12, 412, 919, 3.5f, "Qualcomm", "Adreno (TM) 830", "en-US"),
        // Rotation 3
        SimulatedDeviceProfile("Xiaomi 14", "23127PN0CG", "14", 8, 12, 393, 873, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US"),
        SimulatedDeviceProfile("Nothing Phone 2a", "A142", "14", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G610 MC4", "en-GB"),
        SimulatedDeviceProfile("Samsung S25", "SM-S931B", "15", 8, 12, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 830", "en-US"),
        SimulatedDeviceProfile("Redmi Note 12", "23021RAA2Y", "12", 8, 6, 393, 873, 2.75f, "Qualcomm", "Adreno (TM) 610", "en-US"),
        // Rotation 4
        SimulatedDeviceProfile("Samsung A34", "SM-A346B", "13", 8, 6, 360, 800, 3.0f, "ARM", "Mali-G68 MC4", "en-US"),
        SimulatedDeviceProfile("Vivo V30", "V2318", "14", 8, 8, 384, 854, 2.8125f, "Qualcomm", "Adreno (TM) 720", "en-US"),
        SimulatedDeviceProfile("Pixel 9", "Pixel 9", "15", 8, 12, 412, 924, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        SimulatedDeviceProfile("Realme 12 Pro", "RMX3842", "14", 8, 8, 360, 800, 3.0f, "Qualcomm", "Adreno (TM) 710", "en-GB"),
        // Rotation 5
        SimulatedDeviceProfile("Xiaomi 15", "24129PN74G", "15", 8, 12, 393, 873, 3.0f, "Qualcomm", "Adreno (TM) 830", "en-US"),
        SimulatedDeviceProfile("Pixel 6a", "Pixel 6a", "12", 8, 6, 412, 915, 2.625f, "ARM", "Mali-G78 MP20", "en-US"),
        SimulatedDeviceProfile("OnePlus 11", "CPH2449", "13", 8, 8, 412, 919, 3.5f, "Qualcomm", "Adreno (TM) 740", "en-US"),
        SimulatedDeviceProfile("Samsung M34", "SM-M346B", "14", 8, 6, 360, 800, 3.0f, "ARM", "Mali-G68 MP4", "en-US"),
        // Rotation 6
        SimulatedDeviceProfile("Pixel 8a", "Pixel 8a", "14", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        SimulatedDeviceProfile("POCO X6", "23122PCD1G", "14", 8, 8, 393, 873, 3.0f, "Qualcomm", "Adreno (TM) 710", "en-US"),
        SimulatedDeviceProfile("Samsung S22", "SM-S901E", "12", 8, 8, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 730", "en-GB"),
        SimulatedDeviceProfile("Sony Xperia 1 VI", "XQ-EC54", "14", 8, 12, 390, 844, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US")
    )

    fun profileFor(tabIndex: Int, rotation: Int): SimulatedDeviceProfile {
        val safeTab = tabIndex.coerceAtLeast(0) % 4
        val safeRot = rotation.coerceAtLeast(0)
        // Each of the 4 tabs owns a disjoint 7-device pool so no two tabs ever share a device profile
        val idx = (safeTab + (safeRot * 4)) % PROFILES.size
        return PROFILES[idx]
    }

    fun generateUniqueMacAddress(tabIndex: Int, rotation: Int, nonce: Int = 0): String {
        val safeTab = tabIndex.coerceAtLeast(0) % 4
        // Distinct Locally Administered Unicast (LAA) first octet per tab: 02, 06, 0A, 0E
        val firstOctet = when (safeTab) {
            0 -> 0x02
            1 -> 0x06
            2 -> 0x0A
            else -> 0x0E
        }
        var h = (safeTab + 1L) * 0x45D9F3BL xor
            (rotation.toLong() + 1L) * 0x27D4EB2DL xor
            (nonce.toLong() + 17L) * 0x165667B1L xor
            System.nanoTime()
        fun mixByte(): Int {
            h = h xor (h ushr 15)
            h *= 0x2C1B3C6DL
            h = h xor (h ushr 12)
            return ((h ushr 8) and 0xFFL).toInt()
        }
        val b1 = mixByte()
        val b2 = mixByte()
        val b3 = mixByte()
        val b4 = mixByte()
        val b5 = mixByte()
        return "%02X:%02X:%02X:%02X:%02X:%02X".format(java.util.Locale.US, firstOctet, b1, b2, b3, b4, b5)
    }

    fun macEntropy(macAddress: String): Int {
        var hash = 0x811C9DC5.toInt()
        for (ch in macAddress) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        return hash
    }

    fun extractChromeVersion(context: Context): Pair<String, String> {
        val rawUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        return parseChromeVersionFromUa(rawUa)
    }

    fun parseChromeVersionFromUa(rawUa: String): Pair<String, String> {
        val match = Regex("Chrome/(\\d+)(?:\\.(\\d+\\.\\d+\\.\\d+))?").find(rawUa)
        if (match != null) {
            val major = match.groupValues[1].ifBlank { "134" }
            val tail = match.groupValues[2].ifBlank { "0.0.0" }
            return "$major.$tail" to major
        }
        val fallbackMajor = if (Build.VERSION.SDK_INT >= 34) "134" else "124"
        return "$fallbackMajor.0.0.0" to fallbackMajor
    }

    data class TimezoneLocaleSpec(
        val locale: String,
        val timezoneId: String,
        val utcOffsetMinutes: Int
    )

    data class FreshFingerprintBundle(
        val fingerprintKey: String,
        val tabIndex: Int,
        val deviceProfile: SimulatedDeviceProfile,
        val browserProfile: SimulatedBrowserProfile,
        val macAddress: String,
        val deviceId: String,
        val timezoneId: String,
        val utcOffsetMinutes: Int,
        val canvasNoiseSeed: Int,
        val audioNoiseSeed: Int,
        val sessionSeed: Int
    ) {
        fun buildUserAgent(chromeFullVersion: String): String =
            deviceProfile.buildUserAgent(chromeFullVersion, browserProfile)

        fun shortSummary(): String =
            "${browserProfile.displayName} · ${deviceProfile.id} (${deviceProfile.screenWidth}x${deviceProfile.screenHeight}) · $timezoneId/${deviceProfile.locale} · MAC $macAddress · ID ${deviceId.take(8)}"
    }

    private val TIMEZONE_LOCALE_POOL: List<TimezoneLocaleSpec> = listOf(
        TimezoneLocaleSpec("en-US", "America/New_York", 300),
        TimezoneLocaleSpec("en-US", "America/Chicago", 360),
        TimezoneLocaleSpec("en-US", "America/Denver", 420),
        TimezoneLocaleSpec("en-US", "America/Los_Angeles", 480),
        TimezoneLocaleSpec("en-GB", "Europe/London", 0),
        TimezoneLocaleSpec("en-CA", "America/Toronto", 300),
        TimezoneLocaleSpec("en-CA", "America/Vancouver", 480),
        TimezoneLocaleSpec("en-AU", "Australia/Sydney", -600),
        TimezoneLocaleSpec("en-SG", "Asia/Singapore", -480),
        TimezoneLocaleSpec("en-IE", "Europe/Dublin", 0),
        TimezoneLocaleSpec("en-NZ", "Pacific/Auckland", -720),
        TimezoneLocaleSpec("en-IN", "Asia/Kolkata", -330)
    )

    private val GPU_VARIANTS: List<Pair<String, String>> = listOf(
        "Qualcomm" to "Adreno (TM) 750",
        "Qualcomm" to "Adreno (TM) 740",
        "Qualcomm" to "Adreno (TM) 730",
        "Qualcomm" to "Adreno (TM) 720",
        "Qualcomm" to "Adreno (TM) 710",
        "Qualcomm" to "Adreno (TM) 830",
        "Qualcomm" to "Adreno (TM) 610",
        "ARM" to "Mali-G715-Immortalis MC7",
        "ARM" to "Mali-G720-Immortalis MC12",
        "ARM" to "Mali-G710 MP7",
        "ARM" to "Mali-G610 MC6",
        "ARM" to "Mali-G68 MP5",
        "Samsung" to "Samsung Xclipse 940",
        "Samsung" to "Samsung Xclipse 950"
    )

    private val RESOLUTION_VARIANTS: List<Triple<Int, Int, Float>> = listOf(
        Triple(360, 780, 3.0f),
        Triple(360, 800, 3.0f),
        Triple(384, 832, 2.8125f),
        Triple(384, 854, 2.8125f),
        Triple(390, 844, 3.0f),
        Triple(393, 851, 2.75f),
        Triple(393, 873, 2.75f),
        Triple(412, 892, 2.625f),
        Triple(412, 915, 2.625f),
        Triple(412, 919, 3.0f),
        Triple(412, 924, 3.5f),
        Triple(428, 926, 3.0f)
    )

    private const val MAX_BLACKLIST_SIZE = 20_000
    private val blacklistLock = Any()
    private val blacklistedKeys = LinkedHashSet<String>()
    private val blacklistedMacs = LinkedHashSet<String>()
    private val blacklistedDeviceIds = LinkedHashSet<String>()
    private val blacklistedSignatures = LinkedHashSet<String>()

    private fun recordBounded(set: LinkedHashSet<String>, value: String) {
        if (value.isBlank()) return
        set.add(value)
        while (set.size > MAX_BLACKLIST_SIZE) {
            val oldest = set.firstOrNull() ?: break
            set.remove(oldest)
        }
    }

    private fun buildCompositeSignature(
        device: SimulatedDeviceProfile,
        browser: SimulatedBrowserProfile,
        timezoneId: String,
        canvasNoiseSeed: Int
    ): String =
        "${device.model}|${device.androidVersion}|${device.screenWidth}x${device.screenHeight}|${device.dpr}|${device.glRenderer}|${device.locale}|$timezoneId|${browser.id}|${browser.fullVersionOverride ?: "default"}|$canvasNoiseSeed"

    fun generateRandomDeviceId(): String {
        val rng = java.security.SecureRandom()
        val bytes = ByteArray(8)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02X".format(java.util.Locale.US, it) }
    }

    fun blacklistFingerprint(bundle: FreshFingerprintBundle?) {
        if (bundle == null) return
        synchronized(blacklistLock) {
            recordBounded(blacklistedKeys, bundle.fingerprintKey)
            recordBounded(blacklistedMacs, bundle.macAddress.uppercase(java.util.Locale.US))
            recordBounded(blacklistedDeviceIds, bundle.deviceId.uppercase(java.util.Locale.US))
            recordBounded(
                blacklistedSignatures,
                buildCompositeSignature(bundle.deviceProfile, bundle.browserProfile, bundle.timezoneId, bundle.canvasNoiseSeed)
            )
        }
    }

    fun isBlacklisted(bundle: FreshFingerprintBundle): Boolean = synchronized(blacklistLock) {
        blacklistedKeys.contains(bundle.fingerprintKey) ||
            blacklistedMacs.contains(bundle.macAddress.uppercase(java.util.Locale.US)) ||
            blacklistedDeviceIds.contains(bundle.deviceId.uppercase(java.util.Locale.US)) ||
            blacklistedSignatures.contains(
                buildCompositeSignature(bundle.deviceProfile, bundle.browserProfile, bundle.timezoneId, bundle.canvasNoiseSeed)
            )
    }

    fun isMacBlacklisted(mac: String): Boolean = synchronized(blacklistLock) {
        blacklistedMacs.contains(mac.uppercase(java.util.Locale.US))
    }

    fun isDeviceIdBlacklisted(deviceId: String): Boolean = synchronized(blacklistLock) {
        blacklistedDeviceIds.contains(deviceId.uppercase(java.util.Locale.US))
    }

    fun blacklistSize(): Int = synchronized(blacklistLock) { blacklistedKeys.size }

    fun clearBlacklistForTesting() {
        synchronized(blacklistLock) {
            blacklistedKeys.clear()
            blacklistedMacs.clear()
            blacklistedDeviceIds.clear()
            blacklistedSignatures.clear()
        }
    }

    fun allocateFreshFingerprint(
        tabIndex: Int,
        rotationHint: Int = 0,
        previousBundle: FreshFingerprintBundle? = null
    ): FreshFingerprintBundle {
        if (previousBundle != null) {
            blacklistFingerprint(previousBundle)
        }
        val safeTab = tabIndex.coerceAtLeast(0) % 4
        val rng = java.security.SecureRandom()

        synchronized(blacklistLock) {
            repeat(64) { attempt ->
                val baseProfile = PROFILES[(safeTab + ((rotationHint + attempt) * 4) + rng.nextInt(PROFILES.size / 4) * 4) % PROFILES.size]
                val baseBrowser = BrowserProfileCatalog.browserFor(safeTab, rotationHint + attempt + rng.nextInt(3))
                val tzSpec = TIMEZONE_LOCALE_POOL[rng.nextInt(TIMEZONE_LOCALE_POOL.size)]
                val resSpec = RESOLUTION_VARIANTS[rng.nextInt(RESOLUTION_VARIANTS.size)]
                val gpuSpec = GPU_VARIANTS[rng.nextInt(GPU_VARIANTS.size)]
                val cpuCores = listOf(6, 8, 8, 12)[rng.nextInt(4)]
                val memGb = listOf(6, 8, 12, 16)[rng.nextInt(4)]
                val canvasSeed = rng.nextInt(1_000_000) + 100
                val audioSeed = rng.nextInt(1_000_000) + 100
                val sessionSeed = rng.nextInt(90_000) + 1_000

                val mac = generateUniqueMacAddress(safeTab, rotationHint + attempt, sessionSeed + rng.nextInt(10_000))
                    .uppercase(java.util.Locale.US)
                val deviceId = generateRandomDeviceId()

                val freshDevice = baseProfile.copy(
                    hardwareConcurrency = cpuCores,
                    deviceMemoryGb = memGb,
                    screenWidth = resSpec.first,
                    screenHeight = resSpec.second,
                    dpr = resSpec.third,
                    glVendor = gpuSpec.first,
                    glRenderer = gpuSpec.second,
                    locale = tzSpec.locale
                )

                val signature = buildCompositeSignature(freshDevice, baseBrowser, tzSpec.timezoneId, canvasSeed)
                val key = "%s|%s|%s|%06d".format(java.util.Locale.US, mac, deviceId, signature.hashCode(), sessionSeed)

                val collision = blacklistedKeys.contains(key) ||
                    blacklistedMacs.contains(mac) ||
                    blacklistedDeviceIds.contains(deviceId) ||
                    blacklistedSignatures.contains(signature)

                if (!collision) {
                    return FreshFingerprintBundle(
                        fingerprintKey = key,
                        tabIndex = safeTab,
                        deviceProfile = freshDevice,
                        browserProfile = baseBrowser,
                        macAddress = mac,
                        deviceId = deviceId,
                        timezoneId = tzSpec.timezoneId,
                        utcOffsetMinutes = tzSpec.utcOffsetMinutes,
                        canvasNoiseSeed = canvasSeed,
                        audioNoiseSeed = audioSeed,
                        sessionSeed = sessionSeed
                    )
                }
            }

            // Guaranteed unique fallback via cryptographic nonce
            val baseProfile = profileFor(safeTab, rotationHint + rng.nextInt(7))
            val baseBrowser = BrowserProfileCatalog.browserFor(safeTab, rotationHint + rng.nextInt(3))
            val tzSpec = TIMEZONE_LOCALE_POOL[rng.nextInt(TIMEZONE_LOCALE_POOL.size)]
            val mac = generateUniqueMacAddress(safeTab, rotationHint + 99, rng.nextInt(999_999))
                .uppercase(java.util.Locale.US)
            val deviceId = generateRandomDeviceId()
            val canvasSeed = rng.nextInt(999_999) + 1_000_001
            val sessionSeed = rng.nextInt(90_000) + 10_000
            val key = "%s|%s|%d".format(java.util.Locale.US, mac, deviceId, System.nanoTime())
            return FreshFingerprintBundle(
                fingerprintKey = key,
                tabIndex = safeTab,
                deviceProfile = baseProfile.copy(locale = tzSpec.locale),
                browserProfile = baseBrowser,
                macAddress = mac,
                deviceId = deviceId,
                timezoneId = tzSpec.timezoneId,
                utcOffsetMinutes = tzSpec.utcOffsetMinutes,
                canvasNoiseSeed = canvasSeed,
                audioNoiseSeed = rng.nextInt(999_999) + 1,
                sessionSeed = sessionSeed
            )
        }
    }
}
