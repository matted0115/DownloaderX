package dev.velox.downloader.ui.screens

import android.os.Build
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.velox.downloader.BuildConfig
import dev.velox.downloader.R
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.ui.VeloxUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors
import kotlin.math.roundToInt

private val bufferSizesKb = listOf(128, 256, 512, 1024)
private val speedCapPresetsKbps = listOf(
    0L to "Unlimited",
    2048L to "2 MB/s",
    5120L to "5 MB/s",
    10240L to "10 MB/s",
    25600L to "25 MB/s"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: VeloxUiState,
    customModels: List<CustomModelEntity>,
    isWideScreen: Boolean,
    notificationsGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onOpenModelsStudio: () -> Unit,
    onSetTurboMode: (Boolean) -> Unit,
    onSetDefaultSegments: (Int) -> Unit,
    onSetMaxConcurrent: (Int) -> Unit,
    onSetSpeedLimitKbps: (Long) -> Unit,
    onSetWorkStealing: (Boolean) -> Unit,
    onSetAutoSiteResolver: (Boolean) -> Unit,
    onSetMirrorRacing: (Boolean) -> Unit,
    onSetDohEnabled: (Boolean) -> Unit,
    onSetBufferSizeKb: (Int) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetPauseOnLowBattery: (Boolean) -> Unit,
    onSetAutoRetry: (Boolean) -> Unit,
    onSetClipboardAutoDetect: (Boolean) -> Unit,
    onSetAdBlock: (Boolean) -> Unit,
    onSetEphemeralBrowser: (Boolean) -> Unit,
    onSetDesktopBrowser: (Boolean) -> Unit,
    onSetPublicExport: (Boolean) -> Unit,
    onSetDefaultUserAgent: (UserAgentPreset) -> Unit,
    onImportTxtFile: () -> Unit,
    onClearTempFiles: () -> Unit,
    onPurgeBrowserData: () -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings = uiState.settings
    val storage = uiState.storageBreakdown

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .statusBarsPadding()
            .then(if (isWideScreen) Modifier.navigationBarsPadding() else Modifier),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
        ) {
        item {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineLarge,
                color = VeloxColors.TextPrimary
            )
        }

        // Speed & Engine (Leads Settings for immediate power-user control)
        item {
            SectionHeader(stringResource(R.string.settings_section_speed))
            Spacer(modifier = Modifier.height(8.dp))
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 24.dp) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_turbo_mode),
                        subtitle = stringResource(R.string.settings_turbo_mode_desc),
                        checked = settings.turboModeEnabled,
                        onCheckedChange = onSetTurboMode,
                        testTag = "settings_turbo_mode_switch"
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.settings_default_segments), style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
                        Text("${settings.defaultSegments}", style = MaterialTheme.typography.labelMedium, color = VeloxColors.CyanPrimary)
                    }
                    Slider(
                        value = settings.defaultSegments.toFloat(),
                        onValueChange = { onSetDefaultSegments(it.roundToInt()) },
                        valueRange = 1f..32f,
                        steps = 30,
                        colors = SliderDefaults.colors(
                            thumbColor = VeloxColors.CyanPrimary,
                            activeTrackColor = VeloxColors.CyanPrimary,
                            inactiveTrackColor = VeloxColors.ObsidianElevated
                        ),
                        modifier = Modifier.testTag("settings_segments_slider")
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 8.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.settings_max_concurrent), style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
                        Text("${settings.maxConcurrentTasks}", style = MaterialTheme.typography.labelMedium, color = VeloxColors.CyanPrimary)
                    }
                    Slider(
                        value = settings.maxConcurrentTasks.toFloat(),
                        onValueChange = { onSetMaxConcurrent(it.roundToInt()) },
                        valueRange = 1f..8f,
                        steps = 6,
                        colors = SliderDefaults.colors(
                            thumbColor = VeloxColors.CyanPrimary,
                            activeTrackColor = VeloxColors.CyanPrimary,
                            inactiveTrackColor = VeloxColors.ObsidianElevated
                        ),
                        modifier = Modifier.testTag("settings_concurrent_slider")
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 8.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.speed_limit_title), style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
                        Text(FormatUtils.formatSpeedLimit(settings.globalSpeedLimitKbps), style = MaterialTheme.typography.labelMedium, color = VeloxColors.CyanPrimary)
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        speedCapPresetsKbps.forEach { (kbps, label) ->
                            val selected = settings.globalSpeedLimitKbps == kbps
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianElevated)
                                    .clickable { onSetSpeedLimitKbps(kbps) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) VeloxColors.PitchBlack else VeloxColors.TextPrimary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))

                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_work_stealing),
                        subtitle = stringResource(R.string.settings_work_stealing_desc),
                        checked = settings.workStealingEnabled,
                        onCheckedChange = onSetWorkStealing,
                        testTag = "settings_work_stealing_switch"
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))

                    SwitchPreferenceRow(
                        title = "Auto Smart Site Resolver",
                        subtitle = "Resolve GitHub, GitLab, HuggingFace, Internet Archive, SourceForge, Wikimedia, Drive & Dropbox links directly",
                        checked = settings.autoSiteResolver,
                        onCheckedChange = onSetAutoSiteResolver,
                        testTag = "settings_auto_site_resolver_switch"
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))

                    SwitchPreferenceRow(
                        title = "Parallel Mirror Racing & Failover",
                        subtitle = "Race backup mirrors for lowest latency and automatically fail over on dropped or throttled hosts",
                        checked = settings.mirrorRacingEnabled,
                        onCheckedChange = onSetMirrorRacing,
                        testTag = "settings_mirror_racing_switch"
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))

                    SwitchPreferenceRow(
                        title = "DNS-over-HTTPS (1.1.1.1 / 8.8.8.8)",
                        subtitle = "Encrypted DoH resolver with Cloudflare & Google fallback to bypass ISP DNS throttling and rotate slow CDN edges",
                        checked = settings.dohEnabled,
                        onCheckedChange = onSetDohEnabled,
                        testTag = "settings_doh_enabled_switch"
                    )

                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))

                    Text(stringResource(R.string.settings_buffer_size), style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        bufferSizesKb.forEach { kb ->
                            val selected = settings.bufferSizeKb == kb
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianElevated)
                                    .clickable { onSetBufferSizeKb(kb) }
                                    .testTag("settings_buffer_$kb")
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "$kb KB",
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

        // Network & Battery
        item {
            SectionHeader(stringResource(R.string.settings_section_network))
            Spacer(modifier = Modifier.height(8.dp))
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 24.dp) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_wifi_only),
                        subtitle = stringResource(R.string.settings_wifi_only_desc),
                        checked = settings.wifiOnly,
                        onCheckedChange = onSetWifiOnly,
                        testTag = "settings_wifi_only_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_low_battery),
                        subtitle = stringResource(R.string.settings_low_battery_desc),
                        checked = settings.pauseOnLowBattery,
                        onCheckedChange = onSetPauseOnLowBattery,
                        testTag = "settings_low_battery_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_auto_retry),
                        subtitle = stringResource(R.string.settings_auto_retry_desc),
                        checked = settings.autoRetry,
                        onCheckedChange = onSetAutoRetry,
                        testTag = "settings_auto_retry_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_clipboard_detect),
                        subtitle = stringResource(R.string.settings_clipboard_detect_desc),
                        checked = settings.clipboardAutoDetect,
                        onCheckedChange = onSetClipboardAutoDetect,
                        testTag = "settings_clipboard_detect_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider, modifier = Modifier.padding(vertical = 10.dp))
                    Text(stringResource(R.string.add_user_agent_label), style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        UserAgentPreset.entries.forEach { preset ->
                            val selected = preset == settings.defaultUserAgentPreset
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) VeloxColors.CyanContainer else VeloxColors.ObsidianElevated)
                                    .border(1.dp, if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder, RoundedCornerShape(14.dp))
                                    .clickable { onSetDefaultUserAgent(preset) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(preset.label, style = MaterialTheme.typography.labelSmall, color = if (selected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary)
                            }
                        }
                    }
                }
            }
        }

        // Browser & Privacy
        item {
            SectionHeader(stringResource(R.string.settings_section_browser))
            Spacer(modifier = Modifier.height(8.dp))
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 24.dp) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_ephemeral_browser),
                        subtitle = stringResource(R.string.settings_ephemeral_browser_desc),
                        checked = settings.ephemeralBrowserMode,
                        onCheckedChange = onSetEphemeralBrowser,
                        testTag = "settings_ephemeral_browser_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider)
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_ad_block),
                        subtitle = stringResource(R.string.settings_ad_block_desc),
                        checked = settings.adBlockEnabled,
                        onCheckedChange = onSetAdBlock,
                        testTag = "settings_ad_block_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider)
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_desktop_browser),
                        subtitle = stringResource(R.string.settings_desktop_browser_desc),
                        checked = settings.desktopModeBrowser,
                        onCheckedChange = onSetDesktopBrowser,
                        testTag = "settings_desktop_browser_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onPurgeBrowserData,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.CoralError.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(1.1f).height(48.dp).testTag("settings_clear_browser_button")
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = VeloxColors.CoralError, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shred Browser", color = VeloxColors.CoralError, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onClearHistory,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(0.9f).height(48.dp).testTag("settings_clear_history_button")
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("History", color = VeloxColors.TextPrimary, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Storage & Cache Dashboard
        item {
            SectionHeader(stringResource(R.string.settings_section_storage))
            Spacer(modifier = Modifier.height(8.dp))
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 24.dp) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SwitchPreferenceRow(
                        title = stringResource(R.string.settings_public_export),
                        subtitle = stringResource(R.string.settings_public_export_desc),
                        checked = settings.exportToPublicDownloads,
                        onCheckedChange = onSetPublicExport,
                        testTag = "settings_public_export_switch"
                    )
                    HorizontalDivider(color = VeloxColors.SubtleDivider)

                    // Live App Data & Cache Footprint Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "App Data & Cache Footprint",
                                style = MaterialTheme.typography.titleSmall,
                                color = VeloxColors.TextPrimary
                            )
                            Text(
                                text = if (storage.appDownloadsBytes == 0L) "Zero-Duplication active • No private file copies"
                                else "Includes active or private-only downloads",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (storage.appDownloadsBytes == 0L) VeloxColors.EmeraldSuccess else VeloxColors.TextTertiary
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(
                                    if (storage.totalAppFootprintBytes < 4L * 1024L * 1024L) VeloxColors.EmeraldContainer
                                    else VeloxColors.ObsidianElevated
                                )
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = if (storage.totalAppFootprintBytes < 4L * 1024L * 1024L) VeloxColors.EmeraldSuccess else VeloxColors.CyanPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = FormatUtils.formatBytes(storage.totalAppFootprintBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (storage.totalAppFootprintBytes < 4L * 1024L * 1024L) VeloxColors.EmeraldSuccess else VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Visual Segmented Footprint Bar
                    val totalFootprint = storage.totalAppFootprintBytes.coerceAtLeast(1L)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(VeloxColors.ObsidianElevated),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val dlWeight = (storage.appDownloadsBytes.toFloat() / totalFootprint).coerceAtLeast(0f)
                        val webWeight = (storage.browserDataBytes.toFloat() / totalFootprint).coerceAtLeast(0f)
                        val cacheWeight = (storage.cacheBytes.toFloat() / totalFootprint).coerceAtLeast(0f)
                        val dbWeight = (storage.databaseBytes.toFloat() / totalFootprint).coerceAtLeast(0f)
                        if (dlWeight > 0.01f) {
                            Box(modifier = Modifier.weight(dlWeight).fillMaxSize().background(VeloxColors.CyanPrimary))
                        }
                        if (webWeight > 0.01f) {
                            Box(modifier = Modifier.weight(webWeight).fillMaxSize().background(VeloxColors.VioletAccent))
                        }
                        if (cacheWeight > 0.01f) {
                            Box(modifier = Modifier.weight(cacheWeight).fillMaxSize().background(VeloxColors.AmberPaused))
                        }
                        if (dbWeight > 0.01f) {
                            Box(modifier = Modifier.weight(dbWeight).fillMaxSize().background(VeloxColors.EmeraldSuccess))
                        }
                    }

                    StorageLegendRow("Private App Downloads", FormatUtils.formatBytes(storage.appDownloadsBytes), VeloxColors.CyanPrimary)
                    StorageLegendRow("Browser Data & WebView", FormatUtils.formatBytes(storage.browserDataBytes), VeloxColors.VioletAccent)
                    StorageLegendRow("App Cache & Temp", FormatUtils.formatBytes(storage.cacheBytes), VeloxColors.AmberPaused)
                    StorageLegendRow("Task Database", FormatUtils.formatBytes(storage.databaseBytes), VeloxColors.EmeraldSuccess)
                    if (storage.availableDeviceBytes > 0L) {
                        HorizontalDivider(color = VeloxColors.SubtleDivider)
                        InfoRow("Device Free Space", FormatUtils.formatBytes(storage.availableDeviceBytes))
                    }

                    Button(
                        onClick = onClearTempFiles,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VeloxColors.CyanPrimary,
                            contentColor = VeloxColors.PitchBlack
                        ),
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_clear_temp_button")
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_deep_clean), fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onImportTxtFile,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("settings_import_links_button")
                        ) {
                            Icon(Icons.Rounded.Description, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import .txt", color = VeloxColors.TextPrimary)
                        }
                        OutlinedButton(
                            onClick = { FormatUtils.shareExportedLinks(context, uiState.allTasks.map { it.task }) },
                            enabled = uiState.allTasks.isNotEmpty(),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("settings_export_links_button")
                        ) {
                            Icon(Icons.Rounded.IosShare, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Export .txt", color = if (uiState.allTasks.isNotEmpty()) VeloxColors.TextPrimary else VeloxColors.TextTertiary)
                        }
                    }
                }
            }
        }

        // Compact Extractors & Custom Models Utility Card
        item {
            val aiCount = customModels.count { it.role == ModelRole.AI_ASSISTANT }
            val extractorCount = customModels.count { it.role == ModelRole.SITE_EXTRACTOR }
            SectionHeader("Extractors & Custom Models")
            Spacer(modifier = Modifier.height(8.dp))
            OneUiSurfaceCard(
                containerColor = VeloxColors.ObsidianCard,
                borderColor = VeloxColors.HairlineBorder,
                cornerRadius = 24.dp,
                onClick = onOpenModelsStudio,
                modifier = Modifier.testTag("settings_models_studio_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(VeloxColors.VioletContainer)
                                .border(0.75.dp, VeloxColors.VioletAccent.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "Extractors & Models",
                                tint = VeloxColors.VioletAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Site Extractors & Models Studio",
                                style = MaterialTheme.typography.titleMedium,
                                color = VeloxColors.TextPrimary
                            )
                            Text(
                                text = "$extractorCount Site Extractors • $aiCount Custom Endpoints",
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextSecondary
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenModelsStudio,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.75.dp, VeloxColors.VioletAccent.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("settings_open_models_studio_button")
                    ) {
                        Text("Manage", color = VeloxColors.VioletAccent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // App Info
        item {
            SectionHeader(stringResource(R.string.settings_section_about))
            Spacer(modifier = Modifier.height(8.dp))
            OneUiSurfaceCard(containerColor = VeloxColors.ObsidianCard, cornerRadius = 24.dp) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!notificationsGranted) {
                        OutlinedButton(
                            onClick = onRequestNotifications,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_enable_notifications_button")
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Enable Download Notifications", color = VeloxColors.CyanPrimary)
                        }
                        HorizontalDivider(color = VeloxColors.SubtleDivider)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "32x AIMD TCP",
                            "DoH 1.1.1.1",
                            "Site Resolver",
                            "Mirror Racing",
                            "FFmpeg Studio",
                            "PDFBox Split/Text",
                            "Gallery-DL",
                            "cURL / wget / Aria2",
                            "HLS / DASH / Live",
                            "ARM64-V8A",
                            "Android 15+"
                        ).forEach { badge ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(VeloxColors.ObsidianElevated)
                                    .border(0.75.dp, VeloxColors.CyanPrimary.copy(alpha = 0.28f), RoundedCornerShape(percent = 50))
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.CyanPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = VeloxColors.SubtleDivider)
                    InfoRow("App", stringResource(R.string.app_name))
                    InfoRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    InfoRow("Package", BuildConfig.APPLICATION_ID)
                    InfoRow("Architecture", Build.SUPPORTED_64_BIT_ABIS.firstOrNull() ?: "arm64-v8a")
                    InfoRow("Android API", "${Build.VERSION.SDK_INT} (Android 15+ Exclusive)")
                    InfoRow("Display Density", "${context.resources.displayMetrics.densityDpi} DPI")
                }
            }
        }
    }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = VeloxColors.CyanPrimary,
        modifier = Modifier.padding(horizontal = 6.dp)
    )
}

@Composable
private fun SwitchPreferenceRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = VeloxColors.PitchBlack,
                checkedTrackColor = VeloxColors.CyanPrimary,
                uncheckedThumbColor = VeloxColors.TextSecondary,
                uncheckedTrackColor = VeloxColors.ObsidianElevated,
                uncheckedBorderColor = VeloxColors.HairlineBorder
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun StorageLegendRow(label: String, value: String, dotColor: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(dotColor)
            )
            Text(label, style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextSecondary)
        }
        Text(value, style = MaterialTheme.typography.labelMedium, color = VeloxColors.TextPrimary)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextTertiary)
        Text(value, style = MaterialTheme.typography.labelMedium, color = VeloxColors.TextPrimary)
    }
}
