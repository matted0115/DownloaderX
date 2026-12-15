package dev.velox.downloader.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.TaskPriority
import dev.velox.downloader.engine.LiveSegmentSnapshot
import dev.velox.downloader.ui.theme.VeloxColors

/**
 * AMOLED pitch-black Samsung One UI 7 card surface calibrated for 480 DPI (3.0x density)
 * with a top-lit vertical specular hairline border and optional tap/long-press.
 */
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
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val interactiveMod = when {
        onClick != null || onLongClick != null -> modifier.clip(shape).combinedClickable(
            onClick = { onClick?.invoke() },
            onLongClick = onLongClick
        )
        else -> modifier
    }
    val borderStroke = remember(borderColor) {
        val topTint = if (borderColor == VeloxColors.HairlineBorder) {
            VeloxColors.SpecularBorder
        } else {
            borderColor
        }
        val bottomTint = borderColor.copy(alpha = (borderColor.alpha * 0.48f).coerceAtLeast(0.20f))
        BorderStroke(
            width = 0.67.dp, // Exact 2 physical pixels at 480 DPI (3.0x density)
            brush = Brush.verticalGradient(colors = listOf(topTint, bottomTint))
        )
    }

    Surface(
        modifier = interactiveMod,
        shape = shape,
        color = containerColor,
        border = borderStroke
    ) {
        Column(content = content)
    }
}

/**
 * Shared AMOLED pitch-black outlined text field colors for consistent 480-DPI crispness.
 */
@Composable
fun veloxTextFieldColors(
    containerColor: Color = VeloxColors.ObsidianCard,
    focusedBorderColor: Color = VeloxColors.CyanPrimary
): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = focusedBorderColor,
    unfocusedBorderColor = VeloxColors.HairlineBorder,
    focusedContainerColor = containerColor,
    unfocusedContainerColor = containerColor,
    focusedTextColor = VeloxColors.TextPrimary,
    unfocusedTextColor = VeloxColors.TextPrimary,
    focusedLabelColor = focusedBorderColor,
    unfocusedLabelColor = VeloxColors.TextSecondary,
    cursorColor = focusedBorderColor
)

/**
 * Multi-segment progress bar visualizing parallel TCP workers along the file byte range.
 */
@Composable
fun SegmentProgressStrip(
    totalBytes: Long,
    downloadedBytes: Long,
    status: DownloadStatus,
    segments: List<LiveSegmentSnapshot>,
    modifier: Modifier = Modifier,
    height: Dp = 7.dp
) {
    val activeColor = when (status) {
        DownloadStatus.COMPLETED -> VeloxColors.EmeraldSuccess
        DownloadStatus.MUXING -> VeloxColors.VioletAccent
        DownloadStatus.PAUSED -> VeloxColors.AmberPaused
        DownloadStatus.FAILED -> VeloxColors.CoralError
        else -> VeloxColors.CyanPrimary
    }
    val glowColor = when (status) {
        DownloadStatus.COMPLETED -> VeloxColors.EmeraldSuccess
        DownloadStatus.MUXING -> VeloxColors.CyanPrimary
        DownloadStatus.PAUSED -> VeloxColors.AmberPaused
        DownloadStatus.FAILED -> VeloxColors.CoralError
        else -> VeloxColors.SkyGlow
    }

    val isIndeterminate = totalBytes <= 0L &&
        (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.PROBING || status == DownloadStatus.MUXING)
    val sweepFraction = if (isIndeterminate) {
        val transition = rememberInfiniteTransition(label = "indeterminate_sweep")
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1250, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "sweep_x"
        ).value
    } else {
        0f
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(percent = 50))
    ) {
        val w = size.width
        val h = size.height
        val radius = CornerRadius(h / 2f, h / 2f)

        drawRoundRect(
            color = VeloxColors.ObsidianElevated,
            topLeft = Offset.Zero,
            size = Size(w, h),
            cornerRadius = radius
        )

        if (status == DownloadStatus.COMPLETED) {
            drawRoundRect(
                brush = Brush.horizontalGradient(listOf(VeloxColors.EmeraldSuccess, Color(0xFF34F5A8))),
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = radius
            )
            return@Canvas
        }

        if (totalBytes > 0L && segments.size > 1) {
            for (seg in segments) {
                val startFrac = (seg.startByte.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                val segDoneFrac = (seg.downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                if (segDoneFrac <= 0f) continue
                val segX = startFrac * w
                val segW = (segDoneFrac * w).coerceAtLeast(3f).coerceAtMost(w - segX)
                val isActiveSeg = seg.active && status == DownloadStatus.DOWNLOADING
                drawRoundRect(
                    brush = if (isActiveSeg) {
                        Brush.horizontalGradient(
                            colors = listOf(activeColor, VeloxColors.CyanGlow),
                            startX = segX,
                            endX = segX + segW
                        )
                    } else {
                        Brush.horizontalGradient(
                            colors = listOf(activeColor.copy(alpha = 0.85f), glowColor.copy(alpha = 0.9f)),
                            startX = segX,
                            endX = segX + segW
                        )
                    },
                    topLeft = Offset(segX, 0f),
                    size = Size(segW, h),
                    cornerRadius = CornerRadius(h / 3f, h / 3f)
                )
                // Crisp luminous leading edge for active TCP workers
                if (isActiveSeg && segW > 4f) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f),
                        radius = (h * 0.36f).coerceAtLeast(1.8f),
                        center = Offset((segX + segW - h * 0.35f).coerceIn(segX, w), h / 2f)
                    )
                }
            }
        } else if (totalBytes > 0L) {
            val fraction = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            if (fraction > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(activeColor, glowColor)),
                    topLeft = Offset.Zero,
                    size = Size((w * fraction).coerceAtLeast(h), h),
                    cornerRadius = radius
                )
            }
        } else if (isIndeterminate) {
            val bandW = w * 0.44f
            val startX = (sweepFraction * w) - (bandW * 0.5f)
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, activeColor, VeloxColors.CyanGlow, Color.Transparent),
                    startX = startX,
                    endX = startX + bandW
                ),
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = radius
            )
        }
    }
}

/**
 * Live throughput sparkline waveform on pitch-black AMOLED.
 */
@Composable
fun SpeedSparklineChart(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    lineColor: Color = VeloxColors.CyanPrimary,
    showPeakLabel: Boolean = false
) {
    val peak = remember(samples) { samples.maxOrNull() ?: 0L }
    val cardShape = remember { RoundedCornerShape(18.dp) }
    val pillShape = remember { RoundedCornerShape(percent = 50) }
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val gridDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f) }
    val fillBrush = remember(lineColor) {
        Brush.verticalGradient(
            colors = listOf(
                lineColor.copy(alpha = 0.34f),
                lineColor.copy(alpha = 0.08f),
                Color.Transparent
            )
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(VeloxColors.PitchBlack)
            .border(0.67.dp, VeloxColors.HairlineBorder, cardShape)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 10.dp)
        ) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            val gridStrokePx = 0.67.dp.toPx()
            for (i in 1..2) {
                val y = (h / 3f) * i
                drawLine(
                    color = VeloxColors.SubtleDivider,
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = gridStrokePx,
                    pathEffect = gridDashEffect
                )
            }

            if (samples.size < 2) {
                drawLine(
                    color = lineColor.copy(alpha = 0.25f),
                    start = Offset(0f, h - 2f),
                    end = Offset(w, h - 2f),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                return@Canvas
            }

            val maxVal = (peak.coerceAtLeast(128 * 1024L)).toFloat()
            val stepX = w / (samples.size - 1).coerceAtLeast(1)
            val verticalPad = 3.dp.toPx()
            val usableH = (h - verticalPad * 2f).coerceAtLeast(1f)

            linePath.reset()
            fillPath.reset()

            var prevX = 0f
            var prevY = h - verticalPad
            for (idx in samples.indices) {
                val x = idx * stepX
                val normalized = (samples[idx].toFloat() / maxVal).coerceIn(0f, 1f)
                val y = h - (normalized * usableH) - verticalPad
                if (idx == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, h)
                    fillPath.lineTo(x, y)
                } else {
                    val ctrlX = (prevX + x) * 0.5f
                    linePath.cubicTo(ctrlX, prevY, ctrlX, y, x, y)
                    fillPath.cubicTo(ctrlX, prevY, ctrlX, y, x, y)
                }
                prevX = x
                prevY = y
            }

            fillPath.lineTo(w, h)
            fillPath.close()

            drawPath(path = fillPath, brush = fillBrush)

            // Crisp OLED outer bloom stroke calibrated for 480 DPI panels
            drawPath(
                path = linePath,
                color = lineColor.copy(alpha = 0.22f),
                style = Stroke(
                    width = 5.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
            drawPath(
                path = linePath,
                color = lineColor,
                style = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            drawCircle(
                color = lineColor.copy(alpha = 0.34f),
                radius = 6.dp.toPx(),
                center = Offset(w, prevY)
            )
            drawCircle(
                color = Color.White,
                radius = 2.3.dp.toPx(),
                center = Offset(w, prevY)
            )
        }

        if (showPeakLabel && peak > 0L) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clip(pillShape)
                    .background(VeloxColors.ObsidianElevated.copy(alpha = 0.92f))
                    .border(0.67.dp, VeloxColors.HairlineBorder, pillShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "PEAK ${FormatUtils.formatSpeed(peak)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = VeloxColors.TextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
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
            .border(1.dp, tint.copy(alpha = 0.26f), RoundedCornerShape(14.dp)),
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
        DownloadStatus.MUXING -> Triple("Muxing", VeloxColors.VioletAccent, Color(0xFF1D1531))
        DownloadStatus.QUEUED -> Triple("Queued", VeloxColors.TextSecondary, VeloxColors.ObsidianElevated)
        DownloadStatus.PAUSED -> Triple("Paused", VeloxColors.AmberPaused, VeloxColors.AmberContainer)
        DownloadStatus.COMPLETED -> Triple("Done", VeloxColors.EmeraldSuccess, VeloxColors.EmeraldContainer)
        DownloadStatus.FAILED -> Triple("Failed", VeloxColors.CoralError, VeloxColors.CoralContainer)
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(bgColor)
            .border(0.75.dp, textColor.copy(alpha = 0.28f), RoundedCornerShape(percent = 50))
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

@Composable
fun PriorityBadge(
    priority: TaskPriority,
    modifier: Modifier = Modifier
) {
    if (priority == TaskPriority.NORMAL) return
    val (label, tint, bg) = when (priority) {
        TaskPriority.HIGH -> Triple("HIGH", VeloxColors.AmberPaused, VeloxColors.AmberContainer)
        TaskPriority.LOW -> Triple("LOW", VeloxColors.TextSecondary, VeloxColors.ObsidianElevated)
        TaskPriority.NORMAL -> return
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(0.5.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun MirrorCountBadge(
    count: Int,
    modifier: Modifier = Modifier
) {
    if (count <= 0) return
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(VeloxColors.CyanContainer)
            .border(0.5.dp, VeloxColors.CyanPrimary.copy(alpha = 0.38f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = "+${count}M",
            style = MaterialTheme.typography.labelSmall,
            color = VeloxColors.CyanPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}

enum class VeloxTab(val label: String, val icon: ImageVector, val testTag: String) {
    DOWNLOADS("Downloads", Icons.Rounded.Download, "nav_tab_downloads"),
    BROWSER("Browser", Icons.Rounded.Language, "nav_tab_browser"),
    SETTINGS("Settings", Icons.Rounded.Tune, "nav_tab_settings")
}

/**
 * Clean 3-tab AMOLED One UI 7 bottom bar for Portrait / Compact screens.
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
                .height(0.75.dp)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            VeloxColors.SubtleDivider,
                            VeloxColors.LuminousBorder,
                            VeloxColors.SubtleDivider
                        )
                    )
                )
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
                                    color = if (selected) VeloxColors.CyanPrimary.copy(alpha = 0.28f) else Color.Transparent,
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

/**
 * Adaptive AMOLED Left Navigation Rail for Landscape, Foldables, and Tablets.
 */
@Composable
fun VeloxNavigationRail(
    selectedTab: VeloxTab,
    activeCount: Int,
    aggregateSpeedBytesPerSec: Long,
    onSelectTab: (VeloxTab) -> Unit,
    onQuickAdd: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxHeight()
            .background(VeloxColors.PitchBlack)
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .width(84.dp)
                .fillMaxHeight()
                .padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(VeloxColors.CyanPrimary)
                        .clickable(onClick = onQuickAdd)
                        .testTag("rail_quick_add_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Add download",
                        tint = VeloxColors.PitchBlack,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                VeloxTab.entries.forEach { tab ->
                    val selected = tab == selectedTab
                    val tint = if (selected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onSelectTab(tab) }
                            .testTag(tab.testTag)
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(if (selected) VeloxColors.CyanContainer else Color.Transparent)
                                    .border(
                                        width = if (selected) 1.dp else 0.dp,
                                        color = if (selected) VeloxColors.CyanPrimary.copy(alpha = 0.28f) else Color.Transparent,
                                        shape = RoundedCornerShape(percent = 50)
                                    )
                                    .padding(horizontal = 16.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = tint,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            if (tab == VeloxTab.DOWNLOADS && activeCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 4.dp)
                                        .clip(CircleShape)
                                        .background(VeloxColors.CyanPrimary)
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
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
                            fontSize = 10.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = tint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (activeCount > 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(VeloxColors.CyanContainer)
                        .border(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = FormatUtils.formatSpeed(aggregateSpeedBytesPerSec),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.sp,
                        color = VeloxColors.CyanPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Clip
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(4.dp))
            }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(VeloxColors.SubtleDivider)
        )
    }
}
