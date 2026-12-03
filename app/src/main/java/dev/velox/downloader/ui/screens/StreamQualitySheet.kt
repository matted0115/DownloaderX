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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.StreamAudioTrack
import dev.velox.downloader.data.model.StreamManifestInfo
import dev.velox.downloader.data.model.StreamProtocol
import dev.velox.downloader.data.model.StreamSelectionSpec
import dev.velox.downloader.data.model.StreamVideoVariant
import dev.velox.downloader.ui.StreamUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.theme.VeloxColors
import kotlin.math.roundToInt

/**
 * AMOLED Pitch-Black Stream Quality & Format Studio Sheet:
 * Lets users inspect HLS (.m3u8), MPEG-DASH (.mpd), and direct media streams,
 * choose resolution/codec, pair an audio track or switch to Audio-Only,
 * pick container (MP4 / MKV / WebM / M4A / Opus / MP3), and download at peak speed
 * with lossless FFmpeg muxing.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StreamQualitySheet(
    state: StreamUiState,
    defaultSegments: Int,
    onConfirmDownload: (
        manifest: StreamManifestInfo,
        selection: StreamSelectionSpec,
        fileName: String,
        segmentCount: Int
    ) -> Unit,
    onDismiss: () -> Unit
) {
    if (state is StreamUiState.Idle) return

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        when (state) {
            is StreamUiState.Inspecting -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(
                        color = VeloxColors.CyanPrimary,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = stringResource(R.string.stream_inspecting_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = state.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            is StreamUiState.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = VeloxColors.CoralError,
                            modifier = Modifier.size(26.dp)
                        )
                        Text(
                            text = "Stream Inspection Failed",
                            style = MaterialTheme.typography.titleLarge,
                            color = VeloxColors.TextPrimary
                        )
                    }
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = VeloxColors.TextSecondary
                    )
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Text("Close", color = VeloxColors.TextPrimary)
                    }
                }
            }

            is StreamUiState.Ready -> {
                StreamReadyContent(
                    manifest = state.manifest,
                    defaultSegments = defaultSegments,
                    onConfirmDownload = onConfirmDownload,
                    onDismiss = onDismiss
                )
            }

            StreamUiState.Idle -> Unit
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamReadyContent(
    manifest: StreamManifestInfo,
    defaultSegments: Int,
    onConfirmDownload: (
        manifest: StreamManifestInfo,
        selection: StreamSelectionSpec,
        fileName: String,
        segmentCount: Int
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var audioOnly by remember(manifest.sourceUrl) {
        mutableStateOf(manifest.videoVariants.isEmpty() && manifest.audioTracks.isNotEmpty())
    }
    var selectedVideoId by remember(manifest.sourceUrl) {
        mutableStateOf(manifest.videoVariants.firstOrNull()?.id.orEmpty())
    }
    var selectedAudioId by remember(manifest.sourceUrl) {
        mutableStateOf(
            manifest.audioTracks.firstOrNull { it.isDefault }?.id
                ?: manifest.audioTracks.firstOrNull()?.id.orEmpty()
        )
    }
    var videoContainer by remember(manifest.sourceUrl) { mutableStateOf("mp4") }
    var audioContainer by remember(manifest.sourceUrl) { mutableStateOf("m4a") }
    var fileName by remember(manifest.sourceUrl) { mutableStateOf(manifest.suggestedTitle) }
    var threads by remember(manifest.sourceUrl) { mutableIntStateOf(defaultSegments.coerceIn(6, 32)) }

    val selectedVideo: StreamVideoVariant? = manifest.videoVariants.firstOrNull { it.id == selectedVideoId }
        ?: manifest.videoVariants.firstOrNull()

    val matchingAudioTracks: List<StreamAudioTrack> = remember(manifest.audioTracks, selectedVideo?.audioGroupId, audioOnly) {
        if (!audioOnly && !selectedVideo?.audioGroupId.isNullOrBlank()) {
            val grouped = manifest.audioTracks.filter { it.groupId == selectedVideo?.audioGroupId }
            if (grouped.isNotEmpty()) grouped else manifest.audioTracks
        } else {
            manifest.audioTracks
        }
    }

    val selectedAudio: StreamAudioTrack? = matchingAudioTracks.firstOrNull { it.id == selectedAudioId }
        ?: matchingAudioTracks.firstOrNull { it.isDefault }
        ?: matchingAudioTracks.firstOrNull()

    val activeContainer = if (audioOnly) audioContainer else videoContainer

    val combinedEstimatedBytes = remember(selectedVideo, selectedAudio, audioOnly) {
        if (audioOnly) {
            selectedAudio?.estimatedBytes?.takeIf { it > 0L } ?: -1L
        } else {
            val vBytes = selectedVideo?.estimatedBytes?.takeIf { it > 0L } ?: 0L
            val aBytes = if (selectedVideo?.hasEmbeddedAudio == false) {
                selectedAudio?.estimatedBytes?.takeIf { it > 0L } ?: 0L
            } else {
                0L
            }
            val sum = vBytes + aBytes
            if (sum > 0L) sum else -1L
        }
    }

    val isAutoBest = !audioOnly &&
        selectedVideo?.id == manifest.videoVariants.firstOrNull()?.id &&
        (selectedAudio == null || selectedAudio.id == matchingAudioTracks.firstOrNull()?.id)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + Protocol & Duration Pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.HighQuality,
                        contentDescription = null,
                        tint = VeloxColors.CyanPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = stringResource(R.string.stream_quality_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = VeloxColors.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val protoLabel = when (manifest.protocol) {
                        StreamProtocol.DASH -> "DASH • FFmpeg Mux"
                        StreamProtocol.LL_HLS -> "LL-HLS • Low-Latency"
                        StreamProtocol.HLS -> "HLS • FFmpeg Mux"
                        StreamProtocol.RTMP -> "RTMP • Live Capture"
                        StreamProtocol.RTSP -> "RTSP • Live Capture"
                        StreamProtocol.LIVE_STREAM -> "Live Protocol • FFmpeg"
                        StreamProtocol.DIRECT -> "Direct Media"
                    }
                    StreamMetaChip(label = protoLabel, accent = true)
                    if (manifest.fileTypeLabel.isNotBlank()) {
                        StreamMetaChip(label = manifest.fileTypeLabel, accent = false)
                    }
                    if (manifest.durationSeconds > 0.0) {
                        StreamMetaChip(label = formatDuration(manifest.durationSeconds), accent = false)
                    }
                    if (manifest.isLive || manifest.isLowLatency) {
                        StreamMetaChip(
                            label = if (manifest.isLowLatency) "LL-HLS" else "LIVE",
                            accent = false,
                            isWarning = true
                        )
                    }
                }
            }

            if (!isAutoBest && manifest.videoVariants.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(VeloxColors.EmeraldContainer)
                        .border(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.45f), RoundedCornerShape(percent = 50))
                        .clickable {
                            audioOnly = false
                            selectedVideoId = manifest.videoVariants.first().id
                            selectedAudioId = manifest.audioTracks.firstOrNull { it.isDefault }?.id
                                ?: manifest.audioTracks.firstOrNull()?.id.orEmpty()
                        }
                        .testTag("stream_auto_best_button")
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = VeloxColors.EmeraldSuccess, modifier = Modifier.size(14.dp))
                    Text("Best", style = MaterialTheme.typography.labelSmall, color = VeloxColors.EmeraldSuccess, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (manifest.isDrmProtected) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(VeloxColors.CoralContainer)
                    .border(1.dp, VeloxColors.CoralError.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = VeloxColors.CoralError, modifier = Modifier.size(20.dp))
                Text(
                    text = "This stream uses DRM encryption and cannot be downloaded.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VeloxColors.CoralError
                )
            }
        }

        // Video + Audio vs Audio-Only Mode Switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(VeloxColors.ObsidianCard)
                .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(18.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ModeSegmentTab(
                label = if (manifest.audioTracks.isNotEmpty()) "Video + Audio" else "Video",
                icon = Icons.Rounded.Videocam,
                selected = !audioOnly,
                enabled = manifest.videoVariants.isNotEmpty(),
                onClick = { audioOnly = false },
                modifier = Modifier.weight(1f).testTag("stream_mode_video")
            )
            ModeSegmentTab(
                label = "Audio Only",
                icon = Icons.Rounded.MusicNote,
                selected = audioOnly,
                enabled = true,
                onClick = { audioOnly = true },
                modifier = Modifier.weight(1f).testTag("stream_mode_audio")
            )
        }

        // Video Quality Cards — display ALL available variants sorted highest resolution & bitrate first
        if (!audioOnly && manifest.videoVariants.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Video Quality (${manifest.videoVariants.size} available)",
                    style = MaterialTheme.typography.titleSmall,
                    color = VeloxColors.TextSecondary
                )
                manifest.videoVariants.forEachIndexed { idx, variant ->
                    val isSelected = selectedVideo?.id == variant.id
                    val isBest = idx == 0
                    val variantTotalEst = if (!variant.hasEmbeddedAudio && selectedAudio != null && variant.estimatedBytes > 0L && selectedAudio.estimatedBytes > 0L) {
                        variant.estimatedBytes + selectedAudio.estimatedBytes
                    } else {
                        variant.estimatedBytes
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isSelected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                shape = RoundedCornerShape(18.dp)
                            )
                            .clickable { selectedVideoId = variant.id }
                            .testTag("stream_video_option_$idx")
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (isSelected) VeloxColors.CyanPrimary else VeloxColors.ObsidianElevated),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = VeloxColors.PitchBlack,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = variant.label,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = VeloxColors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    if (isBest) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(VeloxColors.EmeraldContainer)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "BEST",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = VeloxColors.EmeraldSuccess,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    if (variant.codecBadge.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(VeloxColors.ObsidianElevated)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = variant.codecBadge,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = VeloxColors.SkyGlow
                                            )
                                        }
                                    }
                                }
                                val metaParts = buildList {
                                    if (variant.width > 0 && variant.height > 0) add("${variant.width}×${variant.height}")
                                    if (variant.bandwidthBps > 0L) add(formatBitrate(variant.bandwidthBps))
                                    if (!variant.hasEmbeddedAudio && manifest.audioTracks.isNotEmpty()) add("+ Audio mux")
                                }
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        text = metaParts.joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (variantTotalEst > 0L) {
                            Text(
                                text = "~${FormatUtils.formatBytes(variantTotalEst)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // Audio Track Selector — display ALL available tracks
        if (matchingAudioTracks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (audioOnly) "Audio Track (${matchingAudioTracks.size})" else "Audio Track (Lossless FFmpeg Mux)",
                    style = MaterialTheme.typography.titleSmall,
                    color = VeloxColors.TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    matchingAudioTracks.forEachIndexed { idx, track ->
                        val isSelected = selectedAudio?.id == track.id
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                                .border(
                                    1.dp,
                                    if (isSelected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable { selectedAudioId = track.id }
                                .testTag("stream_audio_option_$idx")
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.TextTertiary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = buildString {
                                    append(track.label)
                                    if (track.estimatedBytes > 0L) append(" (~${FormatUtils.formatBytes(track.estimatedBytes)})")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.TextPrimary,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        // Output Container Selector
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Output Container",
                style = MaterialTheme.typography.titleSmall,
                color = VeloxColors.TextSecondary
            )
            val containers = if (audioOnly) {
                listOf("m4a" to "M4A", "flac" to "FLAC", "opus" to "Opus", "wav" to "WAV")
            } else {
                listOf("mp4" to "MP4 (Faststart)", "mkv" to "MKV (Lossless)", "webm" to "WebM")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                containers.forEach { (ext, label) ->
                    val isSelected = activeContainer == ext
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                            .border(
                                1.dp,
                                if (isSelected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                if (audioOnly) audioContainer = ext else videoContainer = ext
                            }
                            .testTag("stream_container_$ext"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
            // Live Pre-Download Specification Summary (Resolution, Codec, Bitrate, Format, Size)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(VeloxColors.ObsidianCard)
                    .border(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Quality", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                        val qualityText = if (audioOnly) {
                            selectedAudio?.codecBadge?.ifBlank { "Audio" } ?: "Audio"
                        } else {
                            selectedVideo?.let { v ->
                                buildString {
                                    if (v.width > 0 && v.height > 0) append("${v.width}×${v.height}")
                                    else append(v.label)
                                    if (v.fps >= 24f) append(" ${v.fps.toInt()}fps")
                                }
                            } ?: "Original"
                        }
                        Text(
                            text = qualityText,
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(modifier = Modifier.weight(1.2f)) {
                        Text("Codec", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                        val codecLine = buildList {
                            if (!audioOnly && !selectedVideo?.codecBadge.isNullOrBlank()) add(selectedVideo!!.codecBadge)
                            if (!selectedAudio?.codecBadge.isNullOrBlank()) add(selectedAudio!!.codecBadge)
                        }.joinToString(" + ").ifBlank { "Pass-through" }
                        Text(
                            text = codecLine,
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.SkyGlow,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(modifier = Modifier.weight(0.95f), horizontalAlignment = Alignment.End) {
                        Text("Est. Size", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                        Text(
                            text = when {
                                combinedEstimatedBytes > 0L -> "~${FormatUtils.formatBytes(combinedEstimatedBytes)}"
                                manifest.isLive -> "Live"
                                else -> "Auto"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val totalBps = if (audioOnly) {
                        selectedAudio?.bandwidthBps ?: 0L
                    } else {
                        (selectedVideo?.bandwidthBps ?: 0L) +
                            if (selectedVideo?.hasEmbeddedAudio == false) (selectedAudio?.bandwidthBps ?: 0L) else 0L
                    }
                    Text(
                        text = buildString {
                            append("Container: ${activeContainer.uppercase()}")
                            if (totalBps > 0L) append(" • ${formatBitrate(totalBps)}")
                            if (manifest.durationSeconds > 0.0) append(" • ${formatDuration(manifest.durationSeconds)}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // File Name Input
        OutlinedTextField(
            value = fileName,
            onValueChange = { fileName = it },
            label = { Text("File Name", color = VeloxColors.TextSecondary) },
            suffix = { Text(".$activeContainer", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold) },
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
            modifier = Modifier
                .fillMaxWidth()
                .testTag("stream_filename_input")
        )

        // Parallel TCP Connections Slider
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.add_threads_label), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                Text("$threads TCP threads", style = MaterialTheme.typography.labelMedium, color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = threads.toFloat(),
                onValueChange = { threads = it.roundToInt().coerceIn(4, 32) },
                valueRange = 4f..32f,
                steps = 27,
                colors = SliderDefaults.colors(
                    thumbColor = VeloxColors.CyanPrimary,
                    activeTrackColor = VeloxColors.CyanPrimary,
                    inactiveTrackColor = VeloxColors.ObsidianElevated
                )
            )
        }

        // Action Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                modifier = Modifier
                    .weight(0.75f)
                    .height(54.dp)
            ) {
                Text("Cancel", color = VeloxColors.TextSecondary)
            }
            Button(
                onClick = {
                    val spec = StreamSelectionSpec(
                        protocol = manifest.protocol,
                        videoVariantId = if (audioOnly) "" else selectedVideo?.id.orEmpty(),
                        videoMediaUrl = if (audioOnly) "" else selectedVideo?.mediaUrl.orEmpty(),
                        videoCodecBadge = if (audioOnly) "" else selectedVideo?.codecBadge.orEmpty(),
                        videoLabel = if (audioOnly) "" else selectedVideo?.label.orEmpty(),
                        audioTrackId = selectedAudio?.id.orEmpty(),
                        audioMediaUrl = selectedAudio?.mediaUrl.orEmpty(),
                        audioCodecBadge = selectedAudio?.codecBadge.orEmpty(),
                        audioOnly = audioOnly,
                        outputContainer = activeContainer,
                        estimatedTotalBytes = combinedEstimatedBytes
                    )
                    onConfirmDownload(manifest, spec, fileName.trim().ifBlank { manifest.suggestedTitle }, threads)
                },
                enabled = !manifest.isDrmProtected && (audioOnly || selectedVideo != null),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack,
                    disabledContainerColor = VeloxColors.ObsidianElevated,
                    disabledContentColor = VeloxColors.TextTertiary
                ),
                modifier = Modifier
                    .weight(1.65f)
                    .height(54.dp)
                    .testTag("stream_start_download_button")
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(6.dp))
                val cta = buildString {
                    if (audioOnly) {
                        append("Audio ${activeContainer.uppercase()}")
                    } else {
                        append(selectedVideo?.label?.substringBefore(' ') ?: "Best")
                        append(" ${activeContainer.uppercase()}")
                    }
                    if (combinedEstimatedBytes > 0L) {
                        append(" • ~${FormatUtils.formatBytes(combinedEstimatedBytes)}")
                    }
                }
                Text(
                    text = cta,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun StreamMetaChip(label: String, accent: Boolean, isWarning: Boolean = false) {
    val bg = when {
        isWarning -> VeloxColors.CoralContainer
        accent -> VeloxColors.CyanContainer
        else -> VeloxColors.ObsidianElevated
    }
    val fg = when {
        isWarning -> VeloxColors.CoralError
        accent -> VeloxColors.CyanPrimary
        else -> VeloxColors.TextSecondary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ModeSegmentTab(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianCard)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = when {
                !enabled -> VeloxColors.TextTertiary
                selected -> VeloxColors.PitchBlack
                else -> VeloxColors.TextSecondary
            },
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = when {
                !enabled -> VeloxColors.TextTertiary
                selected -> VeloxColors.PitchBlack
                else -> VeloxColors.TextSecondary
            },
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

private fun formatDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0L)
    val hrs = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs) else "%d:%02d".format(mins, secs)
}

private fun formatBitrate(bps: Long): String {
    return if (bps >= 1_000_000L) {
        "%.1f Mbps".format(bps / 1_000_000.0)
    } else {
        "${bps / 1000L} kbps"
    }
}
