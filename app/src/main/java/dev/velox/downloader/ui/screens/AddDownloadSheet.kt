package dev.velox.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.ParsedLinkEntry
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.TaskPriority
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.engine.MetalinkAria2Parser
import dev.velox.downloader.engine.ResolvedAssetItem
import dev.velox.downloader.engine.SiteResolverEngine
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.ui.ProbeUiState
import dev.velox.downloader.ui.SiteResolveUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.veloxTextFieldColors
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddDownloadSheet(
    initialUrl: String?,
    defaultSegments: Int,
    defaultUserAgent: UserAgentPreset,
    availableStorageBytes: Long,
    probeState: ProbeUiState,
    siteResolveState: SiteResolveUiState,
    batchProbeResults: Map<String, ProbeResult>,
    isBatchProbing: Boolean,
    onProbeUrl: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Unit,
    onProbeBatch: (urls: List<String>, userAgent: String, referer: String, cookieHeader: String) -> Unit,
    onResetProbe: () -> Unit,
    onResolveSmartSource: (url: String, userAgent: String) -> Unit,
    onClearSiteResolve: () -> Unit,
    onEnqueueResolvedAssets: (assets: List<ResolvedAssetItem>, segments: Int, priority: TaskPriority) -> Unit,
    onImportFile: () -> Unit,
    onSaveArticleAsPdf: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Unit,
    onScanGalleryAndDocs: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Unit,
    onInspectStream: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Unit,
    onOpenInBrowser: (url: String) -> Unit,
    onSubmit: (
        rawInput: String,
        fileName: String,
        segments: Int,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        expectedChecksum: String,
        priority: TaskPriority,
        mirrorUrls: List<String>,
        allowRawHtml: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var urlText by remember(initialUrl) { mutableStateOf(initialUrl.orEmpty()) }
    var fileNameText by remember { mutableStateOf("") }
    var segments by remember { mutableIntStateOf(defaultSegments.coerceIn(1, 32)) }
    var selectedPriority by remember { mutableStateOf(TaskPriority.NORMAL) }
    var selectedUa by remember { mutableStateOf(defaultUserAgent) }
    var refererText by remember { mutableStateOf("") }
    var cookieText by remember { mutableStateOf("") }
    var checksumText by remember { mutableStateOf("") }
    var mirrorsText by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }

    val parsedAria2 by remember(urlText) {
        derivedStateOf { MetalinkAria2Parser.parseAria2Command(urlText) }
    }
    val parsedCurl by remember(urlText, parsedAria2) {
        derivedStateOf { if (parsedAria2 == null) UrlParser.parseCurlCommand(urlText) else null }
    }
    val parsedMetalink by remember(urlText, parsedAria2, parsedCurl) {
        derivedStateOf {
            if (parsedAria2 == null && parsedCurl == null && MetalinkAria2Parser.looksLikeMetalink(urlText)) {
                MetalinkAria2Parser.parseMetalinkXml(urlText)
            } else emptyList()
        }
    }
    val parsedEntries by remember(urlText, parsedAria2, parsedCurl, parsedMetalink) {
        derivedStateOf {
            when {
                parsedAria2 != null -> listOf(
                    ParsedLinkEntry(
                        url = parsedAria2!!.url,
                        explicitFileName = parsedAria2!!.explicitFileName,
                        expectedChecksum = parsedAria2!!.expectedChecksum
                    )
                )
                parsedCurl != null -> listOf(
                    ParsedLinkEntry(url = parsedCurl!!.url, explicitFileName = parsedCurl!!.explicitFileName)
                )
                parsedMetalink.isNotEmpty() -> MetalinkAria2Parser.toBatchLinkEntries(parsedMetalink)
                else -> UrlParser.parseBatchInput(urlText)
            }
        }
    }

    // Automatically populate headers/checksum/threads when an aria2c or cURL command is pasted
    LaunchedEffect(parsedAria2, parsedCurl) {
        parsedAria2?.let { a ->
            if (a.referer.isNotBlank() && refererText.isBlank()) refererText = a.referer
            if (a.cookieHeader.isNotBlank() && cookieText.isBlank()) cookieText = a.cookieHeader
            if (a.explicitFileName.isNotBlank() && fileNameText.isBlank()) fileNameText = a.explicitFileName
            if (a.expectedChecksum.isNotBlank() && checksumText.isBlank()) checksumText = a.expectedChecksum
            if (a.splitConnections > 0) segments = a.splitConnections.coerceIn(1, 32)
            return@LaunchedEffect
        }
        val c = parsedCurl ?: return@LaunchedEffect
        if (c.referer.isNotBlank() && refererText.isBlank()) refererText = c.referer
        if (c.cookieHeader.isNotBlank() && cookieText.isBlank()) cookieText = c.cookieHeader
        if (c.explicitFileName.isNotBlank() && fileNameText.isBlank()) fileNameText = c.explicitFileName
    }

    // Automatic pre-download file size & metadata probe for single URLs (400ms debounce)
    val singleTargetUrl = if (parsedEntries.size == 1) parsedEntries.first().url else null
    LaunchedEffect(singleTargetUrl, selectedUa, refererText, cookieText) {
        if (singleTargetUrl.isNullOrBlank()) return@LaunchedEffect
        val existingSuccess = (probeState as? ProbeUiState.Success)?.result
        if (existingSuccess != null && existingSuccess.originalUrl == singleTargetUrl) return@LaunchedEffect
        delay(400L)
        val effUa = parsedAria2?.userAgent?.takeIf { it.isNotBlank() }
            ?: parsedCurl?.userAgent?.takeIf { it.isNotBlank() }
            ?: selectedUa.value
        onProbeUrl(singleTargetUrl, effUa, refererText, cookieText)
    }

    LaunchedEffect(probeState) {
        if (probeState is ProbeUiState.Success && !probeState.result.isHtmlPage && fileNameText.isBlank()) {
            fileNameText = probeState.result.suggestedFileName
        }
    }

    val singleProbedSize = (probeState as? ProbeUiState.Success)?.result
        ?.takeIf { !it.isHtmlPage && it.contentLength > 0L }
        ?.contentLength ?: -1L

    val batchKnownTotalBytes = remember(parsedEntries, batchProbeResults) {
        if (parsedEntries.size <= 1) -1L
        else {
            val known = parsedEntries.mapNotNull { batchProbeResults[it.url]?.contentLength?.takeIf { len -> len > 0L } }
            if (known.isEmpty()) -1L else known.sum()
        }
    }

    fun effectiveUserAgent(): String {
        return parsedAria2?.userAgent?.takeIf { it.isNotBlank() }
            ?: parsedCurl?.userAgent?.takeIf { it.isNotBlank() }
            ?: selectedUa.value
    }

    val normalizedNote = remember(singleTargetUrl) {
        singleTargetUrl?.let { SiteResolverEngine.normalizeDirectUrl(it).second }?.takeIf { it.isNotBlank() }
    }
    val canDeepResolve = remember(singleTargetUrl) {
        !singleTargetUrl.isNullOrBlank() && SiteResolverEngine.canResolveSmartSource(singleTargetUrl)
    }

    ModalBottomSheet(
        onDismissRequest = {
            onResetProbe()
            onClearSiteResolve()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.add_sheet_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = VeloxColors.TextPrimary
                    )
                    if (availableStorageBytes > 0L) {
                        Text(
                            text = "${FormatUtils.formatBytes(availableStorageBytes)} free storage",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextTertiary
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val cliTag = when {
                        parsedAria2 != null -> "aria2c"
                        parsedCurl != null -> "cURL"
                        parsedMetalink.isNotEmpty() -> "Metalink"
                        else -> null
                    }
                    if (cliTag != null) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(VeloxColors.EmeraldContainer)
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(13.dp))
                            Text(cliTag, style = MaterialTheme.typography.labelSmall, color = VeloxColors.EmeraldSuccess)
                        }
                    }
                    if (parsedEntries.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(VeloxColors.CyanContainer)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "${parsedEntries.size} link${if (parsedEntries.size == 1) "" else "s"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.CyanPrimary
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            val fieldColors = veloxTextFieldColors()

            OutlinedTextField(
                value = urlText,
                onValueChange = {
                    urlText = it
                    if (probeState !is ProbeUiState.Idle) onResetProbe()
                    if (siteResolveState !is SiteResolveUiState.Idle) onClearSiteResolve()
                },
                label = { Text(stringResource(R.string.add_url_label), color = VeloxColors.TextSecondary) },
                placeholder = { Text(stringResource(R.string.add_url_placeholder), color = VeloxColors.TextTertiary) },
                minLines = 2,
                maxLines = 5,
                shape = RoundedCornerShape(18.dp),
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_url_input")
            )

            if (normalizedNote != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(VeloxColors.EmeraldContainer)
                        .border(0.75.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(16.dp))
                    Text(
                        text = normalizedNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.EmeraldSuccess,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = {
                        val clip = FormatUtils.readClipboardText(context)
                        if (!clip.isNullOrBlank()) {
                            urlText = clip
                            onResetProbe()
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("add_paste_button")
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, tint = VeloxColors.TextPrimary, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(stringResource(R.string.add_paste), color = VeloxColors.TextPrimary)
                }

                OutlinedButton(
                    onClick = onImportFile,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("add_import_txt_button")
                ) {
                    Icon(Icons.Rounded.Description, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Import", color = VeloxColors.TextPrimary, maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        val effUa = effectiveUserAgent()
                        if (parsedEntries.size > 1) {
                            onProbeBatch(parsedEntries.map { it.url }, effUa, refererText, cookieText)
                        } else {
                            val target = parsedEntries.firstOrNull()?.url ?: urlText
                            onProbeUrl(target, effUa, refererText, cookieText)
                        }
                    },
                    enabled = parsedEntries.isNotEmpty() && probeState !is ProbeUiState.Loading && !isBatchProbing,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .weight(1.1f)
                        .height(48.dp)
                        .testTag("add_inspect_button")
                ) {
                    if (probeState is ProbeUiState.Loading || isBatchProbing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = VeloxColors.CyanPrimary
                        )
                    } else {
                        Icon(Icons.Rounded.Radar, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Size", color = VeloxColors.CyanPrimary)
                    }
                }
            }

            if (canDeepResolve && siteResolveState is SiteResolveUiState.Idle) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onResolveSmartSource(singleTargetUrl.orEmpty(), effectiveUserAgent())
                    },
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("add_resolve_smart_source_button")
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Resolve Release Assets / Feed / Playlist", color = VeloxColors.EmeraldSuccess, fontWeight = FontWeight.SemiBold)
                }
            }

            when (val rState = siteResolveState) {
                is SiteResolveUiState.Resolving -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(VeloxColors.ObsidianCard)
                            .border(0.75.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.EmeraldSuccess)
                        Text(rState.label.ifBlank { "Resolving release assets & media links…" }, style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextSecondary)
                    }
                }
                is SiteResolveUiState.Ready -> {
                    val result = rState.result
                    var selectedUrls by remember(result) {
                        mutableStateOf(result.assets.map { it.url }.toSet())
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(VeloxColors.ObsidianCard)
                            .border(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = result.collectionTitle.ifBlank { result.sourceLabel },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = VeloxColors.EmeraldSuccess,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${result.sourceLabel} • ${selectedUrls.size}/${result.assets.size} selected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.TextSecondary
                                )
                            }
                            Text(
                                text = if (selectedUrls.size == result.assets.size) "None" else "All",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        selectedUrls = if (selectedUrls.size == result.assets.size) emptySet()
                                        else result.assets.map { it.url }.toSet()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                        result.assets.take(8).forEach { asset ->
                            val checked = asset.url in selectedUrls
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (checked) VeloxColors.ObsidianElevated else VeloxColors.PitchBlack)
                                    .clickable {
                                        selectedUrls = if (checked) selectedUrls - asset.url else selectedUrls + asset.url
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedUrls = if (it) selectedUrls + asset.url else selectedUrls - asset.url
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = VeloxColors.EmeraldSuccess,
                                        uncheckedColor = VeloxColors.TextTertiary,
                                        checkmarkColor = VeloxColors.PitchBlack
                                    ),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = asset.fileName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = VeloxColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.MiddleEllipsis
                                    )
                                    val subTitle = asset.title.takeIf { it.isNotBlank() && it != asset.fileName }
                                    if (subTitle != null || asset.sizeBytes > 0L) {
                                        Text(
                                            text = listOfNotNull(
                                                asset.sizeBytes.takeIf { it > 0L }?.let { FormatUtils.formatBytes(it) },
                                                subTitle
                                            ).joinToString(" • "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = VeloxColors.TextTertiary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                        if (result.assets.size > 8) {
                            Text(
                                text = "+${result.assets.size - 8} more items included in selection",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextTertiary
                            )
                        }
                        Button(
                            onClick = {
                                val chosen = result.assets.filter { it.url in selectedUrls }
                                onEnqueueResolvedAssets(chosen, segments, selectedPriority)
                            },
                            enabled = selectedUrls.isNotEmpty(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VeloxColors.EmeraldSuccess,
                                contentColor = VeloxColors.PitchBlack
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("add_enqueue_resolved_assets_button")
                        ) {
                            Text("Queue ${selectedUrls.size} Resolved File${if (selectedUrls.size == 1) "" else "s"}", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                is SiteResolveUiState.Error -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(rState.message, style = MaterialTheme.typography.bodySmall, color = VeloxColors.AmberPaused)
                }
                else -> Unit
            }

            // Batch links preview with pre-download per-file & total size readout
            if (parsedEntries.size > 1) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(VeloxColors.ObsidianCard)
                        .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(18.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (batchKnownTotalBytes > 0L) {
                                "Total: ${FormatUtils.formatBytes(batchKnownTotalBytes)}"
                            } else if (isBatchProbing) {
                                "Checking file sizes…"
                            } else {
                                "${parsedEntries.size} links queued"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (batchKnownTotalBytes > 0L) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (!isBatchProbing && batchProbeResults.size < parsedEntries.size.coerceAtMost(25)) {
                            Text(
                                text = "Check all sizes",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.CyanPrimary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        onProbeBatch(parsedEntries.map { it.url }, selectedUa.value, refererText, cookieText)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    parsedEntries.take(4).forEachIndexed { idx, entry ->
                        val probedItem = batchProbeResults[entry.url]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${idx + 1}. ${probedItem?.suggestedFileName ?: UrlParser.extractFileName(entry.url)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when {
                                    probedItem == null -> "--"
                                    probedItem.isHtmlPage -> "Webpage"
                                    probedItem.contentLength > 0L -> FormatUtils.formatBytes(probedItem.contentLength)
                                    else -> "Stream"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (probedItem != null && probedItem.contentLength > 0L) VeloxColors.EmeraldSuccess else VeloxColors.TextTertiary
                            )
                        }
                    }
                    if (parsedEntries.size > 4) {
                        Text(
                            text = "+${parsedEntries.size - 4} more link${if (parsedEntries.size - 4 == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextTertiary
                        )
                    }
                }
            }

            // Live Auto-Probe File Size & Article/Webpage Card
            when (probeState) {
                is ProbeUiState.Loading -> {
                    if (parsedEntries.size == 1) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(VeloxColors.ObsidianCard)
                                .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = VeloxColors.CyanPrimary
                            )
                            Text(
                                text = stringResource(R.string.add_inspecting),
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextSecondary
                            )
                        }
                    }
                }
                is ProbeUiState.Success -> {
                    val res = probeState.result
                    Spacer(modifier = Modifier.height(12.dp))
                    if (res.isHtmlPage) {
                        // Webpage / HTML Article Studio Card
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(VeloxColors.ObsidianCard)
                                .border(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Icon(Icons.Rounded.AutoStories, contentDescription = null, tint = VeloxColors.VioletAccent, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "HTML Webpage / Article",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = VeloxColors.VioletAccent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                if (res.contentLength > 0L) {
                                    Text(
                                        text = FormatUtils.formatBytes(res.contentLength),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.TextSecondary
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.add_html_detected),
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextSecondary
                            )
                            Button(
                                onClick = {
                                    onSaveArticleAsPdf(res.finalUrl, effectiveUserAgent(), refererText, cookieText)
                                },
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = VeloxColors.VioletAccent,
                                    contentColor = VeloxColors.PitchBlack
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("add_article_to_pdf_button")
                            ) {
                                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.article_save_pdf_action), fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    onScanGalleryAndDocs(res.finalUrl, effectiveUserAgent(), refererText, cookieText)
                                },
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("add_scan_gallery_docs_button")
                            ) {
                                Icon(Icons.Rounded.Collections, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Scan Gallery-DL, Docs & PDFBox Studio", color = VeloxColors.EmeraldSuccess, fontWeight = FontWeight.SemiBold)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        onResetProbe()
                                        onOpenInBrowser(res.finalUrl)
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .height(48.dp)
                                        .testTag("add_open_in_browser_button")
                                ) {
                                    Icon(Icons.Rounded.Language, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(stringResource(R.string.add_open_in_browser), color = VeloxColors.CyanPrimary, maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        val trimmedName = fileNameText.trim()
                                        val htmlName = when {
                                            trimmedName.endsWith(".html", true) || trimmedName.endsWith(".htm", true) -> trimmedName
                                            trimmedName.isNotBlank() -> "${trimmedName.substringBeforeLast('.').trim().trim('.').ifBlank { "webpage" }}.html"
                                            else -> {
                                                val base = res.suggestedFileName.substringBeforeLast('.').trim().trim('.')
                                                if (base.isBlank()) "webpage.html" else "$base.html"
                                            }
                                        }
                                        val mirrorList = mirrorsText.lineSequence()
                                            .map { it.trim() }
                                            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
                                            .toList()
                                        onSubmit(
                                            res.finalUrl.ifBlank { urlText.trim() },
                                            htmlName,
                                            1,
                                            effectiveUserAgent(),
                                            refererText,
                                            cookieText,
                                            "",
                                            selectedPriority,
                                            mirrorList,
                                            true
                                        )
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                                    modifier = Modifier
                                        .weight(0.85f)
                                        .height(48.dp)
                                        .testTag("add_raw_html_button")
                                ) {
                                    Icon(Icons.Rounded.Code, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Raw HTML", color = VeloxColors.TextSecondary, maxLines = 1)
                                }
                            }
                        }
                    } else {
                        // Direct File / HLS / LL-HLS / DASH / Live Protocol Detailed Pre-Download Inspector Card
                        val lowSpace = availableStorageBytes > 0L && res.contentLength > 0L && res.contentLength > availableStorageBytes
                        val isStreamOrMedia = res.isAdaptiveStream || res.isLiveProtocol ||
                            res.category == DownloadCategory.VIDEO || res.category == DownloadCategory.AUDIO
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(VeloxColors.ObsidianCard)
                                .border(
                                    1.dp,
                                    when {
                                        lowSpace -> VeloxColors.CoralError.copy(alpha = 0.6f)
                                        res.isLiveProtocol -> VeloxColors.VioletAccent.copy(alpha = 0.48f)
                                        res.supportsRanges || res.isAdaptiveStream -> VeloxColors.EmeraldSuccess.copy(alpha = 0.42f)
                                        else -> VeloxColors.CyanPrimary.copy(alpha = 0.35f)
                                    },
                                    RoundedCornerShape(20.dp)
                                )
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (res.supportsRanges || res.isAdaptiveStream || res.isLiveProtocol) Icons.Rounded.Bolt else Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = when {
                                            res.isLiveProtocol -> VeloxColors.VioletAccent
                                            res.supportsRanges || res.isAdaptiveStream -> VeloxColors.EmeraldSuccess
                                            else -> VeloxColors.SkyGlow
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = res.protocolLabel.ifBlank {
                                            when {
                                                res.isLiveProtocol -> "Live Protocol • FFmpeg"
                                                res.isDashStream -> "DASH • FFmpeg Mux"
                                                res.isHlsStream -> "HLS / LL-HLS • FFmpeg"
                                                res.supportsRanges -> stringResource(R.string.add_range_ready)
                                                else -> stringResource(R.string.add_single_stream)
                                            }
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = when {
                                            res.isLiveProtocol -> VeloxColors.VioletAccent
                                            res.supportsRanges || res.isAdaptiveStream -> VeloxColors.EmeraldSuccess
                                            else -> VeloxColors.SkyGlow
                                        },
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (res.qualityBadge.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(percent = 50))
                                                .background(if (res.isHdr) VeloxColors.AmberContainer else VeloxColors.VioletContainer)
                                                .border(
                                                    1.dp,
                                                    (if (res.isHdr) VeloxColors.AmberPaused else VeloxColors.VioletAccent).copy(alpha = 0.45f),
                                                    RoundedCornerShape(percent = 50)
                                                )
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = res.qualityBadge,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (res.isHdr) VeloxColors.AmberPaused else VeloxColors.VioletAccent,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(percent = 50))
                                            .background(VeloxColors.CyanContainer)
                                            .border(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.38f), RoundedCornerShape(percent = 50))
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                            .testTag("add_probed_file_size_badge")
                                    ) {
                                        Text(
                                            text = when {
                                                res.contentLength > 0L -> FormatUtils.formatBytes(res.contentLength)
                                                res.isLiveProtocol -> "LIVE"
                                                res.isDashStream -> "DASH"
                                                res.isHlsStream -> "HLS"
                                                else -> "Unknown size"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = VeloxColors.CyanPrimary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            // Detailed Pre-Download Spec Grid (Name, Type/Container, Codec, Resolution, Bitrate, Duration)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ProbeSpecPill(
                                    label = "File Type",
                                    value = buildString {
                                        append(res.fileTypeLabel.ifBlank { res.category.label })
                                        if (res.containerFormat.isNotBlank() && !res.fileTypeLabel.contains(res.containerFormat, ignoreCase = true)) {
                                            append(" (${res.containerFormat})")
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                ProbeSpecPill(
                                    label = "Codec",
                                    value = res.codecSummary.ifBlank {
                                        when {
                                            res.isAdaptiveStream -> "Inspect qualities"
                                            res.isLiveProtocol -> "Stream copy"
                                            else -> res.mimeType.substringAfter('/').uppercase().take(18)
                                        }
                                    },
                                    accent = res.codecSummary.isNotBlank(),
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            if (res.resolutionLabel.isNotBlank() || res.bitrateLabel.isNotBlank() || res.durationSeconds > 0.0) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (res.resolutionLabel.isNotBlank()) {
                                        ProbeSpecPill(
                                            label = "Resolution",
                                            value = res.resolutionLabel,
                                            accent = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (res.bitrateLabel.isNotBlank()) {
                                        ProbeSpecPill(
                                            label = "Bitrate",
                                            value = res.bitrateLabel,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (res.durationSeconds > 0.0) {
                                        val totalSec = res.durationSeconds.toLong().coerceAtLeast(0L)
                                        val hrs = totalSec / 3600
                                        val mins = (totalSec % 3600) / 60
                                        val secs = totalSec % 60
                                        val durText = if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs) else "%d:%02d".format(mins, secs)
                                        ProbeSpecPill(
                                            label = "Duration",
                                            value = durText,
                                            modifier = Modifier.weight(0.9f)
                                        )
                                    }
                                }
                            }

                            Text(
                                text = "${res.suggestedFileName} • ${res.mimeType}",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis
                            )

                            if (isStreamOrMedia) {
                                Button(
                                    onClick = {
                                        onInspectStream(res.finalUrl, effectiveUserAgent(), refererText, cookieText)
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = VeloxColors.EmeraldSuccess,
                                        contentColor = VeloxColors.PitchBlack
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("add_choose_quality_button")
                                ) {
                                    Icon(Icons.Rounded.HighQuality, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = when {
                                            res.isAdaptiveStream -> "Choose Quality, Codec, Audio & Format"
                                            res.isLiveProtocol -> "Choose Output Format (MP4 / MKV)"
                                            res.category == DownloadCategory.AUDIO -> "Choose Audio Container (M4A / FLAC / Opus)"
                                            else -> "Quality, Container & Audio Studio"
                                        },
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (lowSpace) {
                                Text(
                                    text = "Not enough free storage (${FormatUtils.formatBytes(availableStorageBytes)} left)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.CoralError
                                )
                            }
                        }
                    }
                }
                is ProbeUiState.Error -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(probeState.message, style = MaterialTheme.typography.bodySmall, color = VeloxColors.CoralError)
                }
                else -> Unit
            }

            if (parsedEntries.size <= 1) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = fileNameText,
                    onValueChange = { fileNameText = it },
                    label = { Text(stringResource(R.string.add_filename_label), color = VeloxColors.TextSecondary) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_filename_input")
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.add_threads_label), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                Text(
                    text = "$segments connection${if (segments == 1) "" else "s"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = VeloxColors.CyanPrimary,
                    fontWeight = FontWeight.Bold
                )
            }

            Slider(
                value = segments.toFloat(),
                onValueChange = { segments = it.roundToInt().coerceIn(1, 32) },
                valueRange = 1f..32f,
                steps = 30,
                colors = SliderDefaults.colors(
                    thumbColor = VeloxColors.CyanPrimary,
                    activeTrackColor = VeloxColors.CyanPrimary,
                    inactiveTrackColor = VeloxColors.ObsidianElevated
                ),
                modifier = Modifier.testTag("add_threads_slider")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.add_advanced_options), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                Icon(
                    imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = VeloxColors.TextSecondary
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Queue Priority", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TaskPriority.entries.forEach { prio ->
                            val isSelected = prio == selectedPriority
                            val activeColor = when (prio) {
                                TaskPriority.HIGH -> VeloxColors.AmberPaused
                                TaskPriority.NORMAL -> VeloxColors.CyanPrimary
                                TaskPriority.LOW -> VeloxColors.TextSecondary
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) activeColor.copy(alpha = 0.16f) else VeloxColors.ObsidianCard)
                                    .border(
                                        1.dp,
                                        if (isSelected) activeColor else VeloxColors.HairlineBorder,
                                        RoundedCornerShape(14.dp)
                                    )
                                    .clickable { selectedPriority = prio }
                                    .testTag("add_priority_${prio.name.lowercase()}")
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = prio.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSelected) activeColor else VeloxColors.TextSecondary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    Text(stringResource(R.string.add_user_agent_label), style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UserAgentPreset.entries.forEach { preset ->
                            val isSelected = preset == selectedUa
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                                    .border(1.dp, if (isSelected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder, RoundedCornerShape(14.dp))
                                    .clickable { selectedUa = preset }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(preset.label, style = MaterialTheme.typography.labelSmall, color = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = refererText,
                        onValueChange = { refererText = it },
                        label = { Text(stringResource(R.string.add_referer_label), color = VeloxColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = cookieText,
                        onValueChange = { cookieText = it },
                        label = { Text(stringResource(R.string.add_cookie_label), color = VeloxColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (parsedEntries.size <= 1) {
                        OutlinedTextField(
                            value = checksumText,
                            onValueChange = { checksumText = it },
                            label = { Text(stringResource(R.string.add_checksum_label), color = VeloxColors.TextSecondary) },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = mirrorsText,
                            onValueChange = { mirrorsText = it },
                            label = { Text("Backup Mirror URLs (Optional, 1 per line)", color = VeloxColors.TextSecondary) },
                            placeholder = { Text("https://mirror2.example.com/file.iso", color = VeloxColors.TextTertiary) },
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(16.dp),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_mirrors_input")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (parsedEntries.size == 1 && (probeState !is ProbeUiState.Success || !probeState.result.isHtmlPage)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onOpenInBrowser(parsedEntries.first().url) },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("add_open_browser_direct_button")
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Browser", color = VeloxColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = {
                            onSaveArticleAsPdf(parsedEntries.first().url, effectiveUserAgent(), refererText, cookieText)
                        },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .weight(1.1f)
                            .height(48.dp)
                            .testTag("add_quick_article_pdf_button")
                    ) {
                        Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = VeloxColors.VioletAccent, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Article → PDF", color = VeloxColors.VioletAccent)
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            Button(
                onClick = {
                    val mirrorList = mirrorsText.lineSequence()
                        .map { it.trim() }
                        .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                        .distinct()
                        .toList()
                    onSubmit(
                        urlText,
                        fileNameText,
                        segments,
                        effectiveUserAgent(),
                        refererText,
                        cookieText,
                        checksumText,
                        selectedPriority,
                        mirrorList,
                        false
                    )
                },
                enabled = parsedEntries.isNotEmpty(),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack,
                    disabledContainerColor = VeloxColors.ObsidianElevated,
                    disabledContentColor = VeloxColors.TextTertiary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("add_start_download_button")
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                val ctaLabel = when {
                    parsedEntries.size > 1 && batchKnownTotalBytes > 0L ->
                        "Download ${parsedEntries.size} Links • ${FormatUtils.formatBytes(batchKnownTotalBytes)}"
                    parsedEntries.size > 1 ->
                        stringResource(R.string.add_start_batch_button, parsedEntries.size)
                    singleProbedSize > 0L ->
                        "Download • ${FormatUtils.formatBytes(singleProbedSize)}"
                    else ->
                        stringResource(R.string.add_start_button)
                }
                Text(
                    text = ctaLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun ProbeSpecPill(
    label: String,
    value: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(VeloxColors.ObsidianElevated)
            .border(
                width = 1.dp,
                color = if (accent) VeloxColors.CyanPrimary.copy(alpha = 0.34f) else VeloxColors.HairlineBorder,
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = VeloxColors.TextTertiary,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = if (accent) VeloxColors.SkyGlow else VeloxColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
