package dev.velox.downloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.BrowserBookmark
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.ui.components.CategoryIconBadge
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors
import kotlin.math.roundToInt

@Composable
internal fun BrowserStartPage(
    bookmarks: List<BrowserBookmark>,
    isWideScreen: Boolean,
    onOpenUrl: (String) -> Unit,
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
            Text(
                text = "DownloaderX Browser",
                style = if (isWideScreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                color = VeloxColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Open any download website, file host, or video page. Pop-up windows, countdown redirects, HLS streams, and blob downloads are caught automatically with full session cookies.",
                style = MaterialTheme.typography.bodyMedium,
                color = VeloxColors.TextSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(if (isWideScreen) 14.dp else 22.dp))

            Button(
                onClick = onPasteAndGo,
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .height(50.dp)
                    .testTag("browser_paste_go_button")
            ) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Paste URL & Open", fontWeight = FontWeight.Bold)
            }

            if (bookmarks.isNotEmpty()) {
                Spacer(modifier = Modifier.height(if (isWideScreen) 14.dp else 22.dp))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetectedResourcesSheet(
    sniffedList: List<SniffedResource>,
    defaultSegments: Int,
    onSelectResource: (SniffedResource) -> Unit,
    onQuickDownload: (SniffedResource, Int) -> Unit,
    onClearAll: () -> Unit,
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
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_detected_sheet_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = VeloxColors.TextPrimary
                )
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

            Spacer(modifier = Modifier.height(14.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(sniffedList, key = { it.url }) { resource ->
                    OneUiSurfaceCard(
                        containerColor = VeloxColors.ObsidianCard,
                        cornerRadius = 20.dp,
                        onClick = { onSelectResource(resource) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CategoryIconBadge(category = resource.category)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = resource.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = VeloxColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.MiddleEllipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                val subtitle = buildString {
                                    if (resource.isStream) append("HLS Stream • ")
                                    if (resource.isPopupCapture) append("Pop-up • ")
                                    if (resource.contentLength > 0L) {
                                        append(FormatUtils.formatBytes(resource.contentLength))
                                        append(" • ")
                                    }
                                    append(FormatUtils.hostFromUrl(resource.url))
                                }
                                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(VeloxColors.CyanPrimary)
                                    .clickable { onQuickDownload(resource, defaultSegments) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = "Download ${resource.fileName}", tint = VeloxColors.PitchBlack, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CapturedDownloadSheet(
    captured: SniffedResource,
    defaultSegments: Int,
    onConfirm: (fileName: String, segments: Int) -> Unit,
    onDismiss: () -> Unit
) {
    var editableName by remember(captured.url) { mutableStateOf(captured.fileName) }
    var segments by remember(captured.url) { mutableIntStateOf(defaultSegments.coerceIn(1, 32)) }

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
                CategoryIconBadge(category = captured.category)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (captured.isPopupCapture) "Pop-up Download Caught" else stringResource(R.string.browser_captured_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = buildString {
                            if (captured.contentLength > 0L) {
                                append(FormatUtils.formatBytes(captured.contentLength))
                                append(" • ")
                            }
                            if (captured.isStream) append("HLS Stream • ")
                            append(FormatUtils.hostFromUrl(captured.url))
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = VeloxColors.CyanPrimary
                    )
                }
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
                Text(
                    text = "Session cookies & referer attached automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VeloxColors.EmeraldSuccess
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier.weight(1f).height(52.dp)
                ) {
                    Text("Dismiss", color = VeloxColors.TextSecondary)
                }
                Button(
                    onClick = { onConfirm(editableName.trim().ifBlank { captured.fileName }, segments) },
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.CyanPrimary, contentColor = VeloxColors.PitchBlack),
                    modifier = Modifier
                        .weight(1.4f)
                        .height(52.dp)
                        .testTag("browser_confirm_download_button")
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.browser_start_turbo), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
