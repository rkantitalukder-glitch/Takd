package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.example.ui.theme.AppIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.extensions.ExtensionAssetEntry
import com.example.extensions.ExtensionJsBridge
import com.example.extensions.ExtensionManager
import com.example.extensions.InstalledExtension
import com.example.ui.theme.CyanBright
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanTertiary
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.MidnightDeep
import com.example.ui.theme.MidnightOutline
import com.example.ui.theme.MidnightSurface
import com.example.ui.theme.MidnightSurfaceElevated
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ExtensionsScreen(
    extensions: List<InstalledExtension>,
    extensionManager: ExtensionManager,
    isImporting: Boolean,
    notice: Pair<String, Boolean>?,
    onImportUri: (android.net.Uri, String?) -> Unit,
    onInstallBundledHalper: () -> Unit,
    onToggleExtension: (String, Boolean) -> Unit,
    onRemoveExtension: (String) -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var popupTarget by remember { mutableStateOf<InstalledExtension?>(null) }
    var inspectTarget by remember { mutableStateOf<InstalledExtension?>(null) }
    var removeTarget by remember { mutableStateOf<InstalledExtension?>(null) }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val fileName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            onImportUri(uri, fileName)
        }
    }

    val enabledCount = remember(extensions) { extensions.count { it.enabled } }
    val hasHalper = remember(extensions) {
        extensions.any {
            it.id.contains("captcha", ignoreCase = true) ||
                it.id.contains("halper", ignoreCase = true)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MidnightBg, MidnightDeep))),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Browser Extensions",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Lemur-style MV3/MV2 runtime active across all 4 WebView tabs",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = if (enabledCount > 0) EmeraldContainer.copy(alpha = 0.85f) else MidnightSurfaceElevated,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.border(
                        1.dp,
                        if (enabledCount > 0) EmeraldPrimary.copy(alpha = 0.5f) else MidnightOutline,
                        RoundedCornerShape(10.dp)
                    )
                ) {
                    Text(
                        text = "$enabledCount Active • 4 Tabs",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (enabledCount > 0) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        zipPickerLauncher.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream",
                                "*/*"
                            )
                        )
                    },
                    enabled = !isImporting,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightDeep
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("add_extension_zip_button")
                ) {
                    if (isImporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MidnightDeep
                        )
                    } else {
                        Icon(
                            imageVector = AppIcons.AddCircleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isImporting) "Installing..." else "Add Extension (.zip / .crx)",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }

                if (!hasHalper) {
                    OutlinedButton(
                        onClick = onInstallBundledHalper,
                        enabled = !isImporting,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = CyanBright
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("install_bundled_halper_button")
                    ) {
                        Icon(
                            imageVector = AppIcons.AutoFixHigh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Install Halper")
                    }
                }
            }

            if (notice != null) {
                val (msg, isError) = notice
                Surface(
                    color = if (isError) MaterialTheme.colorScheme.errorContainer else EmeraldContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.55f) else EmeraldPrimary.copy(alpha = 0.5f),
                            RoundedCornerShape(12.dp)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else EmeraldBright,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onDismissNotice) {
                            Icon(
                                imageVector = AppIcons.Close,
                                contentDescription = "Dismiss notice",
                                tint = if (isError) MaterialTheme.colorScheme.onErrorContainer else EmeraldBright,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (extensions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(horizontal = 20.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Extension,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = "No Extensions Installed",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Tap \"Add Extension (.zip / .crx)\" to load any Chrome extension just like Lemur Browser, or restore the built-in Halper Captcha Solver. Enabled extensions inject automatically into all 4 tabs.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(extensions, key = { it.id }) { ext ->
                        ExtensionCard(
                            ext = ext,
                            extensionManager = extensionManager,
                            onToggle = { enabled -> onToggleExtension(ext.id, enabled) },
                            onOpenPopup = { popupTarget = ext },
                            onInspectFiles = { inspectTarget = ext },
                            onRemove = { removeTarget = ext }
                        )
                    }
                }
            }
        }
    }

    popupTarget?.let { ext ->
        ExtensionPopupDialog(
            ext = ext,
            extensionManager = extensionManager,
            onDismiss = { popupTarget = null }
        )
    }

    inspectTarget?.let { ext ->
        ExtensionFilesDialog(
            ext = ext,
            extensionManager = extensionManager,
            onDismiss = { inspectTarget = null }
        )
    }

    removeTarget?.let { ext ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            containerColor = MidnightSurface,
            title = { Text("Remove ${ext.name}?") },
            text = { Text("This deletes the extension files and saved settings from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveExtension(ext.id)
                        removeTarget = null
                    },
                    modifier = Modifier.testTag("confirm_remove_ext_button")
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ExtensionCard(
    ext: InstalledExtension,
    extensionManager: ExtensionManager,
    onToggle: (Boolean) -> Unit,
    onOpenPopup: () -> Unit,
    onInspectFiles: () -> Unit,
    onRemove: () -> Unit
) {
    val iconBitmap by produceState<Bitmap?>(initialValue = null, ext.id, ext.iconPath) {
        value = withContext(Dispatchers.IO) {
            val file = extensionManager.resolveIconFile(ext) ?: return@withContext null
            runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        }
    }

    val cardShape = RoundedCornerShape(16.dp)
    Card(
        colors = CardDefaults.cardColors(containerColor = MidnightSurface),
        shape = cardShape,
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .border(
                1.dp,
                if (ext.enabled) EmeraldPrimary.copy(alpha = 0.5f) else MidnightOutline.copy(alpha = 0.7f),
                cardShape
            )
            .testTag("extension_card_${ext.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(MidnightSurfaceElevated, MidnightSurface)))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MidnightDeep)
                        .border(1.dp, MidnightOutline, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (iconBitmap != null) {
                        Image(
                            bitmap = iconBitmap!!.asImageBitmap(),
                            contentDescription = "${ext.name} icon",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = AppIcons.Extension,
                            contentDescription = "${ext.name} icon",
                            tint = EmeraldBright,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = ext.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Surface(
                            color = CyanContainer.copy(alpha = 0.8f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "v${ext.version}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = CyanBright,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (ext.description.isNotBlank()) {
                        Text(
                            text = ext.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Switch(
                    checked = ext.enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MidnightDeep,
                        checkedTrackColor = EmeraldPrimary
                    ),
                    modifier = Modifier.testTag("ext_toggle_${ext.id}")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MetaChip(
                    label = if (ext.enabled) "4 Tabs Active" else "Paused",
                    bg = if (ext.enabled) EmeraldContainer.copy(alpha = 0.65f) else MidnightDeep,
                    fg = if (ext.enabled) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant
                )
                MetaChip(
                    label = "${ext.contentScripts.size} Script Rule(s)",
                    bg = MidnightDeep,
                    fg = CyanBright
                )
                MetaChip(
                    label = "${ext.fileCount} Files • ${formatSize(ext.totalSizeBytes)}",
                    bg = MidnightDeep,
                    fg = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!ext.defaultPopup.isNullOrBlank()) {
                    Button(
                        onClick = onOpenPopup,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanContainer,
                            contentColor = CyanBright
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("ext_popup_${ext.id}")
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Settings", fontWeight = FontWeight.SemiBold)
                    }
                }

                OutlinedButton(
                    onClick = onInspectFiles,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("ext_files_${ext.id}")
                ) {
                    Icon(
                        imageVector = AppIcons.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Files")
                }

                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("ext_remove_${ext.id}")
                ) {
                    Icon(
                        imageVector = AppIcons.DeleteOutline,
                        contentDescription = "Remove ${ext.name}",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun MetaChip(label: String, bg: Color, fg: Color) {
    Surface(
        color = bg,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.border(1.dp, MidnightOutline.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
@Composable
private fun ExtensionPopupDialog(
    ext: InstalledExtension,
    extensionManager: ExtensionManager,
    onDismiss: () -> Unit
) {
    val popupPath = ext.defaultPopup ?: "popup.html"
    val popupUrl = "https://${ExtensionManager.EXT_ASSETS_HOST}/${ext.id}/${popupPath.trimStart('/')}"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MidnightSurface,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 400.dp)
                .border(1.dp, MidnightOutline, RoundedCornerShape(20.dp))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MidnightSurfaceElevated)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${ext.name} • Popup",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Changes sync live to all 4 tabs",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldBright
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = AppIcons.Close,
                            contentDescription = "Close popup"
                        )
                    }
                }
                HorizontalDivider(color = MidnightOutline.copy(alpha = 0.6f))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                        .background(Color(0xFF1A2432))
                ) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                setBackgroundColor(AndroidColor.parseColor("#1A2432"))
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                addJavascriptInterface(
                                    ExtensionJsBridge(-1, extensionManager),
                                    "__AT_EXT_BRIDGE__"
                                )
                                val bridgeJs = extensionManager.buildPopupChromeBridgeScript(ext)
                                if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)) {
                                    runCatching {
                                        WebViewCompat.addDocumentStartJavaScript(this, bridgeJs, setOf("*"))
                                    }
                                }
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): WebResourceResponse? = extensionManager.interceptRequest(request)

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        view?.evaluateJavascript(bridgeJs, null)
                                    }
                                }
                                loadUrl(popupUrl)
                            }
                        },
                        onRelease = { wv ->
                            wv.stopLoading()
                            wv.destroy()
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionFilesDialog(
    ext: InstalledExtension,
    extensionManager: ExtensionManager,
    onDismiss: () -> Unit
) {
    val files by produceState<List<ExtensionAssetEntry>>(initialValue = emptyList(), ext.id) {
        value = withContext(Dispatchers.IO) { extensionManager.listExtensionFiles(ext.id) }
    }
    var selectedFile by remember { mutableStateOf<ExtensionAssetEntry?>(null) }
    val previewText by produceState<String?>(initialValue = null, ext.id, selectedFile) {
        val target = selectedFile
        value = if (target != null && target.isTextPreviewable) {
            withContext(Dispatchers.IO) { extensionManager.readTextFile(ext.id, target.relativePath) }
        } else {
            null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MidnightSurface,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 620.dp)
                .heightIn(max = 560.dp)
                .border(1.dp, MidnightOutline, RoundedCornerShape(20.dp))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MidnightSurfaceElevated)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedFile?.relativePath ?: "${ext.name} Files (${files.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (selectedFile != null) "Tap Back to return to file list" else "Tap any text/JSON/JS file to inspect",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (selectedFile != null) {
                        TextButton(onClick = { selectedFile = null }) {
                            Text("Back")
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(AppIcons.Close, contentDescription = "Close")
                    }
                }
                HorizontalDivider(color = MidnightOutline.copy(alpha = 0.6f))

                if (selectedFile != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(min = 240.dp, max = 460.dp)
                            .background(MidnightDeep)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = previewText ?: "Binary asset (${formatSize(selectedFile!!.sizeBytes)})",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp
                            ),
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 200.dp, max = 460.dp),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(files, key = { it.relativePath }) { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MidnightDeep.copy(alpha = 0.7f))
                                    .border(1.dp, MidnightOutline.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    .clickable(enabled = entry.isTextPreviewable) { selectedFile = entry }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (entry.isTextPreviewable) AppIcons.Code else AppIcons.InsertDriveFile,
                                        contentDescription = null,
                                        tint = if (entry.isTextPreviewable) CyanBright else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = entry.relativePath,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = formatSize(entry.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format("%.1f MB", mb)
}
