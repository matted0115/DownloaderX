package dev.velox.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Radar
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.ui.ProbeUiState
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.theme.VeloxColors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddDownloadSheet(
    initialUrl: String?,
    defaultSegments: Int,
    defaultUserAgent: UserAgentPreset,
    availableStorageBytes: Long,
    probeState: ProbeUiState,
    onProbeUrl: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Unit,
    onResetProbe: () -> Unit,
    onImportTxtFile: () -> Unit,
    onOpenInBrowser: (url: String) -> Unit,
    onSubmit: (
        rawInput: String,
        fileName: String,
        segments: Int,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        expectedChecksum: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var urlText by remember(initialUrl) { mutableStateOf(initialUrl.orEmpty()) }
    var fileNameText by remember { mutableStateOf("") }
    var segments by remember { mutableIntStateOf(defaultSegments.coerceIn(1, 24)) }
    var selectedUa by remember { mutableStateOf(defaultUserAgent) }
    var refererText by remember { mutableStateOf("") }
    var cookieText by remember { mutableStateOf("") }
    var checksumText by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }

    val parsedEntries by remember(urlText) {
        derivedStateOf { UrlParser.parseBatchInput(urlText) }
    }

    LaunchedEffect(probeState) {
        if (probeState is ProbeUiState.Success && !probeState.result.isHtmlPage && fileNameText.isBlank()) {
            fileNameText = probeState.result.suggestedFileName
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            onResetProbe()
            onDismiss()
        },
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
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.add_sheet_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = VeloxColors.TextPrimary
                    )
                    if (availableStorageBytes > 0L) {
                        Text(
                            text = "${FormatUtils.formatBytes(availableStorageBytes)} free storage",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextTertiary
                        )
                    }
                }
                if (parsedEntries.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(VeloxColors.CyanContainer)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${parsedEntries.size} link${if (parsedEntries.size == 1) "" else "s"} extracted",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.CyanPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = VeloxColors.CyanPrimary,
                unfocusedBorderColor = VeloxColors.HairlineBorder,
                focusedContainerColor = VeloxColors.ObsidianCard,
                unfocusedContainerColor = VeloxColors.ObsidianCard,
                focusedTextColor = VeloxColors.TextPrimary,
                unfocusedTextColor = VeloxColors.TextPrimary,
                cursorColor = VeloxColors.CyanPrimary
            )

            OutlinedTextField(
                value = urlText,
                onValueChange = {
                    urlText = it
                    if (probeState !is ProbeUiState.Idle) onResetProbe()
                },
                label = { Text(stringResource(R.string.add_url_label), color = VeloxColors.TextSecondary) },
                placeholder = { Text(stringResource(R.string.add_url_placeholder), color = VeloxColors.TextTertiary) },
                minLines = 2,
                maxLines = 5,
                shape = RoundedCornerShape(18.dp),
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_url_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = {
                        val clip = FormatUtils.readClipboardText(context)
                        if (!clip.isNullOrBlank()) {
                            urlText = clip
                            onResetProbe()
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("add_paste_button")
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, tint = VeloxColors.TextPrimary, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(stringResource(R.string.add_paste), color = VeloxColors.TextPrimary)
                }

                OutlinedButton(
                    onClick = onImportTxtFile,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("add_import_txt_button")
                ) {
                    Icon(Icons.Rounded.Description, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(".txt", color = VeloxColors.TextPrimary)
                }

                OutlinedButton(
                    onClick = {
                        val target = parsedEntries.firstOrNull()?.url ?: urlText
                        onProbeUrl(target, selectedUa.value, refererText, cookieText)
                    },
                    enabled = parsedEntries.size == 1 && probeState !is ProbeUiState.Loading,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .weight(1.1f)
                        .height(48.dp)
                        .testTag("add_inspect_button")
                ) {
                    if (probeState is ProbeUiState.Loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = VeloxColors.CyanPrimary
                        )
                    } else {
                        Icon(Icons.Rounded.Radar, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Check", color = VeloxColors.CyanPrimary)
                    }
                }
            }

            // Preview extracted links when multiple URLs were extracted from raw text
            if (parsedEntries.size > 1) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(VeloxColors.ObsidianCard)
                        .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    parsedEntries.take(3).forEachIndexed { idx, entry ->
                        Text(
                            text = "${idx + 1}. ${entry.url}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (parsedEntries.size > 3) {
                        Text(
                            text = "+${parsedEntries.size - 3} more link${if (parsedEntries.size - 3 == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.CyanPrimary
                        )
                    }
                }
            }

            // Probe Result or Webpage Redirect
            when (probeState) {
                is ProbeUiState.Success -> {
                    val res = probeState.result
                    Spacer(modifier = Modifier.height(12.dp))
                    if (res.isHtmlPage) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(VeloxColors.AmberContainer)
                                .border(1.dp, VeloxColors.AmberPaused.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(stringResource(R.string.add_html_detected), style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextPrimary)
                            Button(
                                onClick = {
                                    onResetProbe()
                                    onOpenInBrowser(res.finalUrl)
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = VeloxColors.AmberPaused, contentColor = VeloxColors.PitchBlack),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .testTag("add_open_in_browser_button")
                            ) {
                                Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.add_open_in_browser), fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
                        val lowSpace = availableStorageBytes > 0L && res.contentLength > 0L && res.contentLength > availableStorageBytes
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(VeloxColors.ObsidianCard)
                                .border(
                                    1.dp,
                                    when {
                                        lowSpace -> VeloxColors.CoralError.copy(alpha = 0.6f)
                                        res.supportsRanges || res.isHlsStream -> VeloxColors.EmeraldSuccess.copy(alpha = 0.4f)
                                        else -> VeloxColors.HairlineBorder
                                    },
                                    RoundedCornerShape(18.dp)
                                )
                                .padding(14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (res.supportsRanges || res.isHlsStream) Icons.Rounded.Bolt else Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = if (res.supportsRanges || res.isHlsStream) VeloxColors.EmeraldSuccess else VeloxColors.SkyGlow,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        res.isHlsStream -> "HLS stream ready (parallel)"
                                        res.supportsRanges -> stringResource(R.string.add_range_ready)
                                        else -> stringResource(R.string.add_single_stream)
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (res.supportsRanges || res.isHlsStream) VeloxColors.EmeraldSuccess else VeloxColors.SkyGlow,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "${FormatUtils.formatBytes(res.contentLength)} • ${res.mimeType}",
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.TextSecondary
                            )
                            if (lowSpace) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Not enough free storage (${FormatUtils.formatBytes(availableStorageBytes)} left)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.CoralError
                                )
                            }
                        }
                    }
                }
                is ProbeUiState.Error -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(probeState.message, style = MaterialTheme.typography.bodySmall, color = VeloxColors.CoralError)
                }
                else -> Unit
            }

            if (parsedEntries.size <= 1) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = fileNameText,
                    onValueChange = { fileNameText = it },
                    label = { Text(stringResource(R.string.add_filename_label), color = VeloxColors.TextSecondary) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_filename_input")
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.add_threads_label), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                Text(
                    text = "$segments connection${if (segments == 1) "" else "s"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = VeloxColors.CyanPrimary,
                    fontWeight = FontWeight.Bold
                )
            }

            Slider(
                value = segments.toFloat(),
                onValueChange = { segments = it.roundToInt().coerceIn(1, 24) },
                valueRange = 1f..24f,
                steps = 22,
                colors = SliderDefaults.colors(
                    thumbColor = VeloxColors.CyanPrimary,
                    activeTrackColor = VeloxColors.CyanPrimary,
                    inactiveTrackColor = VeloxColors.ObsidianElevated
                ),
                modifier = Modifier.testTag("add_threads_slider")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.add_advanced_options), style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                Icon(
                    imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = VeloxColors.TextSecondary
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.add_user_agent_label), style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UserAgentPreset.entries.forEach { preset ->
                            val isSelected = preset == selectedUa
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                                    .border(1.dp, if (isSelected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder, RoundedCornerShape(14.dp))
                                    .clickable { selectedUa = preset }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(preset.label, style = MaterialTheme.typography.labelSmall, color = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = refererText,
                        onValueChange = { refererText = it },
                        label = { Text(stringResource(R.string.add_referer_label), color = VeloxColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = cookieText,
                        onValueChange = { cookieText = it },
                        label = { Text(stringResource(R.string.add_cookie_label), color = VeloxColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (parsedEntries.size <= 1) {
                        OutlinedTextField(
                            value = checksumText,
                            onValueChange = { checksumText = it },
                            label = { Text(stringResource(R.string.add_checksum_label), color = VeloxColors.TextSecondary) },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (parsedEntries.size == 1 && probeState !is ProbeUiState.Success) {
                OutlinedButton(
                    onClick = { onOpenInBrowser(parsedEntries.first().url) },
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("add_open_browser_direct_button")
                ) {
                    Icon(Icons.Rounded.Language, contentDescription = null, tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.add_open_in_browser), color = VeloxColors.TextPrimary)
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            Button(
                onClick = {
                    onSubmit(urlText, fileNameText, segments, selectedUa.value, refererText, cookieText, checksumText)
                },
                enabled = parsedEntries.isNotEmpty(),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack,
                    disabledContainerColor = VeloxColors.ObsidianElevated,
                    disabledContentColor = VeloxColors.TextTertiary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("add_start_download_button")
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (parsedEntries.size > 1) {
                        stringResource(R.string.add_start_batch_button, parsedEntries.size)
                    } else {
                        stringResource(R.string.add_start_button)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
