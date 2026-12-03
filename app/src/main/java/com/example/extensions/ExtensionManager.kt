package com.example.extensions

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.automation.WebViewLifecycleManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

class ExtensionManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val rootDir = File(appContext.filesDir, "extensions").apply { mkdirs() }
    private val registryFile = File(rootDir, "registry.json")
    private val seededFlagFile = File(rootDir, ".seeded_v1")

    private val registryLock = Any()
    private val storageLock = Any()
    private val scriptCacheLock = Any()
    @Volatile
    private var cachedDocumentStartScript: String? = null
    @Volatile
    private var cachedDocumentStartRevision: Long = -1L
    private val storageCache = ConcurrentHashMap<String, JSONObject>()
    private val kvStore = ConcurrentHashMap<String, String>()

    private val _extensions = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val extensions: StateFlow<List<InstalledExtension>> = _extensions.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    init {
        loadRegistryFromDisk()
    }

    suspend fun ensureDefaultExtensionsSeeded() {
        withContext(Dispatchers.IO) {
            if (seededFlagFile.exists()) return@withContext
            val hasBundledHalper = runCatching {
                appContext.assets.list("extensions")?.contains("Halper.zip") == true
            }.getOrDefault(false)
            if (hasBundledHalper) {
                runCatching {
                    appContext.assets.open("extensions/Halper.zip").use { input ->
                        installFromStreamInternal(
                            inputStream = input,
                            sourceName = "Halper.zip",
                            defaultEnabled = true
                        )
                    }
                }
            }
            runCatching { seededFlagFile.writeText("1") }
        }
    }

    suspend fun installBundledHalper(): Result<InstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            appContext.assets.open("extensions/Halper.zip").use { input ->
                installFromStreamInternal(
                    inputStream = input,
                    sourceName = "Halper.zip",
                    defaultEnabled = true
                ).getOrThrow()
            }
        }
    }

    suspend fun installFromUri(uri: Uri, displayName: String? = null): Result<InstalledExtension> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Could not open selected archive")
                stream.use { input ->
                    installFromStreamInternal(
                        inputStream = input,
                        sourceName = displayName ?: uri.lastPathSegment ?: "extension.zip",
                        defaultEnabled = true
                    ).getOrThrow()
                }
            }
        }

    private fun installFromStreamInternal(
        inputStream: InputStream,
        sourceName: String?,
        defaultEnabled: Boolean
    ): Result<InstalledExtension> = runCatching {
        val tempArchive = File(appContext.cacheDir, "ext_import_${System.currentTimeMillis()}.tmp")
        val tempExtractDir = File(appContext.cacheDir, "ext_extract_${System.currentTimeMillis()}")
        try {
            tempArchive.outputStream().use { out -> inputStream.copyTo(out) }
            val zipOffset = findZipHeaderOffset(tempArchive)
            if (zipOffset < 0) {
                throw IllegalArgumentException("File is not a valid Chrome .zip or .crx extension archive")
            }

            tempExtractDir.mkdirs()
            val tempRootCanonical = tempExtractDir.canonicalPath + File.separator
            FileInputStream(tempArchive).use { fis ->
                if (zipOffset > 0) {
                    var skipped = 0L
                    while (skipped < zipOffset) {
                        val s = fis.skip(zipOffset - skipped)
                        if (s <= 0) break
                        skipped += s
                    }
                }
                ZipInputStream(fis).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val cleanName = entry.name.replace('\\', '/').trimStart('/')
                        if (cleanName.isNotEmpty() && !cleanName.startsWith("__MACOSX/")) {
                            val outFile = File(tempExtractDir, cleanName)
                            val outCanonical = outFile.canonicalPath
                            if (!outCanonical.startsWith(tempRootCanonical)) {
                                throw SecurityException("Unsafe zip entry path: $cleanName")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                outFile.outputStream().use { out -> zis.copyTo(out) }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            val manifestRoot = locateManifestRoot(tempExtractDir)
                ?: throw IllegalArgumentException("manifest.json not found in archive ($sourceName)")
            val manifestFile = File(manifestRoot, "manifest.json")
            val manifestJson = JSONObject(manifestFile.readText(Charsets.UTF_8))
            val rawName = manifestJson.optString("name", "").trim()
                .ifBlank { File(sourceName ?: "Extension").nameWithoutExtension }
            val extId = buildSafeExtId(rawName)

            val installDir = File(rootDir, extId)
            val existingStorage = File(installDir, "storage_local.json").takeIf { it.exists() }?.readText()
            if (installDir.exists()) {
                installDir.deleteRecursively()
            }
            installDir.mkdirs()
            copyDirectoryContents(manifestRoot, installDir)
            if (!existingStorage.isNullOrBlank()) {
                File(installDir, "storage_local.json").writeText(existingStorage)
            }

            val parsed = parseManifest(extId, manifestJson, installDir, defaultEnabled)
            seedBackgroundDefaultsIfPresent(parsed, installDir)

            synchronized(registryLock) {
                val updated = _extensions.value.filterNot { it.id == parsed.id } + parsed
                _extensions.value = updated
                saveRegistryToDisk(updated)
            }
            bumpRevision()

            val seededStorageFile = File(installDir, "storage_local.json")
            if (!parsed.backgroundScript.isNullOrBlank() && (!seededStorageFile.exists() || seededStorageFile.length() <= 5)) {
                runBackgroundOnInstalledInWebView(parsed)
            }

            parsed
        } finally {
            runCatching { tempArchive.delete() }
            runCatching { tempExtractDir.deleteRecursively() }
        }
    }

    suspend fun toggleExtension(extId: String, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            synchronized(registryLock) {
                val updated = _extensions.value.map { ext ->
                    if (ext.id == extId) ext.copy(enabled = enabled) else ext
                }
                _extensions.value = updated
                saveRegistryToDisk(updated)
            }
            bumpRevision()
        }
    }

    suspend fun removeExtension(extId: String) {
        withContext(Dispatchers.IO) {
            synchronized(registryLock) {
                val target = _extensions.value.firstOrNull { it.id == extId }
                val updated = _extensions.value.filterNot { it.id == extId }
                _extensions.value = updated
                saveRegistryToDisk(updated)
                if (target != null) {
                    runCatching { File(target.installDir).deleteRecursively() }
                } else {
                    runCatching { File(rootDir, extId).deleteRecursively() }
                }
            }
            storageCache.remove(extId)
            kvStore.keys.filter { it.contains(":$extId:") }.forEach { kvStore.remove(it) }
            bumpRevision()
        }
    }

    fun listExtensionFiles(extId: String): List<ExtensionAssetEntry> {
        val ext = _extensions.value.firstOrNull { it.id == extId } ?: return emptyList()
        val baseDir = File(ext.installDir)
        if (!baseDir.exists()) return emptyList()
        val textExts = setOf("json", "js", "mjs", "css", "html", "htm", "txt", "md", "xml", "svg")
        return baseDir.walkTopDown()
            .filter { it.isFile && it.name != "storage_local.json" }
            .map { file ->
                val rel = file.relativeTo(baseDir).path.replace('\\', '/')
                val suffix = file.extension.lowercase(Locale.US)
                ExtensionAssetEntry(
                    relativePath = rel,
                    sizeBytes = file.length(),
                    isTextPreviewable = suffix in textExts
                )
            }
            .sortedBy { it.relativePath }
            .toList()
    }

    fun readTextFile(extId: String, relPath: String, maxChars: Int = 24_000): String? {
        val file = resolveExtensionFile(extId, relPath) ?: return null
        if (!file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.length > maxChars) raw.take(maxChars) + "\n\n... (truncated)" else raw
        }.getOrNull()
    }

    fun resolveIconFile(ext: InstalledExtension): File? {
        val iconRel = ext.iconPath ?: return null
        return resolveExtensionFile(ext.id, iconRel)
    }

    fun readAssetBytes(extId: String, relPath: String): ByteArray? {
        val file = resolveAssetWithFallback(extId, relPath) ?: return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun interceptRequest(request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url ?: return null
        if (!EXT_ASSETS_HOST.equals(url.host, ignoreCase = true)) return null

        val corsHeaders = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
            "Access-Control-Allow-Headers" to "*",
            "Cross-Origin-Resource-Policy" to "cross-origin",
            "Cache-Control" to "no-store"
        )

        if (request.method.equals("OPTIONS", ignoreCase = true)) {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                200,
                "OK",
                corsHeaders,
                ByteArrayInputStream(ByteArray(0))
            )
        }

        val segments = url.pathSegments
        if (segments.size < 2) return notFoundResponse(corsHeaders)
        val extId = segments[0]
        val relPath = segments.drop(1).joinToString("/")
        val file = resolveAssetWithFallback(extId, relPath) ?: return notFoundResponse(corsHeaders)
        val mime = guessMimeType(file.name)
        val encoding = if (isTextMime(mime)) "UTF-8" else null
        return runCatching {
            WebResourceResponse(
                mime,
                encoding,
                200,
                "OK",
                corsHeaders,
                FileInputStream(file)
            )
        }.getOrElse { notFoundResponse(corsHeaders) }
    }

    private fun notFoundResponse(headers: Map<String, String>): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, ByteArrayInputStream(ByteArray(0)))

    private fun resolveAssetWithFallback(extId: String, relPath: String): File? {
        val direct = resolveExtensionFile(extId, relPath)
        if (direct != null && direct.isFile) return direct

        // Some extension popups reference icons/logo.png while packaging icons/icon_128.png
        val clean = relPath.trimStart('/')
        if (clean == "icons/logo.png") {
            val ext = _extensions.value.firstOrNull { it.id == extId }
            val fallbackIcon = ext?.iconPath?.let { resolveExtensionFile(extId, it) }
            if (fallbackIcon != null && fallbackIcon.isFile) return fallbackIcon
            listOf("icons/icon_128.png", "icons/icon_48.png", "icons/icon_32.png").forEach { candidate ->
                resolveExtensionFile(extId, candidate)?.takeIf { it.isFile }?.let { return it }
            }
        }
        return null
    }

    private fun resolveExtensionFile(extId: String, relPath: String): File? {
        val ext = _extensions.value.firstOrNull { it.id == extId }
        val baseDir = if (ext != null) File(ext.installDir) else File(rootDir, extId)
        if (!baseDir.exists()) return null
        val clean = relPath.replace('\\', '/').trimStart('/').substringBefore('?').substringBefore('#')
        if (clean.isBlank()) return null
        val candidate = File(baseDir, clean)
        val baseCanonical = runCatching { baseDir.canonicalPath + File.separator }.getOrNull() ?: return null
        val candCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!candCanonical.startsWith(baseCanonical)) return null
        return candidate
    }

    fun storageGet(extId: String, keysJson: String?): String {
        val store = loadExtensionStorage(extId)
        val result = JSONObject()
        synchronized(storageLock) {
            val raw = keysJson?.trim().orEmpty()
            if (raw.isEmpty() || raw == "null" || raw == "undefined") {
                val keys = store.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    result.put(k, store.opt(k))
                }
            } else if (raw.startsWith("[")) {
                val arr = runCatching { JSONArray(raw) }.getOrNull()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i)
                        if (k.isNotEmpty() && store.has(k)) {
                            result.put(k, store.opt(k))
                        }
                    }
                }
            } else if (raw.startsWith("{")) {
                val defaults = runCatching { JSONObject(raw) }.getOrNull()
                if (defaults != null) {
                    val keys = defaults.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        result.put(k, if (store.has(k)) store.opt(k) else defaults.opt(k))
                    }
                }
            } else {
                val singleKey = raw.trim('"')
                if (singleKey.isNotEmpty() && store.has(singleKey)) {
                    result.put(singleKey, store.opt(singleKey))
                }
            }
        }
        return result.toString()
    }

    fun storageSet(extId: String, itemsJson: String?): Boolean {
        val incoming = runCatching { JSONObject(itemsJson ?: "{}") }.getOrNull() ?: return false
        val store = loadExtensionStorage(extId)
        synchronized(storageLock) {
            val keys = incoming.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                store.put(k, incoming.opt(k))
            }
            persistExtensionStorage(extId, store)
        }
        return true
    }

    fun storageRemove(extId: String, keysJson: String?): Boolean {
        val store = loadExtensionStorage(extId)
        synchronized(storageLock) {
            val raw = keysJson?.trim().orEmpty()
            if (raw.startsWith("[")) {
                val arr = runCatching { JSONArray(raw) }.getOrNull()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        store.remove(arr.optString(i))
                    }
                }
            } else {
                val key = raw.trim('"')
                if (key.isNotEmpty()) store.remove(key)
            }
            persistExtensionStorage(extId, store)
        }
        return true
    }

    fun storageClear(extId: String): Boolean {
        val store = loadExtensionStorage(extId)
        synchronized(storageLock) {
            val keys = store.keys().asSequence().toList()
            keys.forEach { store.remove(it) }
            persistExtensionStorage(extId, store)
        }
        return true
    }

    fun handleRuntimeMessage(tabIndex: Int, extId: String, msgJson: String?): String {
        val msg = runCatching { JSONObject(msgJson ?: "{}") }.getOrNull()
            ?: return """{"status":"error"}"""
        val type = msg.optString("type", "")
        val label = msg.optJSONObject("label")
        return when (type) {
            "KV_SET" -> {
                val key = label?.optString("key", "").orEmpty()
                val tabSpecific = label?.optBoolean("tab_specific", false) == true
                val valAny = label?.opt("value")
                val scopedKey = buildKvKey(tabIndex, extId, key, tabSpecific)
                kvStore[scopedKey] = JSONObject().put("v", valAny ?: JSONObject.NULL).toString()
                """{"status":"success"}"""
            }
            "KV_GET" -> {
                val key = label?.optString("key", "").orEmpty()
                val tabSpecific = label?.optBoolean("tab_specific", false) == true
                val scopedKey = buildKvKey(tabIndex, extId, key, tabSpecific)
                val rawWrapped = kvStore[scopedKey]
                val out = JSONObject().put("status", "success")
                if (rawWrapped != null) {
                    val v = runCatching { JSONObject(rawWrapped).opt("v") }.getOrNull()
                    out.put("value", v ?: JSONObject.NULL)
                }
                out.toString()
            }
            else -> """{"status":"ok"}"""
        }
    }

    private fun buildKvKey(tabIndex: Int, extId: String, key: String, tabSpecific: Boolean): String =
        if (tabSpecific) "t${tabIndex}:$extId:$key" else "global:$extId:$key"

    fun buildDocumentStartScript(): String {
        val rev = _revision.value
        val existing = cachedDocumentStartScript
        if (existing != null && cachedDocumentStartRevision == rev) {
            return existing
        }
        synchronized(scriptCacheLock) {
            val revLocked = _revision.value
            val cachedLocked = cachedDocumentStartScript
            if (cachedLocked != null && cachedDocumentStartRevision == revLocked) {
                return cachedLocked
            }
            val built = buildDocumentStartScriptUncached()
            cachedDocumentStartScript = built
            cachedDocumentStartRevision = revLocked
            return built
        }
    }

    private fun buildDocumentStartScriptUncached(): String {
        val enabledExts = _extensions.value.filter { it.enabled }
        if (enabledExts.isEmpty()) {
            return "(function(){ window.__AT_EXT_BOOTSTRAPPED__ = true; })();"
        }

        val dnrRulesArr = JSONArray()
        enabledExts.forEach { ext ->
            ext.dnrRules.forEach { rule ->
                val paramsArr = JSONArray()
                rule.addOrReplaceParams.forEach { p ->
                    paramsArr.put(JSONObject().put("key", p.key).put("value", p.value))
                }
                dnrRulesArr.put(
                    JSONObject()
                        .put("regexFilter", rule.regexFilter)
                        .put("resourceTypes", JSONArray(rule.resourceTypes))
                        .put("params", paramsArr)
                )
            }
        }

        val sb = StringBuilder(4096)
        sb.appendLine("(function() {")
        sb.appendLine("  var __atBootSym = typeof Symbol === 'function' ? Symbol.for('__at_ext_boot_v2') : null;")
        sb.appendLine("  if (__atBootSym ? window[__atBootSym] : window.__AT_EXT_BOOTSTRAPPED__) return;")
        sb.appendLine("  if (__atBootSym) { try { Object.defineProperty(window, __atBootSym, { value: true, configurable: true }); } catch(e) {} } else { try { Object.defineProperty(window, '__AT_EXT_BOOTSTRAPPED__', { value: true, enumerable: false, configurable: true }); } catch(e) {} }")
        sb.appendLine("  var __EXT_HOST = 'https://$EXT_ASSETS_HOST/';")
        sb.appendLine("  var __DNR_RULES = ${dnrRulesArr};")
        sb.appendLine(COMMON_BOOTSTRAP_JS)

        enabledExts.forEach { ext ->
            val extIdQuoted = JSONObject.quote(ext.id)
            val extNameQuoted = JSONObject.quote(ext.name)
            val extVerQuoted = JSONObject.quote(ext.version)
            ext.contentScripts.forEach { cs ->
                val inlineJsBuilder = StringBuilder()
                val lazyJsPaths = mutableListOf<String>()
                cs.js.forEach { relJs ->
                    val file = resolveExtensionFile(ext.id, relJs)
                    if (file != null && file.isFile) {
                        if (file.length() > LAZY_SCRIPT_THRESHOLD_BYTES) {
                            lazyJsPaths.add(relJs)
                        } else {
                            inlineJsBuilder.append("\n/* ").append(relJs).append(" */\n")
                            inlineJsBuilder.append(file.readText(Charsets.UTF_8))
                            inlineJsBuilder.append("\n")
                        }
                    }
                }
                val cssBuilder = StringBuilder()
                cs.css.forEach { relCss ->
                    val file = resolveExtensionFile(ext.id, relCss)
                    if (file != null && file.isFile) {
                        cssBuilder.append(file.readText(Charsets.UTF_8)).append("\n")
                    }
                }
                if (inlineJsBuilder.isNotEmpty() || lazyJsPaths.isNotEmpty() || cssBuilder.isNotEmpty()) {
                    val matchesJson = JSONArray(cs.matches).toString()
                    val excludesJson = JSONArray(cs.excludeMatches).toString()
                    val lazyJsJson = JSONArray(lazyJsPaths).toString()
                    val runAtQuoted = JSONObject.quote(cs.runAt)
                    val allFrames = cs.allFrames
                    val cssQuoted = JSONObject.quote(cssBuilder.toString())

                    sb.appendLine("  __scheduleContentScript({")
                    sb.appendLine("    extId: $extIdQuoted,")
                    sb.appendLine("    extName: $extNameQuoted,")
                    sb.appendLine("    extVersion: $extVerQuoted,")
                    sb.appendLine("    matches: $matchesJson,")
                    sb.appendLine("    excludeMatches: $excludesJson,")
                    sb.appendLine("    runAt: $runAtQuoted,")
                    sb.appendLine("    allFrames: $allFrames,")
                    sb.appendLine("    cssText: $cssQuoted,")
                    sb.appendLine("    lazyJs: $lazyJsJson,")
                    sb.appendLine("    exec: function(chrome) {")
                    sb.append(inlineJsBuilder)
                    sb.appendLine("\n    }")
                    sb.appendLine("  });")
                }
            }
        }
        sb.appendLine("})();")
        return sb.toString()
    }

    fun buildPopupChromeBridgeScript(ext: InstalledExtension): String {
        val extIdQuoted = JSONObject.quote(ext.id)
        val extNameQuoted = JSONObject.quote(ext.name)
        val extVerQuoted = JSONObject.quote(ext.version)
        return """
            (function() {
              if (window.__AT_EXT_POPUP_BRIDGE__) return;
              window.__AT_EXT_POPUP_BRIDGE__ = true;
              var __EXT_HOST = 'https://$EXT_ASSETS_HOST/';
              var __DNR_RULES = [];
              $COMMON_BOOTSTRAP_JS
              window.chrome = __createChromeApi($extIdQuoted, $extNameQuoted, $extVerQuoted);
            })();
        """.trimIndent()
    }

    private fun seedBackgroundDefaultsIfPresent(ext: InstalledExtension, installDir: File) {
        val bgPath = ext.backgroundScript ?: return
        val bgFile = resolveExtensionFile(ext.id, bgPath) ?: return
        if (!bgFile.isFile) return
        val storeFile = File(installDir, "storage_local.json")
        if (storeFile.exists() && storeFile.length() > 5) return

        // Fast static seed for known Halper/Chrome extension defaults block if present
        val code = runCatching { bgFile.readText(Charsets.UTF_8) }.getOrDefault("")
        val regex = Regex("""const\s+defaults\s*=\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL)
        val match = regex.find(code)
        if (match != null) {
            val objCandidate = "{" + match.groupValues[1] + "}"
            val parsedDefaults = runCatching { JSONObject(objCandidate) }.getOrNull()
            if (parsedDefaults != null && parsedDefaults.length() > 0) {
                storageSet(ext.id, parsedDefaults.toString())
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun runBackgroundOnInstalledInWebView(ext: InstalledExtension) {
        val bgRel = ext.backgroundScript ?: return
        val bgFile = resolveExtensionFile(ext.id, bgRel) ?: return
        if (!bgFile.isFile) return
        val bgJs = runCatching { bgFile.readText(Charsets.UTF_8) }.getOrNull() ?: return

        Handler(Looper.getMainLooper()).post {
            runCatching {
                val wv = WebView(appContext)
                wv.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.addJavascriptInterface(ExtensionJsBridge(-1, this), "__AT_EXT_BRIDGE__")
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? = interceptRequest(request)

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: android.webkit.RenderProcessGoneDetail?
                    ): Boolean {
                        WebViewLifecycleManager.destroyWebView(view, rendererAlreadyGone = true)
                        return true
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (WebViewLifecycleManager.isDestroyed(view)) return
                        val extIdQuoted = JSONObject.quote(ext.id)
                        val extNameQuoted = JSONObject.quote(ext.name)
                        val extVerQuoted = JSONObject.quote(ext.version)
                        val runner = """
                            (function() {
                              var __EXT_HOST = 'https://$EXT_ASSETS_HOST/';
                              var __DNR_RULES = [];
                              $COMMON_BOOTSTRAP_JS
                              var __listeners = [];
                              var chrome = __createChromeApi($extIdQuoted, $extNameQuoted, $extVerQuoted);
                              chrome.runtime.onInstalled = {
                                addListener: function(fn) { if (typeof fn === 'function') __listeners.push(fn); }
                              };
                              chrome.tabs = {
                                create: function() {},
                                query: function(_, cb) { if (cb) cb([]); return Promise.resolve([]); }
                              };
                              (function(chrome) {
                                $bgJs
                              })(chrome);
                              for (var i = 0; i < __listeners.length; i++) {
                                try { __listeners[i]({ reason: 'install' }); } catch(e) {}
                              }
                            })();
                        """.trimIndent()
                        runCatching { view?.evaluateJavascript(runner, null) }
                        Handler(Looper.getMainLooper()).postDelayed({
                            WebViewLifecycleManager.destroyWebView(wv)
                        }, 1200L)
                    }
                }
                wv.loadDataWithBaseURL("https://$EXT_ASSETS_HOST/${ext.id}/", "<!doctype html><html><body></body></html>", "text/html", "utf-8", null)
            }
        }
    }

    private fun loadExtensionStorage(extId: String): JSONObject {
        return storageCache.getOrPut(extId) {
            val file = File(File(rootDir, extId), "storage_local.json")
            if (file.exists()) {
                runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
            } else {
                JSONObject()
            }
        }
    }

    private fun persistExtensionStorage(extId: String, obj: JSONObject) {
        val dir = File(rootDir, extId).apply { mkdirs() }
        runCatching {
            File(dir, "storage_local.json").writeText(obj.toString(2), Charsets.UTF_8)
        }
    }

    private fun loadRegistryFromDisk() {
        synchronized(registryLock) {
            if (!registryFile.exists()) {
                _extensions.value = emptyList()
                return
            }
            val arr = runCatching { JSONArray(registryFile.readText(Charsets.UTF_8)) }.getOrNull()
                ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val ext = extensionFromJson(obj) ?: continue
                    if (File(ext.installDir, "manifest.json").exists()) {
                        add(ext)
                    }
                }
            }
            _extensions.value = list
        }
    }

    private fun saveRegistryToDisk(list: List<InstalledExtension>) {
        val arr = JSONArray()
        list.forEach { arr.put(extensionToJson(it)) }
        runCatching { registryFile.writeText(arr.toString(2), Charsets.UTF_8) }
    }

    private fun bumpRevision() {
        synchronized(scriptCacheLock) {
            cachedDocumentStartScript = null
            cachedDocumentStartRevision = -1L
        }
        _revision.value = _revision.value + 1L
    }

    private fun parseManifest(
        extId: String,
        manifest: JSONObject,
        installDir: File,
        defaultEnabled: Boolean
    ): InstalledExtension {
        val name = manifest.optString("name", extId).trim().ifBlank { extId }
        val version = manifest.optString("version", "1.0.0")
        val description = manifest.optString("description", "")

        val actionObj = manifest.optJSONObject("action") ?: manifest.optJSONObject("browser_action")
        val defaultPopup = actionObj?.optString("default_popup", "")?.takeIf { it.isNotBlank() }

        val iconsObj = manifest.optJSONObject("icons")
        val iconPath = iconsObj?.let { icons ->
            listOf("128", "96", "64", "48", "32", "16")
                .mapNotNull { key -> icons.optString(key, "").takeIf { it.isNotBlank() } }
                .firstOrNull { File(installDir, it.trimStart('/')).isFile }
                ?: icons.keys().asSequence().map { icons.optString(it) }.firstOrNull { it.isNotBlank() }
        }

        val bgObj = manifest.optJSONObject("background")
        val backgroundScript = bgObj?.optString("service_worker", "")?.takeIf { it.isNotBlank() }
            ?: bgObj?.optJSONArray("scripts")?.optString(0)?.takeIf { it.isNotBlank() }

        val contentScripts = buildList {
            val csArr = manifest.optJSONArray("content_scripts")
            if (csArr != null) {
                for (i in 0 until csArr.length()) {
                    val cs = csArr.optJSONObject(i) ?: continue
                    val matches = jsonArrayToList(cs.optJSONArray("matches"))
                    if (matches.isEmpty()) continue
                    add(
                        ExtensionContentScript(
                            matches = matches,
                            excludeMatches = jsonArrayToList(cs.optJSONArray("exclude_matches")),
                            js = jsonArrayToList(cs.optJSONArray("js")),
                            css = jsonArrayToList(cs.optJSONArray("css")),
                            runAt = cs.optString("run_at", "document_idle"),
                            allFrames = cs.optBoolean("all_frames", false)
                        )
                    )
                }
            }
        }

        val dnrRules = buildList {
            val dnr = manifest.optJSONObject("declarative_net_request")
            val resources = dnr?.optJSONArray("rule_resources")
            if (resources != null) {
                for (i in 0 until resources.length()) {
                    val res = resources.optJSONObject(i) ?: continue
                    if (!res.optBoolean("enabled", true)) continue
                    val path = res.optString("path", "").trimStart('/')
                    if (path.isBlank()) continue
                    val ruleFile = File(installDir, path)
                    if (!ruleFile.isFile) continue
                    val rulesArr = runCatching { JSONArray(ruleFile.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
                    for (r in 0 until rulesArr.length()) {
                        val ruleObj = rulesArr.optJSONObject(r) ?: continue
                        val action = ruleObj.optJSONObject("action") ?: continue
                        if (action.optString("type") != "redirect") continue
                        val paramsArr = action.optJSONObject("redirect")
                            ?.optJSONObject("transform")
                            ?.optJSONObject("queryTransform")
                            ?.optJSONArray("addOrReplaceParams") ?: continue
                        val params = buildList {
                            for (p in 0 until paramsArr.length()) {
                                val pObj = paramsArr.optJSONObject(p) ?: continue
                                val k = pObj.optString("key", "")
                                val v = pObj.optString("value", "")
                                if (k.isNotEmpty()) add(DnrQueryParam(k, v))
                            }
                        }
                        val condition = ruleObj.optJSONObject("condition")
                        val regex = condition?.optString("regexFilter", "").orEmpty()
                        val resTypes = jsonArrayToList(condition?.optJSONArray("resourceTypes"))
                        if (regex.isNotBlank() && params.isNotEmpty()) {
                            add(DnrQueryRule(regexFilter = regex, resourceTypes = resTypes, addOrReplaceParams = params))
                        }
                    }
                }
            }
        }

        var fileCount = 0
        var totalSize = 0L
        installDir.walkTopDown().filter { it.isFile && it.name != "storage_local.json" }.forEach {
            fileCount++
            totalSize += it.length()
        }

        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        return InstalledExtension(
            id = extId,
            name = name,
            version = version,
            description = description,
            enabled = defaultEnabled,
            defaultPopup = defaultPopup,
            iconPath = iconPath,
            backgroundScript = backgroundScript,
            contentScripts = contentScripts,
            dnrRules = dnrRules,
            installDir = installDir.absolutePath,
            installedAtIso = iso,
            fileCount = fileCount,
            totalSizeBytes = totalSize
        )
    }

    private fun extensionToJson(ext: InstalledExtension): JSONObject {
        val csArr = JSONArray()
        ext.contentScripts.forEach { cs ->
            csArr.put(
                JSONObject()
                    .put("matches", JSONArray(cs.matches))
                    .put("excludeMatches", JSONArray(cs.excludeMatches))
                    .put("js", JSONArray(cs.js))
                    .put("css", JSONArray(cs.css))
                    .put("runAt", cs.runAt)
                    .put("allFrames", cs.allFrames)
            )
        }
        val dnrArr = JSONArray()
        ext.dnrRules.forEach { r ->
            val paramsArr = JSONArray()
            r.addOrReplaceParams.forEach { p ->
                paramsArr.put(JSONObject().put("key", p.key).put("value", p.value))
            }
            dnrArr.put(
                JSONObject()
                    .put("regexFilter", r.regexFilter)
                    .put("resourceTypes", JSONArray(r.resourceTypes))
                    .put("addOrReplaceParams", paramsArr)
            )
        }
        return JSONObject()
            .put("id", ext.id)
            .put("name", ext.name)
            .put("version", ext.version)
            .put("description", ext.description)
            .put("enabled", ext.enabled)
            .put("defaultPopup", ext.defaultPopup ?: "")
            .put("iconPath", ext.iconPath ?: "")
            .put("backgroundScript", ext.backgroundScript ?: "")
            .put("contentScripts", csArr)
            .put("dnrRules", dnrArr)
            .put("installDir", ext.installDir)
            .put("installedAtIso", ext.installedAtIso)
            .put("fileCount", ext.fileCount)
            .put("totalSizeBytes", ext.totalSizeBytes)
    }

    private fun extensionFromJson(obj: JSONObject): InstalledExtension? {
        val id = obj.optString("id", "")
        if (id.isBlank()) return null
        val csArr = obj.optJSONArray("contentScripts") ?: JSONArray()
        val contentScripts = buildList {
            for (i in 0 until csArr.length()) {
                val c = csArr.optJSONObject(i) ?: continue
                add(
                    ExtensionContentScript(
                        matches = jsonArrayToList(c.optJSONArray("matches")),
                        excludeMatches = jsonArrayToList(c.optJSONArray("excludeMatches")),
                        js = jsonArrayToList(c.optJSONArray("js")),
                        css = jsonArrayToList(c.optJSONArray("css")),
                        runAt = c.optString("runAt", "document_idle"),
                        allFrames = c.optBoolean("allFrames", false)
                    )
                )
            }
        }
        val dnrArr = obj.optJSONArray("dnrRules") ?: JSONArray()
        val dnrRules = buildList {
            for (i in 0 until dnrArr.length()) {
                val d = dnrArr.optJSONObject(i) ?: continue
                val pArr = d.optJSONArray("addOrReplaceParams") ?: JSONArray()
                val params = buildList {
                    for (p in 0 until pArr.length()) {
                        val po = pArr.optJSONObject(p) ?: continue
                        add(DnrQueryParam(po.optString("key"), po.optString("value")))
                    }
                }
                add(
                    DnrQueryRule(
                        regexFilter = d.optString("regexFilter"),
                        resourceTypes = jsonArrayToList(d.optJSONArray("resourceTypes")),
                        addOrReplaceParams = params
                    )
                )
            }
        }
        return InstalledExtension(
            id = id,
            name = obj.optString("name", id),
            version = obj.optString("version", "1.0.0"),
            description = obj.optString("description", ""),
            enabled = obj.optBoolean("enabled", true),
            defaultPopup = obj.optString("defaultPopup", "").takeIf { it.isNotBlank() },
            iconPath = obj.optString("iconPath", "").takeIf { it.isNotBlank() },
            backgroundScript = obj.optString("backgroundScript", "").takeIf { it.isNotBlank() },
            contentScripts = contentScripts,
            dnrRules = dnrRules,
            installDir = obj.optString("installDir", File(rootDir, id).absolutePath),
            installedAtIso = obj.optString("installedAtIso", ""),
            fileCount = obj.optInt("fileCount", 0),
            totalSizeBytes = obj.optLong("totalSizeBytes", 0L)
        )
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) add(s)
            }
        }
    }

    private fun locateManifestRoot(extractDir: File): File? {
        if (File(extractDir, "manifest.json").isFile) return extractDir
        val subDirs = extractDir.listFiles()?.filter { it.isDirectory && it.name != "__MACOSX" }.orEmpty()
        if (subDirs.size == 1 && File(subDirs[0], "manifest.json").isFile) {
            return subDirs[0]
        }
        return extractDir.walkTopDown().maxDepth(3).firstOrNull { it.isFile && it.name == "manifest.json" }?.parentFile
    }

    private fun copyDirectoryContents(src: File, dst: File) {
        src.walkTopDown().forEach { file ->
            val rel = file.relativeTo(src).path
            if (rel.isEmpty()) return@forEach
            val target = File(dst, rel)
            if (file.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                file.inputStream().use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun findZipHeaderOffset(file: File): Long {
        val buf = ByteArray(minOf(file.length(), 128 * 1024L).toInt())
        FileInputStream(file).use { fis ->
            val read = fis.read(buf)
            if (read < 4) return -1L
            // Plain ZIP starts with PK\x03\x04
            if (buf[0] == 0x50.toByte() && buf[1] == 0x4B.toByte() && buf[2] == 0x03.toByte() && buf[3] == 0x04.toByte()) {
                return 0L
            }
            // CRX2/CRX3 starts with Cr24 -> scan for embedded PK\x03\x04
            for (i in 0..(read - 4)) {
                if (buf[i] == 0x50.toByte() && buf[i + 1] == 0x4B.toByte() && buf[i + 2] == 0x03.toByte() && buf[i + 3] == 0x04.toByte()) {
                    return i.toLong()
                }
            }
        }
        return -1L
    }

    private fun buildSafeExtId(rawName: String): String {
        val slug = rawName.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(36)
        return slug.ifBlank { "ext_${System.currentTimeMillis()}" }
    }

    fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "wasm" -> "application/wasm"
        "ort", "onnx", "tflite", "bin" -> "application/octet-stream"
        "js", "mjs" -> "application/javascript"
        "css" -> "text/css"
        "html", "htm" -> "text/html"
        "json" -> "application/json"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }

    private fun isTextMime(mime: String): Boolean =
        mime.startsWith("text/") || mime == "application/javascript" || mime == "application/json" || mime == "image/svg+xml"

    companion object {
        const val EXT_ASSETS_HOST = "ext-assets.autotask"
        private const val LAZY_SCRIPT_THRESHOLD_BYTES = 24 * 1024L

        @Volatile
        private var instance: ExtensionManager? = null

        fun getInstance(context: Context): ExtensionManager {
            return instance ?: synchronized(this) {
                instance ?: ExtensionManager(context.applicationContext).also { instance = it }
            }
        }

        private val COMMON_BOOTSTRAP_JS = """
            var __extPatchedSet = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
            function __extMaskNative(fn, name) {
              try {
                if (typeof fn === 'function') {
                  Object.defineProperty(fn, 'toString', {
                    value: function toString() { return 'function ' + (name || '') + '() { [native code] }'; },
                    writable: true,
                    configurable: true
                  });
                }
              } catch(e) {}
              return fn;
            }
            function __applyDnrTransforms(urlStr) {
              if (!urlStr || typeof urlStr !== 'string' || !__DNR_RULES || !__DNR_RULES.length) return urlStr;
              var out = urlStr;
              for (var i = 0; i < __DNR_RULES.length; i++) {
                var rule = __DNR_RULES[i];
                try {
                  var re = new RegExp(rule.regexFilter);
                  if (re.test(out)) {
                    var u = new URL(out, window.location.href);
                    for (var p = 0; p < rule.params.length; p++) {
                      u.searchParams.set(rule.params[p].key, rule.params[p].value);
                    }
                    out = u.toString();
                  }
                } catch(e) {}
              }
              return out;
            }
            try {
              if (window !== window.top && __DNR_RULES && __DNR_RULES.length) {
                var curUrl = window.location.href;
                var nextUrl = __applyDnrTransforms(curUrl);
                if (nextUrl && nextUrl !== curUrl) {
                  window.location.replace(nextUrl);
                  return;
                }
              }
            } catch(e) {}
            try {
              var __dnrHookSym = typeof Symbol === 'function' ? Symbol.for('__at_dnr_v2') : null;
              var __alreadyDnr = __dnrHookSym ? window[__dnrHookSym] : false;
              if (!__alreadyDnr && __DNR_RULES && __DNR_RULES.length) {
                if (__dnrHookSym) {
                  try { Object.defineProperty(window, __dnrHookSym, { value: true, configurable: true }); } catch(e) {}
                }
                var desc = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'src');
                if (desc && desc.set && !(__extPatchedSet && __extPatchedSet.has(desc.set))) {
                  var wrappedSrcSet = __extMaskNative(function set(val) {
                    return desc.set.call(this, __applyDnrTransforms(String(val || '')));
                  }, 'set src');
                  if (__extPatchedSet) __extPatchedSet.add(wrappedSrcSet);
                  Object.defineProperty(HTMLIFrameElement.prototype, 'src', {
                    configurable: true,
                    enumerable: desc.enumerable,
                    get: desc.get,
                    set: wrappedSrcSet
                  });
                }
                var origSetAttr = Element.prototype.setAttribute;
                if (origSetAttr && !(__extPatchedSet && __extPatchedSet.has(origSetAttr))) {
                  var wrappedSetAttr = __extMaskNative(function setAttribute(name, value) {
                    if (this && this.tagName === 'IFRAME' && String(name).toLowerCase() === 'src') {
                      value = __applyDnrTransforms(String(value || ''));
                    }
                    return origSetAttr.call(this, name, value);
                  }, 'setAttribute');
                  if (__extPatchedSet) __extPatchedSet.add(wrappedSetAttr);
                  Element.prototype.setAttribute = wrappedSetAttr;
                }
              }
            } catch(e) {}
            try {
              var __fetchHookSym = typeof Symbol === 'function' ? Symbol.for('__at_fetch_v2') : null;
              var __alreadyFetch = __fetchHookSym ? window[__fetchHookSym] : false;
              if (!__alreadyFetch && typeof window.fetch === 'function') {
                if (__fetchHookSym) {
                  try { Object.defineProperty(window, __fetchHookSym, { value: true, configurable: true }); } catch(e) {}
                }
                var __origFetch = window.fetch;
                var __serveExtAsset = async function(url, input, init) {
                  try {
                    var res = await __origFetch.call(window, input, init);
                    if (res && res.ok) return res;
                  } catch(_) {}
                  var rest = url.slice(__EXT_HOST.length);
                  var slash = rest.indexOf('/');
                  if (slash > 0 && window.__AT_EXT_BRIDGE__) {
                    var extId = rest.slice(0, slash);
                    var relPath = rest.slice(slash + 1);
                    var metaRaw = window.__AT_EXT_BRIDGE__.readAssetMeta(extId, relPath);
                    var meta = JSON.parse(metaRaw || '{"ok":false}');
                    if (meta && meta.ok) {
                      var parts = [];
                      var totalLen = 0;
                      for (var c = 0; c < meta.chunks; c++) {
                        var b64 = window.__AT_EXT_BRIDGE__.readAssetChunk(extId, relPath, c);
                        var bin = atob(b64 || '');
                        var arr = new Uint8Array(bin.length);
                        for (var j = 0; j < bin.length; j++) arr[j] = bin.charCodeAt(j);
                        parts.push(arr);
                        totalLen += arr.length;
                      }
                      var combined = new Uint8Array(totalLen);
                      var offset = 0;
                      for (var k = 0; k < parts.length; k++) {
                        combined.set(parts[k], offset);
                        offset += parts[k].length;
                      }
                      return new Response(combined, {
                        status: 200,
                        statusText: 'OK',
                        headers: new Headers({ 'Content-Type': meta.mime || 'application/octet-stream' })
                      });
                    }
                  }
                  return new Response('', { status: 404, statusText: 'Not Found' });
                };
                window.fetch = __extMaskNative(function fetch(input, init) {
                  var url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                  if (url && url.indexOf(__EXT_HOST) === 0) {
                    return __serveExtAsset(url, input, init);
                  }
                  return __origFetch.apply(this, arguments);
                }, 'fetch');
              }
            } catch(e) {}
            function __matchPattern(pat, urlStr) {
              if (!pat || !urlStr) return false;
              if (pat === '<all_urls>') return /^https?:\/\//i.test(urlStr);
              try {
                var m = pat.match(/^(\*|https?|file|ftp):\/\/([^\/]+)(\/.*)$/i);
                if (!m) return false;
                var schemePat = m[1].toLowerCase();
                var hostPat = m[2].toLowerCase();
                var pathPat = m[3];
                var u = new URL(urlStr);
                var uScheme = u.protocol.replace(':', '').toLowerCase();
                if (schemePat === '*') {
                  if (uScheme !== 'http' && uScheme !== 'https') return false;
                } else if (uScheme !== schemePat) {
                  return false;
                }
                var uHost = u.hostname.toLowerCase();
                if (hostPat !== '*') {
                  if (hostPat.indexOf('*.') === 0) {
                    var baseHost = hostPat.slice(2);
                    if (uHost !== baseHost && !uHost.endsWith('.' + baseHost)) return false;
                  } else if (uHost !== hostPat) {
                    return false;
                  }
                }
                var pathRegexStr = '^' + pathPat.replace(/[.+?^{}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*') + '$';
                var fullPath = u.pathname + u.search;
                return new RegExp(pathRegexStr).test(fullPath) || new RegExp(pathRegexStr).test(u.pathname);
              } catch(e) {
                return false;
              }
            }
            function __matchesAny(list, urlStr) {
              if (!list || !list.length) return false;
              for (var i = 0; i < list.length; i++) {
                if (__matchPattern(list[i], urlStr)) return true;
              }
              return false;
            }
            function __createChromeApi(extId, extName, extVersion) {
              var msgListeners = [];
              var storageArea = {
                get: function(keys, cb) {
                  var p = new Promise(function(resolve) {
                    var raw = '{}';
                    try {
                      if (window.__AT_EXT_BRIDGE__) {
                        raw = window.__AT_EXT_BRIDGE__.storageGet(extId, JSON.stringify(keys === undefined ? null : keys));
                      }
                    } catch(e) {}
                    var parsed = {};
                    try { parsed = JSON.parse(raw || '{}'); } catch(e) {}
                    if (typeof cb === 'function') { try { cb(parsed); } catch(e) {} }
                    resolve(parsed);
                  });
                  return p;
                },
                set: function(items, cb) {
                  return new Promise(function(resolve) {
                    try {
                      if (window.__AT_EXT_BRIDGE__) {
                        window.__AT_EXT_BRIDGE__.storageSet(extId, JSON.stringify(items || {}));
                      }
                    } catch(e) {}
                    if (typeof cb === 'function') { try { cb(); } catch(e) {} }
                    resolve();
                  });
                },
                remove: function(keys, cb) {
                  return new Promise(function(resolve) {
                    try {
                      if (window.__AT_EXT_BRIDGE__) {
                        window.__AT_EXT_BRIDGE__.storageRemove(extId, JSON.stringify(keys));
                      }
                    } catch(e) {}
                    if (typeof cb === 'function') { try { cb(); } catch(e) {} }
                    resolve();
                  });
                },
                clear: function(cb) {
                  return new Promise(function(resolve) {
                    try {
                      if (window.__AT_EXT_BRIDGE__) {
                        window.__AT_EXT_BRIDGE__.storageClear(extId);
                      }
                    } catch(e) {}
                    if (typeof cb === 'function') { try { cb(); } catch(e) {} }
                    resolve();
                  });
                }
              };
              return {
                runtime: {
                  id: extId,
                  lastError: null,
                  getURL: function(path) {
                    return __EXT_HOST + extId + '/' + String(path || '').replace(/^\/+/, '');
                  },
                  getManifest: function() {
                    return { name: extName, version: extVersion, manifest_version: 3 };
                  },
                  sendMessage: function(msg, cb) {
                    return new Promise(function(resolve) {
                      var res = { status: 'ok' };
                      try {
                        if (window.__AT_EXT_BRIDGE__) {
                          var raw = window.__AT_EXT_BRIDGE__.sendRuntimeMessage(extId, JSON.stringify(msg || {}));
                          res = JSON.parse(raw || '{"status":"ok"}');
                        }
                      } catch(e) {}
                      if (typeof cb === 'function') { try { cb(res); } catch(e) {} }
                      resolve(res);
                    });
                  },
                  onMessage: {
                    addListener: function(fn) { if (typeof fn === 'function') msgListeners.push(fn); }
                  },
                  onInstalled: {
                    addListener: function() {}
                  }
                },
                storage: {
                  local: storageArea,
                  sync: storageArea,
                  onChanged: { addListener: function() {} }
                },
                permissions: {
                  contains: function(_, cb) {
                    if (typeof cb === 'function') cb(true);
                    return Promise.resolve(true);
                  },
                  request: function(_, cb) {
                    if (typeof cb === 'function') cb(true);
                    return Promise.resolve(true);
                  }
                },
                i18n: {
                  getMessage: function(k) { return k || ''; },
                  getUILanguage: function() { return 'en-US'; }
                }
              };
            }
            function __injectCssText(cssText) {
              if (!cssText) return;
              var attach = function() {
                var target = document.head || document.documentElement;
                if (!target) return false;
                var st = document.createElement('style');
                st.textContent = cssText;
                target.appendChild(st);
                return true;
              };
              if (!attach()) {
                document.addEventListener('DOMContentLoaded', attach, { once: true });
              }
            }
            function __scheduleContentScript(cfg) {
              var curUrl = window.location.href || '';
              if (!curUrl || curUrl === 'about:blank' || curUrl.indexOf('https://localhost/') === 0) return;
              if (!cfg.allFrames && window !== window.top) return;
              if (!__matchesAny(cfg.matches, curUrl)) return;
              if (__matchesAny(cfg.excludeMatches, curUrl)) return;
              var chromeApi = __createChromeApi(cfg.extId, cfg.extName, cfg.extVersion);
              var invoke = function() {
                try {
                  __injectCssText(cfg.cssText);
                  if (cfg.lazyJs && cfg.lazyJs.length && window.__AT_EXT_BRIDGE__ && window.__AT_EXT_BRIDGE__.readTextAsset) {
                    for (var i = 0; i < cfg.lazyJs.length; i++) {
                      var lazyCode = window.__AT_EXT_BRIDGE__.readTextAsset(cfg.extId, cfg.lazyJs[i]);
                      if (lazyCode && lazyCode.length > 0) {
                        var runner = new Function('chrome', lazyCode);
                        runner(chromeApi);
                      }
                    }
                  }
                  cfg.exec(chromeApi);
                } catch(e) {
                  try {
                    if (window.__AT_EXT_BRIDGE__) {
                      window.__AT_EXT_BRIDGE__.logEvent(cfg.extId, 'error', String(e && e.message || e));
                    }
                  } catch(_) {}
                }
              };
              if (cfg.runAt === 'document_start') {
                invoke();
              } else if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', function() { setTimeout(invoke, 0); }, { once: true });
              } else {
                setTimeout(invoke, 0);
              }
            }
        """.trimIndent()
    }
}
