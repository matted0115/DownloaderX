package dev.velox.downloader.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.engine.LiveSegmentSnapshot
import dev.velox.downloader.ui.theme.VeloxColors

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OneUiSurfaceCard(
    modifier: Modifier = Modifier,
    containerColor: Color = VeloxColors.ObsidianCard,
    borderColor: Color = VeloxColors.HairlineBorder,
    cornerRadius: Dp = 24.dp,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val interactionMod = when {
        onClick != null && onLongClick != null -> Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick
        )
        onClick != null -> Modifier.clickable(onClick = onClick)
        else -> Modifier
    }
    Surface(
        modifier = modifier
            .clip(shape)
            .then(interactionMod),
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(content = content)
    }
}

@Composable
fun SegmentProgressStrip(
    totalBytes: Long,
    downloadedBytes: Long,
    status: DownloadStatus,
    segments: List<LiveSegmentSnapshot>,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp
) {
    val activeColor = when (status) {
        DownloadStatus.COMPLETED -> VeloxColors.EmeraldSuccess
        DownloadStatus.FAILED -> VeloxColors.CoralError
        DownloadStatus.PAUSED -> VeloxColors.AmberPaused
        else -> VeloxColors.CyanPrimary
    }
    val secondaryActiveColor = VeloxColors.SkyGlow
    val trackColor = VeloxColors.ObsidianElevated

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(percent = 50))
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = radius
        )

        if (status == DownloadStatus.COMPLETED) {
            drawRoundRect(
                color = VeloxColors.EmeraldSuccess,
                topLeft = Offset.Zero,
                size = size,
                cornerRadius = radius
            )
            return@Canvas
        }

        if (totalBytes > 0L && segments.isNotEmpty()) {
            val totalF = totalBytes.toFloat()
            val gapPx = if (segments.size > 1) 1.dp.toPx() else 0f
            for (seg in segments) {
                val segStartX = (seg.startByte.toFloat() / totalF) * size.width
                val segDownloaded = seg.downloadedBytes
                if (segDownloaded <= 0L) continue
                val segFillW = ((segDownloaded.toFloat() / totalF) * size.width - gapPx * 0.35f).coerceAtLeast(2f)
                val segColor = if (seg.active) activeColor else secondaryActiveColor.copy(alpha = 0.72f)
                drawRoundRect(
                    color = segColor,
                    topLeft = Offset(segStartX.coerceIn(0f, size.width - 1f), 0f),
                    size = Size(segFillW.coerceAtMost(size.width - segStartX), size.height),
                    cornerRadius = CornerRadius(size.height / 3f, size.height / 3f)
                )
            }
        } else if (totalBytes > 0L) {
            val fraction = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            if (fraction > 0f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset.Zero,
                    size = Size(size.width * fraction, size.height),
                    cornerRadius = radius
                )
            }
        }
    }
}

@Composable
fun SpeedSparklineChart(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    lineColor: Color = VeloxColors.CyanPrimary
) {
    val peak = samples.maxOrNull()?.coerceAtLeast(1024L) ?: 1024L
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(VeloxColors.ObsidianSurface, RoundedCornerShape(18.dp))
            .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            for (i in 1..2) {
                val y = (h / 3f) * i
                drawLine(
                    color = VeloxColors.HairlineBorder.copy(alpha = 0.5f),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            if (samples.size < 2) {
                drawLine(
                    color = lineColor.copy(alpha = 0.24f),
                    start = Offset(0f, h - 2.dp.toPx()),
                    end = Offset(w, h - 2.dp.toPx()),
                    strokeWidth = 2.dp.toPx()
                )
                return@Canvas
            }

            val stepX = w / (samples.size - 1).coerceAtLeast(1)
            val strokePath = Path()
            val fillPath = Path()

            samples.forEachIndexed { index, value ->
                val x = index * stepX
                val ratio = (value.toFloat() / peak.toFloat()).coerceIn(0f, 1f)
                val y = h - (ratio * (h - 8.dp.toPx())) - 4.dp.toPx()
                if (index == 0) {
                    strokePath.moveTo(x, y)
                    fillPath.moveTo(x, h)
                    fillPath.lineTo(x, y)
                } else {
                    val prevX = (index - 1) * stepX
                    val prevRatio = (samples[index - 1].toFloat() / peak.toFloat()).coerceIn(0f, 1f)
                    val prevY = h - (prevRatio * (h - 8.dp.toPx())) - 4.dp.toPx()
                    val midX = (prevX + x) / 2f
                    strokePath.cubicTo(midX, prevY, midX, y, x, y)
                    fillPath.cubicTo(midX, prevY, midX, y, x, y)
                }
            }

            fillPath.lineTo(w, h)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.30f), lineColor.copy(alpha = 0.01f))
                )
            )
            drawPath(
                path = strokePath,
                color = lineColor,
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        Text(
            text = "Peak ${FormatUtils.formatSpeed(samples.maxOrNull() ?: 0L)}",
            style = MaterialTheme.typography.labelSmall,
            color = VeloxColors.TextTertiary,
            modifier = Modifier.align(Alignment.TopEnd)
        )
    }
}

@Composable
fun CategoryIconBadge(
    category: DownloadCategory,
    modifier: Modifier = Modifier
) {
    val (icon: ImageVector, tint: Color, bg: Color) = when (category) {
        DownloadCategory.VIDEO -> Triple(Icons.Outlined.Movie, VeloxColors.CyanPrimary, VeloxColors.CyanContainer)
        DownloadCategory.AUDIO -> Triple(Icons.Outlined.AudioFile, VeloxColors.VioletAccent, Color(0xFF1D1531))
        DownloadCategory.ARCHIVE -> Triple(Icons.Outlined.FolderZip, VeloxColors.AmberPaused, VeloxColors.AmberContainer)
        DownloadCategory.DOCUMENT -> Triple(Icons.Outlined.Description, VeloxColors.SkyGlow, Color(0xFF0A2030))
        DownloadCategory.APP -> Triple(Icons.Outlined.Android, VeloxColors.EmeraldSuccess, VeloxColors.EmeraldContainer)
        DownloadCategory.IMAGE -> Triple(Icons.Outlined.Image, Color(0xFFF472B6), Color(0xFF2B101F))
        DownloadCategory.OTHER -> Triple(Icons.AutoMirrored.Outlined.InsertDriveFile, VeloxColors.TextSecondary, VeloxColors.ObsidianElevated)
    }

    Box(
        modifier = modifier
            .size(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, tint.copy(alpha = 0.24f), RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = category.label,
            tint = tint,
            modifier = Modifier.size(21.dp)
        )
    }
}

@Composable
fun StatusPill(
    status: DownloadStatus,
    modifier: Modifier = Modifier
) {
    val (label, textColor, bgColor) = when (status) {
        DownloadStatus.DOWNLOADING -> Triple("Active", VeloxColors.CyanPrimary, VeloxColors.CyanContainer)
        DownloadStatus.PROBING -> Triple("Connecting", VeloxColors.SkyGlow, Color(0xFF082235))
        DownloadStatus.QUEUED -> Triple("Queued", VeloxColors.TextSecondary, VeloxColors.ObsidianElevated)
        DownloadStatus.PAUSED -> Triple("Paused", VeloxColors.AmberPaused, VeloxColors.AmberContainer)
        DownloadStatus.COMPLETED -> Triple("Done", VeloxColors.EmeraldSuccess, VeloxColors.EmeraldContainer)
        DownloadStatus.FAILED -> Triple("Failed", VeloxColors.CoralError, VeloxColors.CoralContainer)
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(textColor)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            fontWeight = FontWeight.SemiBold
        )
    }
}

enum class VeloxTab(val label: String, val icon: ImageVector, val testTag: String) {
    DOWNLOADS("Downloads", Icons.Rounded.Download, "nav_tab_downloads"),
    BROWSER("Browser", Icons.Rounded.Language, "nav_tab_browser"),
    SETTINGS("Settings", Icons.Rounded.Tune, "nav_tab_settings")
}

/**
 * Clean 3-tab Samsung One UI 7 bottom bar on pitch-black AMOLED with edge-to-edge gesture bar insets.
 */
@Composable
fun VeloxBottomNavBar(
    selectedTab: VeloxTab,
    activeCount: Int,
    onSelectTab: (VeloxTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(VeloxColors.PitchBlack)
            .navigationBarsPadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(VeloxColors.SubtleDivider)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            VeloxTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                val contentTint = if (selected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onSelectTab(tab) }
                        .testTag(tab.testTag)
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(if (selected) VeloxColors.CyanContainer else Color.Transparent)
                                .border(
                                    width = if (selected) 1.dp else 0.dp,
                                    color = if (selected) VeloxColors.CyanPrimary.copy(alpha = 0.25f) else Color.Transparent,
                                    shape = RoundedCornerShape(percent = 50)
                                )
                                .padding(horizontal = 20.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = contentTint,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        if (tab == VeloxTab.DOWNLOADS && activeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .clip(CircleShape)
                                    .background(VeloxColors.CyanPrimary)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = activeCount.toString(),
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp,
                                    color = VeloxColors.PitchBlack,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = contentTint,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
