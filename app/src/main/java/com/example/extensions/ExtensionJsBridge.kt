package com.example.extensions

import android.util.Base64
import android.webkit.JavascriptInterface

class ExtensionJsBridge(
    private val tabIndex: Int,
    private val extensionManager: ExtensionManager,
    private val onExtensionLog: ((extId: String, level: String, message: String) -> Unit)? = null
) {
    @JavascriptInterface
    fun storageGet(extId: String, keysJson: String?): String {
        return extensionManager.storageGet(extId, keysJson)
    }

    @JavascriptInterface
    fun storageSet(extId: String, itemsJson: String?): Boolean {
        return extensionManager.storageSet(extId, itemsJson)
    }

    @JavascriptInterface
    fun storageRemove(extId: String, keysJson: String?): Boolean {
        return extensionManager.storageRemove(extId, keysJson)
    }

    @JavascriptInterface
    fun storageClear(extId: String): Boolean {
        return extensionManager.storageClear(extId)
    }

    @JavascriptInterface
    fun sendRuntimeMessage(extId: String, msgJson: String?): String {
        return extensionManager.handleRuntimeMessage(tabIndex, extId, msgJson)
    }

    @Volatile
    private var lastAssetKey: String? = null

    @Volatile
    private var lastAssetBytes: ByteArray? = null

    private fun getCachedOrLoadAsset(extId: String, relPath: String): ByteArray? {
        val key = "$extId:$relPath"
        if (lastAssetKey == key) {
            lastAssetBytes?.let { return it }
        }
        val bytes = extensionManager.readAssetBytes(extId, relPath) ?: return null
        lastAssetKey = key
        lastAssetBytes = bytes
        return bytes
    }

    @JavascriptInterface
    fun readTextAsset(extId: String, relPath: String): String {
        val bytes = getCachedOrLoadAsset(extId, relPath) ?: return ""
        return runCatching { bytes.toString(Charsets.UTF_8) }.getOrDefault("")
    }

    @JavascriptInterface
    fun readAssetMeta(extId: String, relPath: String): String {
        val bytes = getCachedOrLoadAsset(extId, relPath) ?: return """{"ok":false}"""
        val mime = extensionManager.guessMimeType(relPath)
        val chunkSize = CHUNK_RAW_BYTES
        val chunks = if (bytes.isEmpty()) 1 else ((bytes.size + chunkSize - 1) / chunkSize)
        return """{"ok":true,"mime":"$mime","size":${bytes.size},"chunks":$chunks}"""
    }

    @JavascriptInterface
    fun readAssetChunk(extId: String, relPath: String, chunkIndex: Int): String {
        val bytes = getCachedOrLoadAsset(extId, relPath) ?: return ""
        val start = chunkIndex * CHUNK_RAW_BYTES
        if (start < 0 || start >= bytes.size) return ""
        val end = minOf(bytes.size, start + CHUNK_RAW_BYTES)
        val slice = bytes.copyOfRange(start, end)
        return Base64.encodeToString(slice, Base64.NO_WRAP)
    }

    @JavascriptInterface
    fun logEvent(extId: String, level: String, message: String) {
        onExtensionLog?.invoke(extId, level, message)
    }

    companion object {
        private const val CHUNK_RAW_BYTES = 256 * 1024
    }
}
