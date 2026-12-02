package dev.velox.downloader.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.velox.downloader.R
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.ui.VeloxUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.SpeedSparklineChart
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToLong

private val speedLimitPresetsKbps = listOf(
    0L to "Unlimited",
    1024L to "1 MB/s",
    2048L to "2 MB/s",
    5120L to "5 MB/s",
    10240L to "10 MB/s",
    25600L to "25 MB/s"
)

/**
 * Scrollable on-demand Speed & Bandwidth modal sheet (works cleanly in both portrait & landscape).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SpeedControlSheet(
    uiState: VeloxUiState,
    telemetryFlow: StateFlow<EngineTelemetry>,
    onSetSpeedLimitKbps: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val telemetry by telemetryFlow.collectAsStateWithLifecycle()
    val limitKbps = uiState.settings.globalSpeedLimitKbps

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
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.speed_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = VeloxColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = FormatUtils.formatSpeed(telemetry.aggregateSpeedBytesPerSec),
                        style = MaterialTheme.typography.displaySmall,
                        color = if (telemetry.activeTaskCount > 0) VeloxColors.CyanPrimary else VeloxColors.TextPrimary
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${telemetry.activeThreadCount} active TCP threads",
                        style = MaterialTheme.typography.labelMedium,
                        color = VeloxColors.SkyGlow
                    )
                    Text(
                        text = if (uiState.settings.turboModeEnabled) "Multi-TCP Turbo" else "Manual",
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.TextTertiary
                    )
                }
            }

            SpeedSparklineChart(
                samples = telemetry.aggregateSpeedHistory,
                showPeakLabel = true,
                modifier = Modifier.height(116.dp)
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.speed_limit_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = FormatUtils.formatSpeedLimit(limitKbps),
                        style = MaterialTheme.typography.labelMedium,
                        color = VeloxColors.CyanPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }

                Slider(
                    value = (limitKbps.coerceIn(0L, 51200L) / 512f),
                    onValueChange = { step ->
                        val kbps = (step.roundToLong() * 512L).coerceIn(0L, 51200L)
                        onSetSpeedLimitKbps(kbps)
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = VeloxColors.CyanPrimary,
                        activeTrackColor = VeloxColors.CyanPrimary,
                        inactiveTrackColor = VeloxColors.ObsidianElevated
                    ),
                    modifier = Modifier.testTag("speed_limit_slider")
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    speedLimitPresetsKbps.forEach { (kbps, label) ->
                        val selected = limitKbps == kbps
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianCard)
                                .border(
                                    1.dp,
                                    if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable { onSetSpeedLimitKbps(kbps) }
                                .testTag("speed_limit_chip_$kbps")
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) VeloxColors.PitchBlack else VeloxColors.TextPrimary,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}
