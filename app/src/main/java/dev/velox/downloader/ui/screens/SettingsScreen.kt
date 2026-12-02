package dev.velox.downloader.ui.screens

import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebStorage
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
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
    isWideScreen: Boolean,
    notificationsGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onSetTurboMode: (Boolean) -> Unit,
    onSetDefaultSegments: (Int) -> Unit,
    onSetMaxConcurrent: (Int) -> Unit,
    onSetSpeedLimitKbps: (Long) -> Unit,
    onSetWorkStealing: (Boolean) -> Unit,
    onSetBufferSizeKb: (Int) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetPauseOnLowBattery: (Boolean) -> Unit,
    onSetAutoRetry: (Boolean) -> Unit,
    onSetClipboardAutoDetect: (Boolean) -> Unit,
    onSetAdBlock: (Boolean) -> Unit,
    onSetDesktopBrowser: (Boolean) -> Unit,
    onSetPublicExport: (Boolean) -> Unit,
    onSetDefaultUserAgent: (UserAgentPreset) -> Unit,
    onImportTxtFile: () -> Unit,
    onClearTempFiles: () -> Unit,
    onClearHistory: () -> Unit,
    onShowBanner: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings = uiState.settings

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

        // Speed & Engine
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
                            onClick = {
                                runCatching {
                                    CookieManager.getInstance().removeAllCookies(null)
                                    CookieManager.getInstance().flush()
                                    WebStorage.getInstance().deleteAllData()
                                }
                                onShowBanner("Cleared browser cookies & site data")
                            },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("settings_clear_browser_button")
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Clear Cookies", color = VeloxColors.TextPrimary, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onClearHistory,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("settings_clear_history_button")
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Clear History", color = VeloxColors.TextPrimary, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Storage & Links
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
                    InfoRow("App Storage Used", FormatUtils.formatBytes(uiState.localStorageBytes))
                    if (uiState.availableStorageBytes > 0L) {
                        InfoRow("Device Free Space", FormatUtils.formatBytes(uiState.availableStorageBytes))
                    }
                    OutlinedButton(
                        onClick = onClearTempFiles,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_clear_temp_button")
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_clear_temp), color = VeloxColors.TextPrimary)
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
                    InfoRow("App", stringResource(R.string.app_name))
                    InfoRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    InfoRow("Package", BuildConfig.APPLICATION_ID)
                    InfoRow("Architecture", Build.SUPPORTED_64_BIT_ABIS.firstOrNull() ?: "arm64-v8a")
                    InfoRow("Android API", "${Build.VERSION.SDK_INT} (Android 15+)")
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
