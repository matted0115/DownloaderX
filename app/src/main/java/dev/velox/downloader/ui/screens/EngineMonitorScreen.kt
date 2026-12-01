package dev.velox.downloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.ui.VeloxUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.components.SpeedSparklineChart
import dev.velox.downloader.ui.theme.VeloxColors

private val speedLimitPresetsKbps = listOf(
    0L to "Unlimited",
    2048L to "2 MB/s",
    5120L to "5 MB/s",
    10240L to "10 MB/s",
    25600L to "25 MB/s",
    51200L to "50 MB/s"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EngineMonitorScreen(
    uiState: VeloxUiState,
    onSetSpeedLimitKbps: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearCompleted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val completedCount = uiState.allTasks.count { it.task.status == DownloadStatus.COMPLETED }
    val queuedCount = uiState.allTasks.count { it.task.status == DownloadStatus.QUEUED }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .statusBarsPadding()
    ) {
        item {
            Text(
                text = stringResource(R.string.speed_title),
                style = MaterialTheme.typography.headlineLarge,
                color = VeloxColors.TextPrimary
            )
        }

        item {
            OneUiSurfaceCard(
                containerColor = VeloxColors.ObsidianCard,
                borderColor = if (uiState.telemetry.activeTaskCount > 0) {
                    VeloxColors.CyanPrimary.copy(alpha = 0.35f)
                } else {
                    VeloxColors.HairlineBorder
                },
                cornerRadius = 24.dp
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column {
                            Text(
                                text = "Current Throughput",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextTertiary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = FormatUtils.formatSpeed(uiState.telemetry.aggregateSpeedBytesPerSec),
                                style = MaterialTheme.typography.displaySmall,
                                color = if (uiState.telemetry.activeTaskCount > 0) VeloxColors.CyanPrimary else VeloxColors.TextPrimary
                            )
                        }
                        Text(
                            text = if (uiState.settings.turboModeEnabled) "Turbo Auto" else "Manual",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.CyanPrimary
                        )
                    }

                    SpeedSparklineChart(
                        samples = uiState.telemetry.aggregateSpeedHistory,
                        modifier = Modifier.height(136.dp)
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatCard(
                        title = "Active Threads",
                        value = "${uiState.telemetry.activeThreadCount}",
                        subtitle = "Up to ${uiState.settings.defaultSegments} per file",
                        accent = uiState.telemetry.activeThreadCount > 0,
                        modifier = Modifier.weight(1f)
                    )
                    StatCard(
                        title = "Running / Queued",
                        value = "${uiState.telemetry.activeTaskCount} / $queuedCount",
                        subtitle = "Max ${uiState.settings.maxConcurrentTasks} concurrent",
                        accent = false,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatCard(
                        title = "Completed",
                        value = "$completedCount",
                        subtitle = "of ${uiState.allTasks.size} total",
                        accent = false,
                        modifier = Modifier.weight(1f)
                    )
                    StatCard(
                        title = "Local Storage",
                        value = FormatUtils.formatBytes(uiState.localStorageBytes),
                        subtitle = "${uiState.settings.bufferSizeKb} KB write buffer",
                        accent = false,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        item {
            OneUiSurfaceCard(
                containerColor = VeloxColors.ObsidianCard,
                cornerRadius = 24.dp
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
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
                            text = FormatUtils.formatSpeedLimit(uiState.settings.globalSpeedLimitKbps),
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        speedLimitPresetsKbps.forEach { (kbps, label) ->
                            val selected = uiState.settings.globalSpeedLimitKbps == kbps
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianElevated)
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

        item {
            OneUiSurfaceCard(
                containerColor = VeloxColors.ObsidianCard,
                cornerRadius = 24.dp
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.speed_queue_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = VeloxColors.TextPrimary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onResumeAll,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VeloxColors.CyanPrimary,
                                contentColor = VeloxColors.PitchBlack
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("engine_resume_all_button")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Resume All", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = onPauseAll,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.AmberPaused.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("engine_pause_all_button")
                        ) {
                            Icon(
                                Icons.Rounded.Pause,
                                contentDescription = null,
                                tint = VeloxColors.AmberPaused,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pause All", color = VeloxColors.AmberPaused)
                        }
                    }

                    OutlinedButton(
                        onClick = onClearCompleted,
                        enabled = completedCount > 0,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("engine_clear_completed_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            tint = VeloxColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${stringResource(R.string.speed_clear_completed)} ($completedCount)",
                            color = if (completedCount > 0) VeloxColors.TextPrimary else VeloxColors.TextTertiary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(
    title: String,
    value: String,
    subtitle: String,
    accent: Boolean,
    modifier: Modifier = Modifier
) {
    OneUiSurfaceCard(
        containerColor = VeloxColors.ObsidianCard,
        borderColor = if (accent) VeloxColors.CyanPrimary.copy(alpha = 0.35f) else VeloxColors.HairlineBorder,
        cornerRadius = 22.dp,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = VeloxColors.TextTertiary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                color = if (accent) VeloxColors.CyanPrimary else VeloxColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = VeloxColors.TextSecondary
            )
        }
    }
}
