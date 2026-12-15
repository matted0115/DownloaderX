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
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GifBox
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MovieFilter
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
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
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.velox.downloader.R
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.HashAlgorithm
import dev.velox.downloader.data.model.PdfInspectionInfo
import dev.velox.downloader.data.model.TaskPriority
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.data.model.VideoCompressPreset
import dev.velox.downloader.engine.ArchiveEngine
import dev.velox.downloader.engine.ArchiveSummary
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.LiveSegmentSnapshot
import dev.velox.downloader.engine.MediaCodecDetails
import dev.velox.downloader.engine.StorageHelper
import dev.velox.downloader.engine.TaskLiveMetrics
import dev.velox.downloader.ui.components.CategoryIconBadge
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.MirrorCountBadge
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.components.PriorityBadge
import dev.velox.downloader.ui.components.SegmentProgressStrip
import dev.velox.downloader.ui.components.SpeedSparklineChart
import dev.velox.downloader.ui.components.StatusPill
import dev.velox.downloader.ui.components.veloxTextFieldColors
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailSheet(
    item: TaskWithSegments,
    telemetryFlow: StateFlow<EngineTelemetry>,
    isHashing: Boolean,
    isExtractingAudio: Boolean,
    isRemuxing: Boolean,
    isExtractingArchive: Boolean,
    isProcessingPdf: Boolean,
    onOpenFile: () -> Unit,
    onPreviewInApp: () -> Unit,
    onShareFile: () -> Unit,
    onPause: () -> Unit,
    onStopAndSaveLive: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onPrioritize: () -> Unit,
    onSetPriority: (TaskPriority) -> Unit,
    onUpdateMirrors: (String) -> Unit,
    onExtractAudio: (format: String) -> Unit,
    onRemuxToMp4: () -> Unit,
    onMuteVideo: () -> Unit,
    onCompressVideo: (VideoCompressPreset) -> Unit,
    onNormalizeAudio: () -> Unit,
    onTrimMedia: (startSec: Double, endSec: Double) -> Unit,
    onExportGif: (startSec: Double, durationSec: Double) -> Unit,
    onCaptureVideoFrame: (timestampSec: Double) -> Unit,
    onInspectArchive: suspend (Long) -> ArchiveSummary,
    onExtractArchive: () -> Unit,
    onInspectPdf: suspend (Long) -> PdfInspectionInfo,
    onExtractPdfText: () -> Unit,
    onSplitPdfPages: (String) -> Unit,
    onUpdateUrl: (String) -> Unit,
    onRename: (String) -> Unit,
    onVerifyHash: (HashAlgorithm, String?) -> Unit,
    onInspectLocalMedia: suspend (Long) -> MediaCodecDetails,
    onCopySuccess: (String) -> Unit,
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
    var showMirrorsDialog by remember { mutableStateOf(false) }
    var localMediaDetails by remember(task.id, task.status) { mutableStateOf<MediaCodecDetails?>(null) }
    var archiveSummary by remember(task.id, task.status) { mutableStateOf<ArchiveSummary?>(null) }
    var pdfInfo by remember(task.id, task.status) { mutableStateOf<PdfInspectionInfo?>(null) }
    var splitPageRangeText by remember(task.id) { mutableStateOf("1-3") }
    var selectedAudioFormat by remember(task.id) { mutableStateOf("m4a") }
    var selectedHashAlgo by remember(task.id, task.expectedChecksum) {
        mutableStateOf(
            when (StorageHelper.detectChecksumAlgorithm(task.expectedChecksum)) {
                "SHA-512" -> HashAlgorithm.SHA512
                "SHA-1" -> HashAlgorithm.SHA1
                "MD5" -> HashAlgorithm.MD5
                "CRC32" -> HashAlgorithm.CRC32
                else -> HashAlgorithm.SHA256
            }
        )
    }
    var expectedHashInput by remember(task.id, task.expectedChecksum) { mutableStateOf(task.expectedChecksum) }

    val isLiveProtocolTask = remember(task.finalUrl) {
        CategoryClassifier.isLiveStreamProtocolUrl(task.finalUrl)
    }
    val canPreviewInApp = remember(task.fileName, task.mimeType) {
        FormatUtils.detectPreviewKind(task) != null
    }
    val isSupportedArchive = remember(task.fileName) {
        ArchiveEngine.isSupportedArchive(task.fileName)
    }
    val isNonMp4Video = remember(task.fileName, task.category) {
        task.category == DownloadCategory.VIDEO && !task.fileName.endsWith(".mp4", ignoreCase = true)
    }

    LaunchedEffect(task.id, task.status) {
        if (task.status == DownloadStatus.COMPLETED) {
            if (task.category == DownloadCategory.VIDEO || task.category == DownloadCategory.AUDIO) {
                val details = onInspectLocalMedia(task.id)
                if (details.hasAnyInfo) localMediaDetails = details
            }
            if (ArchiveEngine.isSupportedArchive(task.fileName)) {
                val summary = onInspectArchive(task.id)
                if (summary.isInspectable) archiveSummary = summary
            }
        }
    }

    val liveMetrics by remember(telemetryFlow, task.id) {
        telemetryFlow.map { it.taskMetrics[task.id] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = telemetryFlow.value.taskMetrics[task.id])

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
                        PriorityBadge(priority = task.taskPriority)
                        val mirrorCount = remember(task.mirrorUrlsJson) { task.mirrorUrlList().size }
                        MirrorCountBadge(count = mirrorCount)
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
                    val qualityBadge = localMediaDetails?.qualityBadge.orEmpty()
                    if (resLine.isNotBlank() || qualityBadge.isNotBlank()) {
                        InfoLine(
                            label = "Quality",
                            value = listOfNotNull(
                                qualityBadge.takeIf { it.isNotBlank() },
                                resLine.takeIf { it.isNotBlank() }
                            ).joinToString(" • ")
                        )
                    }
                    val bitrateLine = localMediaDetails?.bitrateLabel.orEmpty()
                    if (bitrateLine.isNotBlank()) {
                        InfoLine(label = "Bitrate", value = bitrateLine)
                    }
                    val containerLine = localMediaDetails?.containerFormat.orEmpty()
                    if (containerLine.isNotBlank()) {
                        InfoLine(label = "Container", value = containerLine)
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
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Integrity Hash Verifier", style = MaterialTheme.typography.labelLarge, color = VeloxColors.TextPrimary)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HashAlgorithm.entries.forEach { algo ->
                                val selected = selectedHashAlgo == algo
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianElevated)
                                        .clickable { selectedHashAlgo = algo }
                                        .padding(vertical = 7.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = algo.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) VeloxColors.PitchBlack else VeloxColors.TextSecondary,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = expectedHashInput,
                            onValueChange = { expectedHashInput = it },
                            label = { Text("Expected ${selectedHashAlgo.label} (Optional)", color = VeloxColors.TextSecondary) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = veloxTextFieldColors(VeloxColors.ObsidianElevated),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detail_expected_hash_input")
                        )

                        if (task.computedSha256.isNotBlank()) {
                            val expected = expectedHashInput.trim().lowercase()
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
                                    .clickable {
                                        FormatUtils.copyToClipboard(context, selectedHashAlgo.label, task.computedSha256)
                                        onCopySuccess("Hash copied to clipboard")
                                    }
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
                                            matched -> "${stringResource(R.string.detail_hash_match)} • Tap to copy"
                                            mismatched -> "${stringResource(R.string.detail_hash_mismatch)} • Tap to copy"
                                            else -> "Computed Digest • Tap to copy"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.TextPrimary
                                    )
                                    Text(task.computedSha256, style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary, maxLines = 2)
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = { onVerifyHash(selectedHashAlgo, expectedHashInput.trim().ifBlank { null }) },
                            enabled = !isHashing,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.75.dp, VeloxColors.CyanPrimary.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("detail_verify_sha256_button")
                        ) {
                            if (isHashing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.CyanPrimary)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.detail_verifying_hash), color = VeloxColors.CyanPrimary)
                            } else {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Compute & Verify ${selectedHashAlgo.label}", color = VeloxColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Priority & Mirror Failover Controls (for non-completed tasks)
            if (task.status != DownloadStatus.COMPLETED) {
                val mirrorList = remember(task.mirrorUrlsJson) { task.mirrorUrlList() }
                OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 20.dp) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Queue Priority & Mirror Failover", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TaskPriority.entries.forEach { prio ->
                                val selected = task.taskPriority == prio
                                val accent = when (prio) {
                                    TaskPriority.HIGH -> VeloxColors.AmberPaused
                                    TaskPriority.NORMAL -> VeloxColors.CyanPrimary
                                    TaskPriority.LOW -> VeloxColors.TextSecondary
                                }
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) accent.copy(alpha = 0.18f) else VeloxColors.ObsidianElevated)
                                        .border(0.75.dp, if (selected) accent else VeloxColors.HairlineBorder, RoundedCornerShape(12.dp))
                                        .clickable { onSetPriority(prio) }
                                        .testTag("detail_priority_${prio.name.lowercase()}")
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = prio.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) accent else VeloxColors.TextSecondary,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { showMirrorsDialog = true },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.75.dp, VeloxColors.CyanPrimary.copy(alpha = 0.42f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("detail_manage_mirrors_button")
                        ) {
                            Icon(Icons.Rounded.Hub, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (mirrorList.isEmpty()) "Add Backup Failover Mirrors"
                                else "Manage Failover Mirrors (${mirrorList.size} configured)",
                                color = VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Primary Action Row
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (task.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.MUXING -> {
                        if (isLiveProtocolTask && task.status == DownloadStatus.DOWNLOADING) {
                            Button(
                                onClick = onStopAndSaveLive,
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.EmeraldSuccess, contentColor = VeloxColors.PitchBlack),
                                modifier = Modifier.weight(1.25f).height(52.dp).testTag("detail_stop_save_live_button")
                            ) {
                                Icon(Icons.Rounded.StopCircle, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Stop & Save", fontWeight = FontWeight.Bold)
                            }
                        }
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
                            onClick = onOpenFile,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.EmeraldSuccess, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier.weight(1.1f).height(52.dp).testTag("detail_open_file_button")
                        ) {
                            Icon(Icons.Rounded.FileOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.detail_open_file), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onShareFile,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(0.9f).height(52.dp).testTag("detail_share_file_button")
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, tint = VeloxColors.TextPrimary)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.detail_share_file), color = VeloxColors.TextPrimary)
                        }
                    }
                }
            }

            // Built-In AMOLED Quick Preview button for Completed PDFs, Videos, Audio, Images & Text
            if (task.status == DownloadStatus.COMPLETED && canPreviewInApp) {
                OutlinedButton(
                    onClick = onPreviewInApp,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("detail_preview_in_app_button")
                ) {
                    Icon(Icons.Rounded.Visibility, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Quick Preview in DownloaderX", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.SemiBold)
                }
            }

            // Apache PDFBox Document Studio for Completed PDF Downloads
            val isCompletedPdf = task.status == DownloadStatus.COMPLETED && task.fileName.endsWith(".pdf", ignoreCase = true)
            if (isCompletedPdf) {
                LaunchedEffect(task.id, task.status) {
                    pdfInfo = onInspectPdf(task.id)
                }
                OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, borderColor = VeloxColors.CyanPrimary.copy(alpha = 0.35f), cornerRadius = 20.dp) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("PDFBox Document Studio", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                            pdfInfo?.takeIf { it.pageCount > 0 }?.let { info ->
                                Text(
                                    text = "${info.pageCount} page${if (info.pageCount == 1) "" else "s"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.CyanPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        pdfInfo?.author?.takeIf { it.isNotBlank() }?.let { author ->
                            Text(
                                text = "Author: $author",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onExtractPdfText,
                            enabled = !isProcessingPdf,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.75.dp, VeloxColors.CyanPrimary.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("detail_extract_pdf_text_button")
                        ) {
                            if (isProcessingPdf) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.CyanPrimary)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Processing PDF…", color = VeloxColors.CyanPrimary)
                            } else {
                                Text("Extract Full Text (.txt)", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if ((pdfInfo?.pageCount ?: 2) > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = splitPageRangeText,
                                    onValueChange = { splitPageRangeText = it },
                                    singleLine = true,
                                    label = { Text("Pages (e.g. 1-3, 5)") },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = veloxTextFieldColors(),
                                    modifier = Modifier.weight(1f).testTag("detail_pdf_split_input")
                                )
                                Button(
                                    onClick = { onSplitPdfPages(splitPageRangeText) },
                                    enabled = !isProcessingPdf && splitPageRangeText.isNotBlank(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.CyanPrimary, contentColor = VeloxColors.PitchBlack),
                                    modifier = Modifier.height(52.dp).testTag("detail_split_pdf_button")
                                ) {
                                    Text("Split", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            // Built-In Archive Studio for Completed ZIP / JAR / TAR.GZ / GZ Downloads
            if (task.status == DownloadStatus.COMPLETED && isSupportedArchive) {
                OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, borderColor = VeloxColors.AmberPaused.copy(alpha = 0.35f), cornerRadius = 20.dp) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = VeloxColors.AmberPaused, modifier = Modifier.size(20.dp))
                                Text("${archiveSummary?.formatLabel ?: "Archive"} Studio", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                            }
                            archiveSummary?.let { summary ->
                                Text(
                                    text = "${summary.fileCount} files • ${FormatUtils.formatBytes(summary.totalUncompressedBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.AmberPaused
                                )
                            }
                        }
                        archiveSummary?.previewEntries?.take(4)?.forEach { entry ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.MiddleEllipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = FormatUtils.formatBytes(entry.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.TextTertiary
                                )
                            }
                        }
                        Button(
                            onClick = onExtractArchive,
                            enabled = !isExtractingArchive,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.AmberPaused, contentColor = VeloxColors.PitchBlack),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("detail_extract_zip_button")
                        ) {
                            if (isExtractingArchive) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.PitchBlack)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Extracting archive…", fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Extract All to Downloads/DownloaderX", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // FFmpeg Media Studio for Completed Video & Audio (Extract Audio, Compress, Normalize, Remux MP4, Mute, Trimmer, GIF)
            val isCompletedMedia = task.status == DownloadStatus.COMPLETED &&
                (task.category == DownloadCategory.VIDEO || task.category == DownloadCategory.AUDIO)
            val mediaDurationSec = localMediaDetails?.durationSeconds?.takeIf { it > 2.0 } ?: 0.0
            if (isCompletedMedia) {
                OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, borderColor = VeloxColors.VioletAccent.copy(alpha = 0.35f), cornerRadius = 20.dp) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("FFmpeg Media Studio", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)

                        if (task.category == DownloadCategory.VIDEO) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                listOf("m4a" to "M4A", "mp3" to "MP3", "flac" to "FLAC", "opus" to "Opus", "wav" to "WAV").forEach { (fmt, label) ->
                                    val selected = selectedAudioFormat == fmt
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (selected) VeloxColors.VioletAccent else VeloxColors.ObsidianElevated)
                                            .clickable { selectedAudioFormat = fmt }
                                            .padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) VeloxColors.PitchBlack else VeloxColors.TextSecondary,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                            OutlinedButton(
                                onClick = { onExtractAudio(selectedAudioFormat) },
                                enabled = !isExtractingAudio,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("detail_extract_audio_button")
                            ) {
                                if (isExtractingAudio) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.VioletAccent)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Extracting ${selectedAudioFormat.uppercase()} audio…", color = VeloxColors.VioletAccent)
                                } else {
                                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = VeloxColors.VioletAccent, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Extract Audio (${selectedAudioFormat.uppercase()})", color = VeloxColors.VioletAccent, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            // Video Compression Presets
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(VeloxColors.ObsidianElevated)
                                    .border(0.75.dp, VeloxColors.HairlineBorder, RoundedCornerShape(16.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Rounded.Compress, contentDescription = null, tint = VeloxColors.SkyGlow, modifier = Modifier.size(16.dp))
                                    Text("Compress Video (H.264 + AAC)", style = MaterialTheme.typography.labelLarge, color = VeloxColors.TextPrimary)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    VideoCompressPreset.entries.forEach { preset ->
                                        OutlinedButton(
                                            onClick = { onCompressVideo(preset) },
                                            enabled = !isRemuxing,
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(0.75.dp, VeloxColors.SkyGlow.copy(alpha = 0.45f)),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(44.dp)
                                                .testTag("detail_compress_${preset.name.lowercase()}")
                                        ) {
                                            Text(
                                                text = preset.label.substringBefore(' '),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = VeloxColors.SkyGlow,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }

                            if (isNonMp4Video) {
                                OutlinedButton(
                                    onClick = onRemuxToMp4,
                                    enabled = !isRemuxing,
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("detail_remux_mp4_button")
                                ) {
                                    if (isRemuxing) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.CyanPrimary)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Processing media stream…", color = VeloxColors.CyanPrimary)
                                    } else {
                                        Icon(Icons.Rounded.MovieFilter, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Remux Losslessly to MP4", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                            OutlinedButton(
                                onClick = onMuteVideo,
                                enabled = !isRemuxing,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("detail_mute_video_button")
                            ) {
                                if (isRemuxing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VeloxColors.TextSecondary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Processing…", color = VeloxColors.TextSecondary)
                                } else {
                                    Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Mute Video Losslessly (Strip Audio)", color = VeloxColors.TextPrimary, fontWeight = FontWeight.Medium)
                                }
                            }
                        }

                        // Broadcast Audio Loudness Normalization (-14 LUFS EBU R128) for both Video & Audio
                        OutlinedButton(
                            onClick = onNormalizeAudio,
                            enabled = !isRemuxing,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("detail_normalize_audio_button")
                        ) {
                            Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Normalize Loudness (EBU R128 -14 LUFS)", color = VeloxColors.EmeraldSuccess, fontWeight = FontWeight.SemiBold)
                        }

                        // Lossless Clip Trimmer & Animated GIF Studio (shown when duration > 2s)
                        if (mediaDurationSec > 2.0) {
                            val totalFloat = mediaDurationSec.toFloat()
                            var trimRange by remember(task.id, totalFloat) { mutableStateOf(0f..totalFloat) }
                            val startSec = trimRange.start.toDouble()
                            val endSec = trimRange.endInclusive.toDouble()
                            val clipLen = (endSec - startSec).coerceAtLeast(0.0)
                            val gifDur = clipLen.coerceIn(0.5, 15.0)

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(VeloxColors.ObsidianElevated)
                                    .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (task.category == DownloadCategory.VIDEO) "Clip Trimmer & GIF Studio" else "Lossless Audio Trimmer",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = VeloxColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${formatTrimClock(startSec)} – ${formatTrimClock(endSec)} (${formatTrimClock(clipLen)})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.CyanPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                RangeSlider(
                                    value = trimRange,
                                    onValueChange = { next ->
                                        if (next.endInclusive - next.start >= 0.5f) {
                                            trimRange = next
                                        }
                                    },
                                    valueRange = 0f..totalFloat,
                                    colors = SliderDefaults.colors(
                                        thumbColor = VeloxColors.CyanPrimary,
                                        activeTrackColor = VeloxColors.CyanPrimary,
                                        inactiveTrackColor = VeloxColors.HairlineBorder
                                    ),
                                    modifier = Modifier.fillMaxWidth().testTag("detail_trim_range_slider")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { onTrimMedia(startSec, endSec) },
                                        enabled = !isRemuxing && clipLen >= 0.5,
                                        shape = RoundedCornerShape(14.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = VeloxColors.CyanPrimary,
                                            contentColor = VeloxColors.PitchBlack
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("detail_trim_clip_button")
                                    ) {
                                        if (isRemuxing) {
                                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = VeloxColors.PitchBlack)
                                        } else {
                                            Icon(Icons.Rounded.ContentCut, contentDescription = null, modifier = Modifier.size(17.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Save Clip", fontWeight = FontWeight.Bold, maxLines = 1)
                                        }
                                    }
                                    if (task.category == DownloadCategory.VIDEO) {
                                        OutlinedButton(
                                            onClick = { onExportGif(startSec, gifDur) },
                                            enabled = !isRemuxing && clipLen >= 0.5,
                                            shape = RoundedCornerShape(14.dp),
                                            border = BorderStroke(0.75.dp, VeloxColors.VioletAccent.copy(alpha = 0.6f)),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("detail_export_gif_button")
                                        ) {
                                            Icon(Icons.Rounded.GifBox, contentDescription = null, tint = VeloxColors.VioletAccent, modifier = Modifier.size(17.dp))
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "GIF (${gifDur.toInt().coerceAtLeast(1)}s)",
                                                color = VeloxColors.VioletAccent,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                                if (task.category == DownloadCategory.VIDEO) {
                                    OutlinedButton(
                                        onClick = { onCaptureVideoFrame(startSec) },
                                        enabled = !isRemuxing,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(0.75.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.55f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .testTag("detail_capture_frame_button")
                                    ) {
                                        Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(17.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Capture HD Frame PNG @ ${formatTrimClock(startSec)}",
                                            color = VeloxColors.EmeraldSuccess,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        } else if (task.category == DownloadCategory.VIDEO) {
                            OutlinedButton(
                                onClick = { onCaptureVideoFrame(1.5) },
                                enabled = !isRemuxing,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(0.75.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("detail_capture_frame_button")
                            ) {
                                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Capture HD Frame Snapshot (PNG)", color = VeloxColors.EmeraldSuccess, fontWeight = FontWeight.SemiBold)
                            }
                        }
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
                    onClick = {
                        FormatUtils.copyToClipboard(context, "Download URL", task.url)
                        onCopySuccess("Download URL copied")
                    },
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
                        colors = veloxTextFieldColors(VeloxColors.ObsidianCard),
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

    if (showMirrorsDialog) {
        var mirrorsDraft by remember(task.mirrorUrlsJson) {
            mutableStateOf(task.mirrorUrlList().joinToString("\n"))
        }
        AlertDialog(
            onDismissRequest = { showMirrorsDialog = false },
            containerColor = VeloxColors.ObsidianElevated,
            title = { Text("Failover Mirror URLs", color = VeloxColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Add one HTTP/HTTPS backup mirror per line. DownloaderX races mirrors for lowest latency and fails over automatically on errors.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = mirrorsDraft,
                        onValueChange = { mirrorsDraft = it },
                        placeholder = { Text("https://mirror2.example.com/file.iso", color = VeloxColors.TextTertiary) },
                        minLines = 3,
                        maxLines = 6,
                        shape = RoundedCornerShape(14.dp),
                        colors = veloxTextFieldColors(VeloxColors.ObsidianCard),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("detail_mirrors_input")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMirrorsDialog = false
                        onUpdateMirrors(mirrorsDraft)
                    },
                    modifier = Modifier.testTag("detail_mirrors_save_button")
                ) {
                    Text("Save Mirrors", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showMirrorsDialog = false }) {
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
                    colors = veloxTextFieldColors(VeloxColors.ObsidianCard),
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
            .border(0.75.dp, if (accent) VeloxColors.CyanPrimary.copy(alpha = 0.35f) else VeloxColors.HairlineBorder, RoundedCornerShape(18.dp))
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

private fun formatTrimClock(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val hrs = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hrs > 0) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(java.util.Locale.US, "%02d:%02d", mins, secs)
    }
}

