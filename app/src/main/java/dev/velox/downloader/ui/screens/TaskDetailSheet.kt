package dev.velox.downloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.engine.LiveSegmentSnapshot
import dev.velox.downloader.engine.MediaCodecDetails
import dev.velox.downloader.engine.TaskLiveMetrics
import dev.velox.downloader.ui.components.CategoryIconBadge
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.components.SegmentProgressStrip
import dev.velox.downloader.ui.components.SpeedSparklineChart
import dev.velox.downloader.ui.components.StatusPill
import dev.velox.downloader.ui.theme.VeloxColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailSheet(
    item: TaskWithSegments,
    liveMetrics: TaskLiveMetrics?,
    isHashing: Boolean,
    isExtractingAudio: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onPrioritize: () -> Unit,
    onExtractAudio: () -> Unit,
    onUpdateUrl: (String) -> Unit,
    onRename: (String) -> Unit,
    onVerifySha256: () -> Unit,
    onInspectLocalMedia: suspend (Long) -> MediaCodecDetails,
    onDelete: (deleteFileFromDisk: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val task = item.task
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var deleteLocalFile by remember { mutableStateOf(true) }
    var showRefreshUrlDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var localMediaDetails by remember(task.id, task.status) { mutableStateOf<MediaCodecDetails?>(null) }

    LaunchedEffect(task.id, task.status) {
        if (task.status == DownloadStatus.COMPLETED &&
            (task.category == DownloadCategory.VIDEO || task.category == DownloadCategory.AUDIO)
        ) {
            val details = onInspectLocalMedia(task.id)
            if (details.hasAnyInfo) localMediaDetails = details
        }
    }

    val downloaded = liveMetrics?.downloadedBytes ?: task.downloadedBytes
    val total = liveMetrics?.totalBytes?.takeIf { it > 0L } ?: task.totalBytes
    val speed = liveMetrics?.speedBytesPerSec ?: 0L
    val eta = liveMetrics?.etaSeconds ?: -1L
    val speedHistory = liveMetrics?.speedHistory ?: emptyList()

    val segments = liveMetrics?.segments ?: item.segments
        .sortedBy { it.startByte }
        .map {
            LiveSegmentSnapshot(
                segmentId = it.id,
                segmentIndex = it.segmentIndex,
                startByte = it.startByte,
                endByte = it.endByte,
                currentByte = it.currentByte,
                active = task.status == DownloadStatus.DOWNLOADING
            )
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                CategoryIconBadge(category = task.category)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleLarge,
                        color = VeloxColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(status = task.status)
                        Text(
                            text = when {
                                task.isDashStream -> "DASH A+V (FFmpeg)"
                                task.isHlsStream -> "HLS Stream (FFmpeg)"
                                task.supportsRanges -> "Multi-TCP"
                                else -> "Single Stream"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextSecondary
                        )
                    }
                }
            }

            if (speedHistory.isNotEmpty() || task.status == DownloadStatus.DOWNLOADING) {
                SpeedSparklineChart(samples = speedHistory, showPeakLabel = true, modifier = Modifier.height(108.dp))
            }

            // 3-Column Metrics
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile(
                    label = "Speed",
                    value = if (task.status == DownloadStatus.DOWNLOADING) FormatUtils.formatSpeed(speed)
                    else "Peak ${FormatUtils.formatSpeed(task.peakSpeedBytesPerSec)}",
                    accent = task.status == DownloadStatus.DOWNLOADING,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "Downloaded",
                    value = FormatUtils.formatBytes(downloaded),
                    accent = false,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = if (task.status == DownloadStatus.DOWNLOADING) "ETA" else "Size",
                    value = if (task.status == DownloadStatus.DOWNLOADING) FormatUtils.formatEta(eta) else FormatUtils.formatBytes(total),
                    accent = false,
                    modifier = Modifier.weight(1f)
                )
            }

            // Segment Map
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 20.dp) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.detail_segments_title), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                        Text(
                            text = "${segments.size.coerceAtLeast(1)} range${if (segments.size <= 1) "" else "s"} • ${FormatUtils.formatPercent(downloaded, total)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.CyanPrimary
                        )
                    }
                    SegmentProgressStrip(totalBytes = total, downloadedBytes = downloaded, status = task.status, segments = segments, height = 10.dp)
                    if (segments.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            segments.take(10).forEach { seg ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        text = "#${seg.segmentIndex + 1}  ${FormatUtils.formatBytes(seg.startByte)}–${FormatUtils.formatBytes(seg.endByte)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (seg.active) VeloxColors.CyanPrimary else VeloxColors.TextTertiary
                                    )
                                    Text(
                                        text = "${(seg.progress * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (seg.progress >= 0.999f) VeloxColors.EmeraldSuccess else VeloxColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // File Info, Media Codecs & SHA-256
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 20.dp) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.detail_file_info_title), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                    InfoLine(label = "File Type", value = CategoryClassifier.describeFileType(task.fileName, task.mimeType))
                    val codecLine = localMediaDetails?.let { details ->
                        listOfNotNull(
                            details.videoCodec.takeIf { it.isNotBlank() },
                            details.audioCodec.takeIf { it.isNotBlank() }
                        ).joinToString(" + ")
                    }.orEmpty()
                    if (codecLine.isNotBlank()) {
                        InfoLine(label = "Codec", value = codecLine)
                    }
                    val resLine = localMediaDetails?.resolutionLabel.orEmpty()
                    if (resLine.isNotBlank()) {
                        InfoLine(label = "Resolution", value = resLine)
                    }
                    InfoLine(label = "URL", value = task.url)
                    InfoLine(label = "MIME", value = task.mimeType)
                    if (task.mediaStoreUri.isNotBlank()) {
                        InfoLine(label = "Exported", value = "Downloads/DownloaderX/${task.fileName}")
                    }
                    if (task.errorMessage.isNotBlank()) {
                        InfoLine(label = "Notice", value = task.errorMessage, isError = task.status == DownloadStatus.FAILED)
                    }

                    if (task.status == DownloadStatus.COMPLETED) {
                        Spacer(modifier = Modifier.height(4.dp))
                        if (task.computedSha256.isNotBlank()) {
                            val expected = task.expectedChecksum.trim().lowercase()
                            val matched = expected.isNotEmpty() && expected == task.computedSha256.lowercase()
                            val mismatched = expected.isNotEmpty() && expected != task.computedSha256.lowercase()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        when {
                                            matched -> VeloxColors.EmeraldContainer
                                            mismatched -> VeloxColors.CoralContainer
                                            else -> VeloxColors.ObsidianElevated
                                        }
                                    )
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (mismatched) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = when {
                                        matched -> VeloxColors.EmeraldSuccess
                                        mismatched -> VeloxColors.CoralError
                                        else -> VeloxColors.CyanPrimary
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = when {
                                            matched -> stringResource(R.string.detail_hash_match)
                                            mismatched -> stringResource(R.string.detail_hash_mismatch)
                                            else -> "SHA-256"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.TextPrimary
                                    )
                                    Text(task.computedSha256, style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary, maxLines = 2)
                                }
                            }
                        } else {
                            OutlinedButton(
                                onClick = onVerifySha256,
                                enabled = !isHashing,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .testTag("detail_verify_sha256_button")
                            ) {
                                if (isHashing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.CyanPrimary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.detail_verifying_hash), color = VeloxColors.CyanPrimary)
                                } else {
                                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.detail_verify_hash), color = VeloxColors.TextPrimary)
                                }
                            }
                        }
                    }
                }
            }

            // Primary Action Row
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (task.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.MUXING -> {
                        Button(
                            onClick = onPause,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.AmberPaused, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier.weight(1f).height(52.dp).testTag("detail_pause_button")
                        ) {
                            Icon(Icons.Rounded.Pause, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (task.status == DownloadStatus.MUXING) "Cancel Mux" else "Pause", fontWeight = FontWeight.Bold)
                        }
                    }
                    DownloadStatus.QUEUED -> {
                        Button(
                            onClick = onPrioritize,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.CyanPrimary, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier.weight(1.2f).height(52.dp).testTag("detail_prioritize_button")
                        ) {
                            Icon(Icons.Rounded.VerticalAlignTop, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download Next", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onPause,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, VeloxColors.AmberPaused.copy(alpha = 0.5f)),
                            modifier = Modifier.weight(0.8f).height(52.dp).testTag("detail_pause_button")
                        ) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, tint = VeloxColors.AmberPaused)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Pause", color = VeloxColors.AmberPaused)
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        Button(
                            onClick = onResume,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.CyanPrimary, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier.weight(1f).height(52.dp).testTag("detail_resume_button")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Resume", fontWeight = FontWeight.Bold)
                        }
                    }
                    DownloadStatus.FAILED -> {
                        Button(
                            onClick = onRetry,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.CyanPrimary, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier.weight(1f).height(52.dp).testTag("detail_retry_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Retry", fontWeight = FontWeight.Bold)
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        Button(
                            onClick = { FormatUtils.openDownloadedFile(context, task) },
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.EmeraldSuccess, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier.weight(1f).height(52.dp).testTag("detail_open_file_button")
                        ) {
                            Icon(Icons.Rounded.FileOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.detail_open_file), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { FormatUtils.shareDownloadedFile(context, task) },
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(1f).height(52.dp).testTag("detail_share_file_button")
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, tint = VeloxColors.TextPrimary)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.detail_share_file), color = VeloxColors.TextPrimary)
                        }
                    }
                }
            }

            // FFmpeg Audio Extraction for Completed Videos
            if (task.status == DownloadStatus.COMPLETED && task.category == DownloadCategory.VIDEO) {
                OutlinedButton(
                    onClick = onExtractAudio,
                    enabled = !isExtractingAudio,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("detail_extract_audio_button")
                ) {
                    if (isExtractingAudio) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.VioletAccent)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Extracting lossless M4A audio…", color = VeloxColors.VioletAccent)
                    } else {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = VeloxColors.VioletAccent, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Extract Audio Track (M4A)", color = VeloxColors.VioletAccent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Utilities Row: Update Expired Link & Rename (when not actively running)
            if (!task.status.isActive) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (task.status != DownloadStatus.COMPLETED) {
                        OutlinedButton(
                            onClick = { showRefreshUrlDialog = true },
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("detail_refresh_url_button")
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.detail_refresh_url), color = VeloxColors.CyanPrimary)
                        }
                    }
                    OutlinedButton(
                        onClick = { showRenameDialog = true },
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("detail_rename_button")
                    ) {
                        Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.detail_rename_file), color = VeloxColors.TextPrimary)
                    }
                }
            }

            // Copy URL & Delete
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { FormatUtils.copyToClipboard(context, "Download URL", task.url) },
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("detail_copy_url_button")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.detail_copy_url), color = VeloxColors.TextPrimary)
                }

                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.CoralError.copy(alpha = 0.45f)),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("detail_delete_button")
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = VeloxColors.CoralError, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.detail_delete_task), color = VeloxColors.CoralError)
                }
            }
        }
    }

    if (showRefreshUrlDialog) {
        var newUrl by remember { mutableStateOf(task.url) }
        AlertDialog(
            onDismissRequest = { showRefreshUrlDialog = false },
            containerColor = VeloxColors.ObsidianElevated,
            title = { Text("Update Expired Link", color = VeloxColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Paste a fresh link for the same file to resume right from the last saved byte.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        singleLine = false,
                        maxLines = 4,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VeloxColors.CyanPrimary,
                            unfocusedBorderColor = VeloxColors.HairlineBorder,
                            focusedTextColor = VeloxColors.TextPrimary,
                            unfocusedTextColor = VeloxColors.TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRefreshUrlDialog = false
                        onUpdateUrl(newUrl)
                    }
                ) {
                    Text("Update & Resume", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRefreshUrlDialog = false }) {
                    Text("Cancel", color = VeloxColors.TextSecondary)
                }
            }
        )
    }

    if (showRenameDialog) {
        var newName by remember { mutableStateOf(task.fileName) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = VeloxColors.ObsidianElevated,
            title = { Text("Rename File", color = VeloxColors.TextPrimary) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VeloxColors.CyanPrimary,
                        unfocusedBorderColor = VeloxColors.HairlineBorder,
                        focusedTextColor = VeloxColors.TextPrimary,
                        unfocusedTextColor = VeloxColors.TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRenameDialog = false
                        onRename(newName)
                    }
                ) {
                    Text("Rename", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = VeloxColors.TextSecondary)
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = VeloxColors.ObsidianElevated,
            titleContentColor = VeloxColors.TextPrimary,
            textContentColor = VeloxColors.TextSecondary,
            title = { Text(stringResource(R.string.detail_delete_confirm_title)) },
            text = {
                Column {
                    Text("Remove \"${task.fileName}\" from DownloaderX?")
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { deleteLocalFile = !deleteLocalFile }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(
                            checked = deleteLocalFile,
                            onCheckedChange = { deleteLocalFile = it },
                            colors = CheckboxDefaults.colors(checkedColor = VeloxColors.CoralError, uncheckedColor = VeloxColors.TextSecondary)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.detail_delete_also_file), style = MaterialTheme.typography.bodyMedium, color = VeloxColors.TextPrimary)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete(deleteLocalFile)
                    },
                    modifier = Modifier.testTag("confirm_delete_task_button")
                ) {
                    Text("Delete", color = VeloxColors.CoralError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = VeloxColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun MetricTile(label: String, value: String, accent: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(VeloxColors.ObsidianCard)
            .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = if (accent) VeloxColors.CyanPrimary else VeloxColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun InfoLine(label: String, value: String, isError: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) VeloxColors.CoralError else VeloxColors.TextSecondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}
