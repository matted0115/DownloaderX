package dev.velox.downloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.BrowserBookmark
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.ui.components.CategoryIconBadge
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.roundToInt

private enum class DetectedFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGES("Images"),
    FILES("Files")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserStartPage(
    bookmarks: List<BrowserBookmark>,
    recentHistory: List<BrowserHistoryEntity>,
    ephemeralMode: Boolean,
    browserDataBytes: Long,
    isWideScreen: Boolean,
    onOpenUrl: (String) -> Unit,
    onOpenHistorySheet: () -> Unit,
    onShredBrowserData: () -> Unit,
    onPasteAndGo: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = if (isWideScreen) 14.dp else 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = if (isWideScreen) 720.dp else 480.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Downloader",
                    style = if (isWideScreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                    color = VeloxColors.TextPrimary
                )
                Text(
                    text = "X",
                    style = if (isWideScreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                    color = VeloxColors.CyanPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(VeloxColors.ObsidianElevated)
                        .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(percent = 50))
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text("Browser", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Read and browse websites cleanly without floating overlays. Capture direct files, LL-HLS, DASH, RTMP/RTSP, WebRTC streams, full-resolution galleries, Blobs, and PDF articles.",
                style = MaterialTheme.typography.bodyMedium,
                color = VeloxColors.TextSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Zero-Data Ephemeral Shield Pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(VeloxColors.ObsidianCard)
                    .border(
                        1.dp,
                        if (ephemeralMode) VeloxColors.EmeraldSuccess.copy(alpha = 0.38f) else VeloxColors.HairlineBorder,
                        RoundedCornerShape(18.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = if (ephemeralMode) VeloxColors.EmeraldSuccess else VeloxColors.TextSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                    Column {
                        Text(
                            text = if (ephemeralMode) "Zero-Data Ephemeral Mode" else "Standard Browser Session",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (ephemeralMode) VeloxColors.EmeraldSuccess else VeloxColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (ephemeralMode) {
                                "No cache or cookies • Lightweight history kept • ${FormatUtils.formatBytes(browserDataBytes)}"
                            } else {
                                "Session data: ${FormatUtils.formatBytes(browserDataBytes)}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(VeloxColors.ObsidianElevated)
                        .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(percent = 50))
                        .clickable(onClick = onShredBrowserData)
                        .testTag("browser_start_shred_button")
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.CleaningServices, contentDescription = "Shred browser data", tint = VeloxColors.CyanPrimary, modifier = Modifier.size(14.dp))
                    Text("Shred", style = MaterialTheme.typography.labelSmall, color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BrowserCapabilityChip(Icons.Rounded.HighQuality, "LL-HLS • DASH • RTMP", VeloxColors.CyanPrimary)
                BrowserCapabilityChip(Icons.Rounded.PhotoLibrary, "Full-Res Gallery", VeloxColors.EmeraldSuccess)
                BrowserCapabilityChip(Icons.Rounded.PictureAsPdf, "Article → PDF", VeloxColors.VioletAccent)
            }

            Spacer(modifier = Modifier.height(if (isWideScreen) 16.dp else 20.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onPasteAndGo,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VeloxColors.CyanPrimary,
                        contentColor = VeloxColors.PitchBlack
                    ),
                    modifier = Modifier
                        .weight(1.35f)
                        .height(50.dp)
                        .testTag("browser_paste_go_button")
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Paste & Go", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onOpenHistorySheet,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(0.95f)
                        .height(50.dp)
                        .testTag("browser_start_history_button")
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = VeloxColors.TextPrimary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("History", color = VeloxColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                }
            }

            if (recentHistory.isNotEmpty()) {
                Spacer(modifier = Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent Sites",
                        style = MaterialTheme.typography.titleSmall,
                        color = VeloxColors.TextSecondary
                    )
                    Text(
                        text = "See all (${recentHistory.size})",
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.CyanPrimary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onOpenHistorySheet)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    recentHistory.take(4).forEach { item ->
                        OneUiSurfaceCard(
                            containerColor = VeloxColors.ObsidianCard,
                            cornerRadius = 18.dp,
                            onClick = { onOpenUrl(item.url) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = null,
                                    tint = VeloxColors.TextTertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = VeloxColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = item.host.ifBlank { item.url },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.TextTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (bookmarks.isNotEmpty()) {
                Spacer(modifier = Modifier.height(if (isWideScreen) 14.dp else 18.dp))
                val cols = if (isWideScreen) 4 else 2
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    bookmarks.chunked(cols).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEach { bm ->
                                OneUiSurfaceCard(
                                    containerColor = VeloxColors.ObsidianCard,
                                    cornerRadius = 20.dp,
                                    onClick = { onOpenUrl(bm.url) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(13.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Bookmark,
                                            contentDescription = null,
                                            tint = VeloxColors.CyanPrimary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = bm.title,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = VeloxColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = FormatUtils.hostFromUrl(bm.url),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = VeloxColors.TextTertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                            repeat(cols - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserCapabilityChip(icon: ImageVector, label: String, tint: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(VeloxColors.ObsidianCard)
            .border(1.dp, tint.copy(alpha = 0.28f), RoundedCornerShape(percent = 50))
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetectedResourcesSheet(
    sniffedList: List<SniffedResource>,
    defaultSegments: Int,
    onProbeResourceSize: suspend (SniffedResource) -> ProbeResult?,
    onSelectResource: (SniffedResource, ProbeResult?) -> Unit,
    onInspectStream: (SniffedResource) -> Unit,
    onQuickDownload: (SniffedResource, Int, ProbeResult?) -> Unit,
    onBatchDownload: (List<SniffedResource>, Map<String, ProbeResult>, Int) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var activeFilter by remember { mutableStateOf(DetectedFilter.ALL) }
    val resolvedProbes = remember { mutableStateMapOf<String, ProbeResult>() }
    var probingUrls by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedUrls by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Automatically probe missing file sizes in parallel so users always see exact sizes before downloading
    LaunchedEffect(sniffedList.size) {
        val toProbe = sniffedList.filter { !it.isStream && it.contentLength <= 0L && it.url !in resolvedProbes }.take(24)
        if (toProbe.isEmpty()) return@LaunchedEffect
        probingUrls = toProbe.map { it.url }.toSet()
        val gate = Semaphore(4)
        coroutineScope {
            toProbe.map { res ->
                async {
                    gate.withPermit {
                        val probed = onProbeResourceSize(res)
                        if (probed != null) {
                            resolvedProbes[res.url] = probed
                        }
                        probingUrls = probingUrls - res.url
                    }
                }
            }.awaitAll()
        }
    }

    val filteredList = remember(sniffedList.toList(), activeFilter) {
        when (activeFilter) {
            DetectedFilter.ALL -> sniffedList.toList()
            DetectedFilter.VIDEO -> sniffedList.filter { it.category == DownloadCategory.VIDEO || it.isStream }
            DetectedFilter.AUDIO -> sniffedList.filter { it.category == DownloadCategory.AUDIO }
            DetectedFilter.IMAGES -> sniffedList.filter { it.category == DownloadCategory.IMAGE }
            DetectedFilter.FILES -> sniffedList.filter {
                !it.isStream &&
                    it.category != DownloadCategory.VIDEO &&
                    it.category != DownloadCategory.AUDIO &&
                    it.category != DownloadCategory.IMAGE
            }
        }
    }

    val selectedResources = filteredList.filter { it.url in selectedUrls }
    val selectedKnownBytes = selectedResources.mapNotNull { res ->
        val len = resolvedProbes[res.url]?.contentLength?.takeIf { it > 0L } ?: res.contentLength.takeIf { it > 0L }
        len
    }.sum()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_detected_sheet_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = VeloxColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (filteredList.size > 1) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    selectedUrls = if (selectedUrls.size == filteredList.size) {
                                        emptySet()
                                    } else {
                                        filteredList.map { it.url }.toSet()
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = "Select all", tint = VeloxColors.CyanPrimary, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (selectedUrls.size == filteredList.size) "None" else "All",
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.CyanPrimary
                            )
                        }
                    }
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelLarge,
                        color = VeloxColors.TextSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onClearAll)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Filter Pills
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(DetectedFilter.entries, key = { it.name }) { filter ->
                    val count = when (filter) {
                        DetectedFilter.ALL -> sniffedList.size
                        DetectedFilter.VIDEO -> sniffedList.count { it.category == DownloadCategory.VIDEO || it.isStream }
                        DetectedFilter.AUDIO -> sniffedList.count { it.category == DownloadCategory.AUDIO }
                        DetectedFilter.IMAGES -> sniffedList.count { it.category == DownloadCategory.IMAGE }
                        DetectedFilter.FILES -> sniffedList.count {
                            !it.isStream &&
                                it.category != DownloadCategory.VIDEO &&
                                it.category != DownloadCategory.AUDIO &&
                                it.category != DownloadCategory.IMAGE
                        }
                    }
                    val selected = filter == activeFilter
                    if (filter == DetectedFilter.ALL || count > 0 || selected) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianCard)
                                .border(0.75.dp, if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder, RoundedCornerShape(percent = 50))
                                .clickable { activeFilter = filter }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "${filter.label} ($count)",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) VeloxColors.PitchBlack else VeloxColors.TextSecondary,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                items(filteredList, key = { it.url }) { resource ->
                    val probed = resolvedProbes[resource.url]
                    val resolvedLength = probed?.contentLength?.takeIf { it > 0L } ?: resource.contentLength
                    val isChecking = resource.url in probingUrls
                    val isChecked = resource.url in selectedUrls
                    val displayName = probed?.suggestedFileName?.takeIf {
                        resource.fileName.startsWith("download_") || resource.fileName.endsWith(".bin")
                    } ?: resource.fileName

                    OneUiSurfaceCard(
                        containerColor = if (isChecked) VeloxColors.CyanContainer else VeloxColors.ObsidianCard,
                        borderColor = if (isChecked) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                        cornerRadius = 20.dp,
                        onClick = { onSelectResource(resource, probed) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    selectedUrls = if (checked) selectedUrls + resource.url else selectedUrls - resource.url
                                },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = VeloxColors.CyanPrimary,
                                    checkmarkColor = VeloxColors.PitchBlack,
                                    uncheckedColor = VeloxColors.TextTertiary
                                )
                            )
                            CategoryIconBadge(category = resource.category)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = VeloxColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.MiddleEllipsis
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    // Pre-download File Size / Stream Type Pill
                                    val sizeTag = when {
                                        resolvedLength > 0L -> FormatUtils.formatBytes(resolvedLength)
                                        resource.isLiveProtocol -> CategoryClassifier.protocolBadgeForUrl(resource.url)
                                        resource.isDash -> "DASH A+V"
                                        resource.isStream -> "HLS / LL-HLS"
                                        isChecking -> "Checking…"
                                        else -> "Unknown size"
                                    }
                                    val sizeColor = when {
                                        resolvedLength > 0L -> VeloxColors.CyanPrimary
                                        resource.isLiveProtocol -> VeloxColors.VioletAccent
                                        resource.isStream -> VeloxColors.EmeraldSuccess
                                        else -> VeloxColors.TextTertiary
                                    }
                                    Text(
                                        text = sizeTag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = sizeColor,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    val typeOrCodec = listOfNotNull(
                                        probed?.qualityBadge?.takeIf { it.isNotBlank() },
                                        probed?.codecSummary?.takeIf { it.isNotBlank() }
                                            ?: resource.mediaHint.takeIf { it.isNotBlank() }
                                            ?: probed?.fileTypeLabel?.takeIf { it.isNotBlank() }
                                            ?: CategoryClassifier.describeFileType(displayName, resource.mimeType),
                                        probed?.bitrateLabel?.takeIf { it.isNotBlank() }
                                    ).joinToString(" • ")
                                    Text("•", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                                    Text(
                                        text = typeOrCodec,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (probed?.codecSummary?.isNotBlank() == true || probed?.qualityBadge?.isNotBlank() == true) VeloxColors.SkyGlow else VeloxColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = buildString {
                                        if (resource.isPopupCapture) append("Pop-up • ")
                                        append(FormatUtils.hostFromUrl(resource.url))
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.TextTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(if (resource.isStream) VeloxColors.EmeraldSuccess else VeloxColors.CyanPrimary)
                                    .clickable {
                                        if (resource.isStream) {
                                            onInspectStream(resource)
                                        } else {
                                            onQuickDownload(resource, defaultSegments, probed)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (resource.isStream) Icons.Rounded.HighQuality else Icons.Rounded.Download,
                                    contentDescription = if (resource.isStream) "Choose quality for $displayName" else "Download $displayName",
                                    tint = VeloxColors.PitchBlack,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (selectedResources.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        onBatchDownload(selectedResources, resolvedProbes.toMap(), defaultSegments)
                    },
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VeloxColors.CyanPrimary,
                        contentColor = VeloxColors.PitchBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("detected_batch_download_button")
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    val sizeSuffix = if (selectedKnownBytes > 0L) " • ${FormatUtils.formatBytes(selectedKnownBytes)}" else ""
                    Text(
                        text = "Download ${selectedResources.size} Selected$sizeSuffix",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CapturedDownloadSheet(
    captured: SniffedResource,
    initialProbe: ProbeResult?,
    availableStorageBytes: Long,
    defaultSegments: Int,
    onProbeResourceSize: suspend (SniffedResource) -> ProbeResult?,
    onInspectStream: () -> Unit,
    onConfirm: (fileName: String, segments: Int, resolvedProbe: ProbeResult?) -> Unit,
    onDismiss: () -> Unit
) {
    var resolvedProbe by remember(captured.url) { mutableStateOf(initialProbe) }
    var isProbingSize by remember(captured.url) { mutableStateOf(initialProbe == null && captured.contentLength <= 0L && !captured.isStream) }
    var editableName by remember(captured.url) {
        mutableStateOf(
            initialProbe?.suggestedFileName?.takeIf {
                captured.fileName.startsWith("download_") || captured.fileName.endsWith(".bin")
            } ?: captured.fileName
        )
    }
    var segments by remember(captured.url) { mutableIntStateOf(defaultSegments.coerceIn(1, 32)) }

    // Automatically resolve file size BEFORE downloading whenever unknown
    LaunchedEffect(captured.url) {
        if (resolvedProbe == null && !captured.isStream) {
            isProbingSize = true
            val probed = onProbeResourceSize(captured)
            if (probed != null) {
                resolvedProbe = probed
                if (editableName.startsWith("download_") || editableName.endsWith(".bin")) {
                    editableName = probed.suggestedFileName
                }
            }
            isProbingSize = false
        }
    }

    val knownLength = resolvedProbe?.contentLength?.takeIf { it > 0L } ?: captured.contentLength
    val supportsRanges = resolvedProbe?.supportsRanges ?: false
    val lowSpace = availableStorageBytes > 0L && knownLength > 0L && knownLength > availableStorageBytes

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryIconBadge(category = resolvedProbe?.category ?: captured.category)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (captured.isPopupCapture) "Pop-up Download Caught" else stringResource(R.string.browser_captured_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = FormatUtils.hostFromUrl(captured.url),
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Detailed Pre-Download File Inspector Card (Size, File Type, Protocol, Codec, Resolution)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(VeloxColors.ObsidianCard)
                    .border(
                        1.dp,
                        if (lowSpace) VeloxColors.CoralError.copy(alpha = 0.55f) else VeloxColors.CyanPrimary.copy(alpha = 0.32f),
                        RoundedCornerShape(20.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("File Size", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                        Spacer(modifier = Modifier.height(2.dp))
                        if (isProbingSize) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = VeloxColors.CyanPrimary)
                                Text("Inspecting size & codec…", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                            }
                        } else {
                            Text(
                                text = when {
                                    knownLength > 0L -> FormatUtils.formatBytes(knownLength)
                                    captured.isLiveProtocol -> "Live Stream (${CategoryClassifier.protocolBadgeForUrl(captured.url)})"
                                    captured.isDash -> "MPEG-DASH Stream (A+V)"
                                    captured.isStream -> "HLS / LL-HLS Stream"
                                    else -> "Size not reported by host"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = if (knownLength > 0L) VeloxColors.CyanPrimary else VeloxColors.TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (supportsRanges || captured.isStream || captured.isLiveProtocol) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(VeloxColors.EmeraldContainer)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(14.dp))
                            Text(
                                text = resolvedProbe?.protocolLabel?.takeIf { it.isNotBlank() } ?: when {
                                    captured.isLiveProtocol -> "Live FFmpeg"
                                    captured.isDash -> "DASH FFmpeg"
                                    captured.isStream -> "Parallel HLS"
                                    else -> "Multi-TCP"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.EmeraldSuccess,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Spec Grid: File Type + Codec + Resolution
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProbeSpecPill(
                        label = "File Type",
                        value = resolvedProbe?.fileTypeLabel?.takeIf { it.isNotBlank() }
                            ?: CategoryClassifier.describeFileType(editableName, captured.mimeType),
                        modifier = Modifier.weight(1f)
                    )
                    ProbeSpecPill(
                        label = "Codec / Format",
                        value = resolvedProbe?.codecSummary?.takeIf { it.isNotBlank() }
                            ?: captured.mediaHint.takeIf { it.isNotBlank() }
                            ?: when {
                                captured.isStream -> "Inspect qualities"
                                captured.isLiveProtocol -> "Stream copy"
                                else -> (resolvedProbe?.mimeType ?: captured.mimeType).substringAfter('/').uppercase().take(18)
                            },
                        accent = resolvedProbe?.codecSummary?.isNotBlank() == true,
                        modifier = Modifier.weight(1f)
                    )
                }

                val resLabel = resolvedProbe?.resolutionLabel.orEmpty()
                val bitLabel = resolvedProbe?.bitrateLabel.orEmpty()
                val qualBadge = resolvedProbe?.qualityBadge.orEmpty()
                val durSec = resolvedProbe?.durationSeconds ?: -1.0
                if (resLabel.isNotBlank() || bitLabel.isNotBlank() || qualBadge.isNotBlank() || durSec > 0.0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (resLabel.isNotBlank() || qualBadge.isNotBlank()) {
                            ProbeSpecPill(
                                label = if (resLabel.isNotBlank()) "Resolution" else "Quality",
                                value = resLabel.ifBlank { qualBadge },
                                accent = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (bitLabel.isNotBlank()) {
                            ProbeSpecPill(label = "Bitrate", value = bitLabel, modifier = Modifier.weight(1f))
                        }
                        if (durSec > 0.0) {
                            val totalSec = durSec.toLong().coerceAtLeast(0L)
                            val hrs = totalSec / 3600
                            val mins = (totalSec % 3600) / 60
                            val secs = totalSec % 60
                            val durText = if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs) else "%d:%02d".format(mins, secs)
                            ProbeSpecPill(label = "Duration", value = durText, modifier = Modifier.weight(0.9f))
                        }
                    }
                }
            }

            if (captured.isStream || captured.isLiveProtocol || captured.category == DownloadCategory.VIDEO || captured.category == DownloadCategory.AUDIO) {
                OutlinedButton(
                    onClick = onInspectStream,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("captured_choose_quality_button")
                ) {
                    Icon(Icons.Rounded.HighQuality, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when {
                            captured.isStream -> "Choose Quality, Codec, Audio & Format"
                            captured.category == DownloadCategory.AUDIO -> "Choose Audio Container (M4A / FLAC / Opus)"
                            else -> "Quality, Format & Audio Studio"
                        },
                        color = VeloxColors.EmeraldSuccess,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (lowSpace) {
                Text(
                    text = "Warning: File exceeds free storage (${FormatUtils.formatBytes(availableStorageBytes)} left)",
                    style = MaterialTheme.typography.labelSmall,
                    color = VeloxColors.CoralError
                )
            }

            OutlinedTextField(
                value = editableName,
                onValueChange = { editableName = it },
                label = { Text("File Name", color = VeloxColors.TextSecondary) },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = VeloxColors.CyanPrimary,
                    unfocusedBorderColor = VeloxColors.HairlineBorder,
                    focusedContainerColor = VeloxColors.ObsidianCard,
                    unfocusedContainerColor = VeloxColors.ObsidianCard,
                    focusedTextColor = VeloxColors.TextPrimary,
                    unfocusedTextColor = VeloxColors.TextPrimary,
                    cursorColor = VeloxColors.CyanPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.add_threads_label), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                    Text("$segments TCP threads", style = MaterialTheme.typography.labelMedium, color = VeloxColors.CyanPrimary)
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
                    )
                )
            }

            if (captured.cookies.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(15.dp))
                    Text(
                        text = "Session cookies & referer attached automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.EmeraldSuccess
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier.weight(0.9f).height(52.dp)
                ) {
                    Text("Dismiss", color = VeloxColors.TextSecondary)
                }
                Button(
                    onClick = { onConfirm(editableName.trim().ifBlank { captured.fileName }, segments, resolvedProbe) },
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.CyanPrimary, contentColor = VeloxColors.PitchBlack),
                    modifier = Modifier
                        .weight(1.5f)
                        .height(52.dp)
                        .testTag("browser_confirm_download_button")
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (knownLength > 0L) "Download • ${FormatUtils.formatBytes(knownLength)}"
                        else stringResource(R.string.browser_start_turbo),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

internal data class BrowserTabState(
    val id: String,
    val url: String = "",
    val title: String = "New Tab"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserTabsSheet(
    tabs: List<BrowserTabState>,
    activeTabId: String,
    onSelectTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onCloseTab: (String) -> Unit,
    onCloseAllTabs: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Tab, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(22.dp))
                    Text(
                        text = "Open Tabs (${tabs.size})",
                        style = MaterialTheme.typography.headlineSmall,
                        color = VeloxColors.TextPrimary
                    )
                }
                if (tabs.size > 1) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onCloseAllTabs)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("browser_tabs_close_all"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Close all tabs", tint = VeloxColors.CoralError, modifier = Modifier.size(16.dp))
                        Text("Close All", style = MaterialTheme.typography.labelMedium, color = VeloxColors.CoralError)
                    }
                }
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
            ) {
                items(tabs, key = { it.id }) { tab ->
                    val isActive = tab.id == activeTabId
                    OneUiSurfaceCard(
                        containerColor = if (isActive) VeloxColors.CyanContainer else VeloxColors.ObsidianCard,
                        borderColor = if (isActive) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                        cornerRadius = 20.dp,
                        onClick = { onSelectTab(tab.id) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                tint = if (isActive) VeloxColors.CyanPrimary else VeloxColors.TextTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tab.title.ifBlank { if (tab.url.isBlank()) "Start Page" else FormatUtils.hostFromUrl(tab.url) },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = VeloxColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (tab.url.isBlank()) "Start Page" else FormatUtils.hostFromUrl(tab.url),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isActive) VeloxColors.CyanPrimary else VeloxColors.TextTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { onCloseTab(tab.id) },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close tab",
                                    tint = VeloxColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onNewTab,
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("browser_tabs_new_button")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("New Tab", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserLongPressSheet(
    targetUrl: String,
    isImage: Boolean,
    onDownload: () -> Unit,
    onOpenInNewTab: () -> Unit,
    onCopyUrl: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(VeloxColors.CyanContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isImage) Icons.Rounded.Image else Icons.Rounded.Link,
                        contentDescription = null,
                        tint = VeloxColors.CyanPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isImage) "Image Options" else "Link Options",
                        style = MaterialTheme.typography.titleLarge,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = targetUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.TextTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = onDownload,
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("browser_longpress_download")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isImage) "Download Full Image" else "Download Link Directly",
                    fontWeight = FontWeight.Bold
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onOpenInNewTab,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("browser_longpress_new_tab")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = VeloxColors.TextPrimary, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Tab", color = VeloxColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onCopyUrl,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("browser_longpress_copy")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = VeloxColors.TextPrimary, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy URL", color = VeloxColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

