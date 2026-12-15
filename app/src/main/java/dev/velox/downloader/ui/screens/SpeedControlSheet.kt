package dev.velox.downloader.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.velox.downloader.R
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.NetworkBenchmarkUiState
import dev.velox.downloader.ui.VeloxUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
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
 * Scrollable on-demand Speed, Bandwidth Cap & Live Multi-Socket Network Benchmark sheet
 * tuned for 480 DPI 120Hz AMOLED displays in both portrait & landscape.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SpeedControlSheet(
    uiState: VeloxUiState,
    telemetryFlow: StateFlow<EngineTelemetry>,
    benchmarkState: NetworkBenchmarkUiState,
    onSetSpeedLimitKbps: (Long) -> Unit,
    onRunBenchmark: () -> Unit,
    onCancelBenchmark: () -> Unit,
    onApplyRecommendation: (threads: Int, enableDoh: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val telemetry by telemetryFlow.collectAsStateWithLifecycle()
    val limitKbps = uiState.settings.globalSpeedLimitKbps

    DisposableEffect(Unit) {
        onDispose {
            onCancelBenchmark()
        }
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
                        text = if (uiState.settings.turboModeEnabled) "Multi-TCP Turbo • ${uiState.settings.defaultSegments}x default" else "Manual • ${uiState.settings.defaultSegments}x default",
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

            NetworkDiagnosticsCard(
                benchmarkState = benchmarkState,
                currentDefaultThreads = uiState.settings.defaultSegments,
                currentDohEnabled = uiState.settings.dohEnabled,
                onRunBenchmark = onRunBenchmark,
                onCancelBenchmark = onCancelBenchmark,
                onApplyRecommendation = onApplyRecommendation
            )
        }
    }
}

@Composable
private fun NetworkDiagnosticsCard(
    benchmarkState: NetworkBenchmarkUiState,
    currentDefaultThreads: Int,
    currentDohEnabled: Boolean,
    onRunBenchmark: () -> Unit,
    onCancelBenchmark: () -> Unit,
    onApplyRecommendation: (threads: Int, enableDoh: Boolean) -> Unit
) {
    val accentBorder = when (benchmarkState) {
        is NetworkBenchmarkUiState.Running -> VeloxColors.CyanPrimary.copy(alpha = 0.55f)
        is NetworkBenchmarkUiState.Completed -> VeloxColors.EmeraldSuccess.copy(alpha = 0.45f)
        is NetworkBenchmarkUiState.Error -> VeloxColors.CoralError.copy(alpha = 0.5f)
        NetworkBenchmarkUiState.Idle -> VeloxColors.HairlineBorder
    }

    OneUiSurfaceCard(
        containerColor = VeloxColors.ObsidianCard,
        borderColor = accentBorder,
        cornerRadius = 22.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("speed_benchmark_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            VeloxColors.CyanContainer.copy(alpha = 0.28f),
                            VeloxColors.ObsidianCard
                        )
                    )
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(VeloxColors.CyanContainer)
                            .border(0.75.dp, VeloxColors.CyanPrimary.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NetworkCheck,
                            contentDescription = null,
                            tint = VeloxColors.CyanPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Multi-Socket Speed & DNS Probe",
                            style = MaterialTheme.typography.titleSmall,
                            color = VeloxColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Real 4-socket parallel burst • DoH vs System DNS",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextTertiary
                        )
                    }
                }
            }

            when (benchmarkState) {
                NetworkBenchmarkUiState.Idle -> {
                    Button(
                        onClick = onRunBenchmark,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VeloxColors.CyanPrimary,
                            contentColor = VeloxColors.PitchBlack
                        ),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("speed_run_benchmark_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Run Live Network Benchmark",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                is NetworkBenchmarkUiState.Running -> {
                    val animatedProgress by animateFloatAsState(
                        targetValue = benchmarkState.progress.coerceIn(0.05f, 1f),
                        animationSpec = tween(durationMillis = 180),
                        label = "benchmark_progress"
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = benchmarkState.stage,
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.SkyGlow,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (benchmarkState.liveBytesPerSec > 0L) {
                                Text(
                                    text = FormatUtils.formatSpeed(benchmarkState.liveBytesPerSec),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = VeloxColors.CyanPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            } else if (benchmarkState.liveRttMs > 0L) {
                                Text(
                                    text = "${benchmarkState.liveRttMs} ms RTT",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = VeloxColors.EmeraldSuccess,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            color = VeloxColors.CyanPrimary,
                            trackColor = VeloxColors.ObsidianElevated,
                            strokeCap = StrokeCap.Round,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )

                        OutlinedButton(
                            onClick = onCancelBenchmark,
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("speed_cancel_benchmark_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = VeloxColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel Benchmark", color = VeloxColors.TextSecondary)
                        }
                    }
                }

                is NetworkBenchmarkUiState.Completed -> {
                    val res = benchmarkState.result
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BenchmarkMetricTile(
                            label = "AVG BURST",
                            value = FormatUtils.formatSpeed(res.throughputBytesPerSec),
                            sublabel = "Peak ${FormatUtils.formatSpeed(res.peakBurstBytesPerSec)}",
                            accentColor = VeloxColors.CyanPrimary,
                            modifier = Modifier.weight(1.25f)
                        )
                        BenchmarkMetricTile(
                            label = "EDGE RTT",
                            value = if (res.edgeRttMs > 0L) "${res.edgeRttMs} ms" else "—",
                            sublabel = "Anycast TTFB",
                            accentColor = VeloxColors.EmeraldSuccess,
                            modifier = Modifier.weight(0.85f)
                        )
                        BenchmarkMetricTile(
                            label = "SYS / DoH",
                            value = "${if (res.systemDnsMs > 0L) "${res.systemDnsMs}" else "—"}/${if (res.dohDnsMs > 0L) "${res.dohDnsMs}" else "—"}",
                            sublabel = "DNS ms",
                            accentColor = if (res.dohRecommended) VeloxColors.VioletAccent else VeloxColors.SkyGlow,
                            modifier = Modifier.weight(0.95f)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(VeloxColors.ObsidianElevated)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (res.dohRecommended) Icons.Rounded.Dns else Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = VeloxColors.EmeraldSuccess,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = res.summary,
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    val alreadyOptimal = currentDefaultThreads == res.recommendedThreads &&
                        (!res.dohRecommended || currentDohEnabled)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onApplyRecommendation(res.recommendedThreads, res.dohRecommended) },
                            enabled = !alreadyOptimal,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VeloxColors.EmeraldSuccess,
                                contentColor = VeloxColors.PitchBlack,
                                disabledContainerColor = VeloxColors.ObsidianElevated,
                                disabledContentColor = VeloxColors.TextTertiary
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("speed_apply_optimal_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (alreadyOptimal) {
                                    "Optimal (${res.recommendedThreads}x)"
                                } else if (res.dohRecommended) {
                                    "Apply ${res.recommendedThreads}x + DoH"
                                } else {
                                    "Apply ${res.recommendedThreads}x Threads"
                                },
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = onRunBenchmark,
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.testTag("speed_retest_benchmark_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Re-run benchmark",
                                tint = VeloxColors.CyanPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                is NetworkBenchmarkUiState.Error -> {
                    Text(
                        text = benchmarkState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.CoralError
                    )
                    Button(
                        onClick = onRunBenchmark,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VeloxColors.CyanPrimary,
                            contentColor = VeloxColors.PitchBlack
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("speed_retry_benchmark_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retry Benchmark", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun BenchmarkMetricTile(
    label: String,
    value: String,
    sublabel: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(VeloxColors.PitchBlack.copy(alpha = 0.72f))
            .border(0.75.dp, VeloxColors.HairlineBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = VeloxColors.TextTertiary,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = accentColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = sublabel,
            style = MaterialTheme.typography.labelSmall,
            color = VeloxColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
