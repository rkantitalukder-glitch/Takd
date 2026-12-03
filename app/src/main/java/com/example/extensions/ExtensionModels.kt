package com.example.extensions

data class ExtensionContentScript(
    val matches: List<String>,
    val excludeMatches: List<String> = emptyList(),
    val js: List<String> = emptyList(),
    val css: List<String> = emptyList(),
    val runAt: String = "document_idle",
    val allFrames: Boolean = false
)

data class DnrQueryParam(
    val key: String,
    val value: String
)

data class DnrQueryRule(
    val regexFilter: String,
    val resourceTypes: List<String> = emptyList(),
    val addOrReplaceParams: List<DnrQueryParam> = emptyList()
)

data class InstalledExtension(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean = true,
    val defaultPopup: String? = null,
    val iconPath: String? = null,
    val backgroundScript: String? = null,
    val contentScripts: List<ExtensionContentScript> = emptyList(),
    val dnrRules: List<DnrQueryRule> = emptyList(),
    val installDir: String,
    val installedAtIso: String = "",
    val fileCount: Int = 0,
    val totalSizeBytes: Long = 0L
)

data class ExtensionAssetEntry(
    val relativePath: String,
    val sizeBytes: Long,
    val isTextPreviewable: Boolean
)
