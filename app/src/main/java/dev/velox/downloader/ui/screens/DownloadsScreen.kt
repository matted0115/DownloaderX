package dev.velox.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.velox.downloader.BuildConfig
import dev.velox.downloader.R
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SortMode
import dev.velox.downloader.data.model.TaskFilter
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.LiveSegmentSnapshot
import dev.velox.downloader.engine.TaskLiveMetrics
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.ui.VeloxUiState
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

@Composable
fun DownloadsScreen(
    uiState: VeloxUiState,
    telemetryFlow: StateFlow<EngineTelemetry>,
    isWideScreen: Boolean,
    clipboardUrl: String?,
    clipboardProbe: ProbeResult?,
    onDismissClipboard: () -> Unit,
    onSaveClipboardArticleAsPdf: (String) -> Unit,
    onInspectClipboardStream: (String) -> Unit,
    onFilterSelected: (TaskFilter) -> Unit,
    onSortSelected: (SortMode) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onOpenAddSheet: (String?) -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenBrowser: () -> Unit,
    onImportTxtFile: () -> Unit,
    onOpenTaskDetail: (Long) -> Unit,
    onOpenFile: (DownloadTaskEntity) -> Unit,
    onPauseTask: (Long) -> Unit,
    onStopAndSaveLiveTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onRetryTask: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearCompleted: () -> Unit,
    onBatchPause: (Set<Long>) -> Unit,
    onBatchResume: (Set<Long>) -> Unit,
    onBatchDelete: (Set<Long>, Boolean) -> Unit,
    onMergePdfs: (Set<Long>) -> Unit,
    onZipSelected: (Set<Long>) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var moreMenuExpanded by remember { mutableStateOf(false) }

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var deleteFilesOnBatch by remember { mutableStateOf(true) }

    val inSelectionMode = selectedIds.isNotEmpty()
    val hasActive by remember(telemetryFlow) {
        telemetryFlow.map { it.activeTaskCount > 0 }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = telemetryFlow.value.activeTaskCount > 0)
    val completedCount = remember(uiState.allTasks) {
        uiState.allTasks.count { it.task.status == DownloadStatus.COMPLETED }
    }
    val resumableCount = remember(uiState.allTasks) {
        uiState.allTasks.count { it.task.status == DownloadStatus.PAUSED || it.task.status == DownloadStatus.FAILED }
    }

    BackHandler(enabled = inSelectionMode) {
        selectedIds = emptySet()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .drawBehind {
                if (hasActive) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(VeloxColors.CyanPrimary.copy(alpha = 0.11f), Color.Transparent),
                            center = Offset(size.width * 0.22f, 0f),
                            radius = size.width * 0.72f
                        ),
                        center = Offset(size.width * 0.22f, 0f),
                        radius = size.width * 0.72f
                    )
                }
            }
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header or Multi-Select Action Bar
            if (inSelectionMode) {
                val selectedCompletedCount = remember(selectedIds, uiState.allTasks) {
                    uiState.allTasks.count { item ->
                        item.task.id in selectedIds && item.task.status == DownloadStatus.COMPLETED
                    }
                }
                val selectedPdfCount = remember(selectedIds, uiState.allTasks) {
                    uiState.allTasks.count { item ->
                        item.task.id in selectedIds &&
                            item.task.status == DownloadStatus.COMPLETED &&
                            (item.task.fileName.endsWith(".pdf", ignoreCase = true) ||
                                item.task.mimeType.contains("pdf", ignoreCase = true))
                    }
                }
                MultiSelectHeader(
                    selectedCount = selectedIds.size,
                    canMergePdfs = selectedPdfCount >= 2,
                    canZipFiles = selectedCompletedCount >= 2,
                    onClear = { selectedIds = emptySet() },
                    onSelectAll = { selectedIds = uiState.filteredTasks.map { it.task.id }.toSet() },
                    onMergePdfs = {
                        onMergePdfs(selectedIds)
                        selectedIds = emptySet()
                    },
                    onZipSelected = {
                        onZipSelected(selectedIds)
                        selectedIds = emptySet()
                    },
                    onPauseSelected = {
                        onBatchPause(selectedIds)
                        selectedIds = emptySet()
                    },
                    onResumeSelected = {
                        onBatchResume(selectedIds)
                        selectedIds = emptySet()
                    },
                    onExportSelected = {
                        val chosen = uiState.allTasks.filter { it.task.id in selectedIds }.map { it.task }
                        FormatUtils.shareExportedLinks(context, chosen)
                        selectedIds = emptySet()
                    },
                    onDeleteSelected = { showBatchDeleteConfirm = true }
                )
            } else {
                DownloadsHeader(
                    uiState = uiState,
                    isWideScreen = isWideScreen,
                    hasActive = hasActive,
                    completedCount = completedCount,
                    resumableCount = resumableCount,
                    searchExpanded = searchExpanded,
                    sortMenuExpanded = sortMenuExpanded,
                    moreMenuExpanded = moreMenuExpanded,
                    onToggleSearch = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) onSearchQueryChanged("")
                    },
                    onSearchQueryChanged = onSearchQueryChanged,
                    onOpenSpeedSheet = onOpenSpeedSheet,
                    onSortMenuToggle = { sortMenuExpanded = it },
                    onSortSelected = onSortSelected,
                    onMoreMenuToggle = { moreMenuExpanded = it },
                    onPauseAll = onPauseAll,
                    onResumeAll = onResumeAll,
                    onImportTxtFile = onImportTxtFile,
                    onExportTxt = { FormatUtils.shareExportedLinks(context, uiState.allTasks.map { it.task }) },
                    onClearCompleted = onClearCompleted
                )
            }

            // Live Peak-Speed Hero Card (appears exclusively while downloading; collects telemetry locally)
            AnimatedVisibility(
                visible = hasActive && !inSelectionMode,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                ActiveThroughputBanner(
                    telemetryFlow = telemetryFlow,
                    isWideScreen = isWideScreen,
                    onOpenSpeedSheet = onOpenSpeedSheet,
                    onPauseAll = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onPauseAll()
                    }
                )
            }

            // One-Tap Smart Clipboard Link Banner (with pre-download file size & Article -> PDF)
            AnimatedVisibility(
                visible = !clipboardUrl.isNullOrBlank() && !inSelectionMode,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                clipboardUrl?.let { raw ->
                    val displayUrl = UrlParser.extractFirstUrl(raw) ?: raw
                    val isHtmlArticle = clipboardProbe?.isHtmlPage == true
                    val isAdaptiveStream = clipboardProbe?.isAdaptiveStream == true
                    val probedSize = clipboardProbe?.contentLength?.takeIf { it > 0L && !isHtmlArticle }
                    val accentColor = when {
                        isHtmlArticle -> VeloxColors.VioletAccent
                        isAdaptiveStream -> VeloxColors.VioletAccent
                        else -> VeloxColors.CyanPrimary
                    }
                    val containerBg = when {
                        isHtmlArticle || isAdaptiveStream -> Color(0xFF18102A)
                        else -> VeloxColors.CyanContainer
                    }

                    OneUiSurfaceCard(
                        containerColor = containerBg,
                        borderColor = accentColor.copy(alpha = 0.44f),
                        cornerRadius = 20.dp,
                        onClick = {
                            onDismissClipboard()
                            if (isAdaptiveStream) {
                                onInspectClipboardStream(displayUrl)
                            } else {
                                onOpenAddSheet(raw)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("clipboard_quick_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (isHtmlArticle) Icons.Rounded.PictureAsPdf else Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = when {
                                            isHtmlArticle -> "Webpage / Article copied"
                                            clipboardProbe?.isDashStream == true -> "DASH stream copied"
                                            clipboardProbe?.isHlsStream == true -> "HLS stream copied"
                                            else -> stringResource(R.string.downloads_clipboard_prompt)
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = accentColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (probedSize != null) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(percent = 50))
                                                .background(VeloxColors.PitchBlack.copy(alpha = 0.45f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = FormatUtils.formatBytes(probedSize),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = VeloxColors.CyanPrimary,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = displayUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VeloxColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isHtmlArticle) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(VeloxColors.VioletAccent)
                                        .clickable {
                                            onDismissClipboard()
                                            onSaveClipboardArticleAsPdf(displayUrl)
                                        }
                                        .testTag("clipboard_article_pdf_button")
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "PDF",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.PitchBlack,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                            } else if (isAdaptiveStream) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(VeloxColors.VioletAccent)
                                        .clickable {
                                            onDismissClipboard()
                                            onInspectClipboardStream(displayUrl)
                                        }
                                        .testTag("clipboard_stream_quality_button")
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Quality",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.PitchBlack,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            IconButton(
                                onClick = onDismissClipboard,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_close),
                                    tint = VeloxColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            // Category Filter Pills
            if (uiState.allTasks.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(TaskFilter.entries, key = { it.name }) { filter ->
                        val count = uiState.filterCounts[filter] ?: 0
                        val selected = filter == uiState.selectedFilter
                        if (filter == TaskFilter.ALL || filter == TaskFilter.ACTIVE || filter == TaskFilter.COMPLETED || count > 0 || selected) {
                            val bg = if (selected) VeloxColors.CyanPrimary else VeloxColors.ObsidianCard
                            val fg = if (selected) VeloxColors.PitchBlack else VeloxColors.TextSecondary
                            val border = if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder

                            Row(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(bg)
                                    .border(1.dp, border, RoundedCornerShape(percent = 50))
                                    .clickable { onFilterSelected(filter) }
                                    .testTag("filter_chip_${filter.name.lowercase()}")
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = filter.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = fg,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                                if (count > 0) {
                                    Text(
                                        text = count.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) VeloxColors.PitchBlack.copy(alpha = 0.72f) else VeloxColors.TextTertiary
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Adaptive List (Portrait 1-col / Landscape 2-col Grid) or Elevated Empty State
            if (uiState.filteredTasks.isEmpty()) {
                EmptyTransfersState(
                    hasAnyTasks = uiState.allTasks.isNotEmpty(),
                    isWideScreen = isWideScreen,
                    onPasteClipboard = {
                        val clip = FormatUtils.readClipboardText(context)
                        onOpenAddSheet(clip)
                    },
                    onImportTxtFile = onImportTxtFile,
                    onOpenBrowser = onOpenBrowser,
                    onClearFilter = {
                        onFilterSelected(TaskFilter.ALL)
                        onSearchQueryChanged("")
                    }
                )
            } else if (isWideScreen) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                ) {
                    items(
                        items = uiState.filteredTasks,
                        key = { it.task.id },
                        contentType = { "transfer_card" }
                    ) { item ->
                        val isSelected = item.task.id in selectedIds
                        ScopedTransferCard(
                            item = item,
                            telemetryFlow = telemetryFlow,
                            isSelected = isSelected,
                            selectionMode = inSelectionMode,
                            onClick = {
                                if (inSelectionMode) {
                                    selectedIds = if (isSelected) selectedIds - item.task.id else selectedIds + item.task.id
                                } else {
                                    onOpenTaskDetail(item.task.id)
                                }
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedIds = if (isSelected) selectedIds - item.task.id else selectedIds + item.task.id
                            },
                            onPause = { onPauseTask(item.task.id) },
                            onStopAndSaveLive = { onStopAndSaveLiveTask(item.task.id) },
                            onResume = { onResumeTask(item.task.id) },
                            onRetry = { onRetryTask(item.task.id) },
                            onOpenFile = { onOpenFile(item.task) },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        items = uiState.filteredTasks,
                        key = { it.task.id },
                        contentType = { "transfer_card" }
                    ) { item ->
                        val isSelected = item.task.id in selectedIds
                        ScopedTransferCard(
                            item = item,
                            telemetryFlow = telemetryFlow,
                            isSelected = isSelected,
                            selectionMode = inSelectionMode,
                            onClick = {
                                if (inSelectionMode) {
                                    selectedIds = if (isSelected) selectedIds - item.task.id else selectedIds + item.task.id
                                } else {
                                    onOpenTaskDetail(item.task.id)
                                }
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedIds = if (isSelected) selectedIds - item.task.id else selectedIds + item.task.id
                            },
                            onPause = { onPauseTask(item.task.id) },
                            onStopAndSaveLive = { onStopAndSaveLiveTask(item.task.id) },
                            onResume = { onResumeTask(item.task.id) },
                            onRetry = { onRetryTask(item.task.id) },
                            onOpenFile = { onOpenFile(item.task) },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        }

        // Portrait FAB (Landscape has Quick Add inside the NavigationRail)
        if (!inSelectionMode && !isWideScreen) {
            ExtendedFloatingActionButton(
                onClick = { onOpenAddSheet(null) },
                containerColor = VeloxColors.CyanPrimary,
                contentColor = VeloxColors.PitchBlack,
                shape = RoundedCornerShape(22.dp),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.cd_add_download)
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.downloads_add),
                        fontWeight = FontWeight.Bold
                    )
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp)
                    .testTag("downloads_add_fab")
            )
        }
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            containerColor = VeloxColors.ObsidianElevated,
            titleContentColor = VeloxColors.TextPrimary,
            textContentColor = VeloxColors.TextSecondary,
            title = { Text("Remove ${selectedIds.size} download${if (selectedIds.size == 1) "" else "s"}?") },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { deleteFilesOnBatch = !deleteFilesOnBatch }
                        .padding(vertical = 4.dp)
                ) {
                    Checkbox(
                        checked = deleteFilesOnBatch,
                        onCheckedChange = { deleteFilesOnBatch = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = VeloxColors.CoralError,
                            uncheckedColor = VeloxColors.TextSecondary
                        )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.detail_delete_also_file),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VeloxColors.TextPrimary
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBatchDeleteConfirm = false
                        onBatchDelete(selectedIds, deleteFilesOnBatch)
                        selectedIds = emptySet()
                    },
                    modifier = Modifier.testTag("confirm_batch_delete_button")
                ) {
                    Text("Delete", color = VeloxColors.CoralError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text("Cancel", color = VeloxColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun ActiveThroughputBanner(
    telemetryFlow: StateFlow<EngineTelemetry>,
    isWideScreen: Boolean,
    onOpenSpeedSheet: () -> Unit,
    onPauseAll: () -> Unit
) {
    val telemetry by telemetryFlow.collectAsStateWithLifecycle()
    val speedBytesPerSec = telemetry.aggregateSpeedBytesPerSec
    val activeThreads = telemetry.activeThreadCount
    val activeCount = telemetry.activeTaskCount
    val speedHistory = telemetry.aggregateSpeedHistory
    val etaSeconds = remember(telemetry.taskMetrics, speedBytesPerSec) {
        val totalAll = telemetry.taskMetrics.values.sumOf { it.totalBytes.coerceAtLeast(0L) }
        val doneAll = telemetry.taskMetrics.values.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
        if (totalAll > 0L && speedBytesPerSec > 0L && doneAll < totalAll) {
            ((totalAll - doneAll) / speedBytesPerSec).coerceAtLeast(1L)
        } else -1L
    }

    val peakBytesPerSec = remember(speedHistory, speedBytesPerSec) {
        maxOf(speedHistory.maxOrNull() ?: 0L, speedBytesPerSec)
    }

    OneUiSurfaceCard(
        containerColor = VeloxColors.ObsidianCard,
        borderColor = VeloxColors.CyanPrimary.copy(alpha = 0.52f),
        cornerRadius = 24.dp,
        onClick = onOpenSpeedSheet,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("active_throughput_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            VeloxColors.CyanContainer.copy(alpha = 0.72f),
                            VeloxColors.ObsidianCard,
                            VeloxColors.ObsidianCard
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = if (isWideScreen) 10.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1.18f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = VeloxColors.CyanPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = buildString {
                            append("${activeThreads}x TCP • $activeCount active")
                            if (etaSeconds > 0L) append(" • ${FormatUtils.formatEta(etaSeconds)}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.SkyGlow,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = FormatUtils.formatSpeed(speedBytesPerSec),
                    style = if (isWideScreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
                    color = VeloxColors.CyanPrimary,
                    maxLines = 1
                )
                if (peakBytesPerSec > 0L && !isWideScreen) {
                    Text(
                        text = "PEAK ${FormatUtils.formatSpeed(peakBytesPerSec)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.TextTertiary,
                        maxLines = 1
                    )
                }
            }

            if (speedHistory.size >= 2) {
                SpeedSparklineChart(
                    samples = speedHistory,
                    modifier = Modifier
                        .weight(0.92f)
                        .height(if (isWideScreen) 48.dp else 56.dp)
                )
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(VeloxColors.AmberContainer)
                    .border(0.75.dp, VeloxColors.AmberPaused.copy(alpha = 0.48f), CircleShape)
                    .clickable(onClick = onPauseAll)
                    .testTag("hero_pause_all_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Pause,
                    contentDescription = stringResource(R.string.downloads_pause_all),
                    tint = VeloxColors.AmberPaused,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
    Spacer(modifier = Modifier.height(6.dp))
}

@Composable
private fun DownloadsHeader(
    uiState: VeloxUiState,
    isWideScreen: Boolean,
    hasActive: Boolean,
    completedCount: Int,
    resumableCount: Int,
    searchExpanded: Boolean,
    sortMenuExpanded: Boolean,
    moreMenuExpanded: Boolean,
    onToggleSearch: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onSortMenuToggle: (Boolean) -> Unit,
    onSortSelected: (SortMode) -> Unit,
    onMoreMenuToggle: (Boolean) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onImportTxtFile: () -> Unit,
    onExportTxt: () -> Unit,
    onClearCompleted: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = if (isWideScreen) 8.dp else 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Downloader",
                                style = if (isWideScreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                                color = VeloxColors.TextPrimary,
                                maxLines = 1
                            )
                            Text(
                                text = "X",
                                style = if (isWideScreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                                color = VeloxColors.CyanPrimary,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(VeloxColors.CyanContainer)
                                .border(0.67.dp, VeloxColors.CyanPrimary.copy(alpha = 0.42f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            val displayVersion = remember {
                                BuildConfig.VERSION_NAME.substringBeforeLast('.', BuildConfig.VERSION_NAME)
                            }
                            Text(
                                text = "v$displayVersion",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (!isWideScreen) {
                        Spacer(modifier = Modifier.height(3.dp))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val limitActive = uiState.settings.globalSpeedLimitKbps > 0L
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(if (hasActive || limitActive) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                                .border(
                                    1.dp,
                                    if (hasActive || limitActive) VeloxColors.CyanPrimary.copy(alpha = 0.35f) else VeloxColors.HairlineBorder,
                                    RoundedCornerShape(percent = 50)
                                )
                                .clickable(onClick = onOpenSpeedSheet)
                                .testTag("header_speed_pill")
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = "Speed & bandwidth limit",
                                tint = if (hasActive || limitActive) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = when {
                                    limitActive -> "Cap ${FormatUtils.formatSpeedLimit(uiState.settings.globalSpeedLimitKbps)}"
                                    hasActive -> "Peak Turbo"
                                    else -> "Speed Cap"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasActive || limitActive) VeloxColors.CyanPrimary else VeloxColors.TextSecondary
                            )
                        }
                        if (!hasActive && resumableCount > 0) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(VeloxColors.EmeraldContainer)
                                    .border(1.dp, VeloxColors.EmeraldSuccess.copy(alpha = 0.4f), RoundedCornerShape(percent = 50))
                                    .clickable(onClick = onResumeAll)
                                    .testTag("header_resume_all_pill")
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(R.string.downloads_resume_all),
                                    tint = VeloxColors.EmeraldSuccess,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "Resume ($resumableCount)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.EmeraldSuccess,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        } else if (uiState.allTasks.isNotEmpty()) {
                            Text(
                                text = "${uiState.allTasks.size} • ${FormatUtils.formatBytes(uiState.localStorageBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextTertiary
                            )
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleSearch,
                    modifier = Modifier.testTag("downloads_search_toggle")
                ) {
                    Icon(
                        imageVector = if (searchExpanded) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.cd_search),
                        tint = if (searchExpanded) VeloxColors.CyanPrimary else VeloxColors.TextPrimary
                    )
                }

                Box {
                    IconButton(
                        onClick = { onSortMenuToggle(true) },
                        modifier = Modifier.testTag("downloads_sort_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = "Sort downloads",
                            tint = VeloxColors.TextPrimary
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { onSortMenuToggle(false) },
                        containerColor = VeloxColors.ObsidianElevated
                    ) {
                        SortMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = mode.label,
                                        color = if (mode == uiState.sortMode) VeloxColors.CyanPrimary else VeloxColors.TextPrimary,
                                        fontWeight = if (mode == uiState.sortMode) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    onSortSelected(mode)
                                    onSortMenuToggle(false)
                                }
                            )
                        }
                    }
                }

                Box {
                    IconButton(
                        onClick = { onMoreMenuToggle(true) },
                        modifier = Modifier.testTag("downloads_more_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.cd_more_options),
                            tint = VeloxColors.TextPrimary
                        )
                    }
                    DropdownMenu(
                        expanded = moreMenuExpanded,
                        onDismissRequest = { onMoreMenuToggle(false) },
                        containerColor = VeloxColors.ObsidianElevated
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.downloads_import_txt), color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Description, null, tint = VeloxColors.CyanPrimary) },
                            onClick = { onMoreMenuToggle(false); onImportTxtFile() }
                        )
                        if (uiState.allTasks.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.downloads_export_txt), color = VeloxColors.TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.IosShare, null, tint = VeloxColors.TextSecondary) },
                                onClick = { onMoreMenuToggle(false); onExportTxt() }
                            )
                        }
                        if (hasActive) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.downloads_pause_all), color = VeloxColors.AmberPaused) },
                                leadingIcon = { Icon(Icons.Rounded.Pause, null, tint = VeloxColors.AmberPaused) },
                                onClick = { onMoreMenuToggle(false); onPauseAll() }
                            )
                        } else if (uiState.allTasks.any { it.task.status == DownloadStatus.PAUSED || it.task.status == DownloadStatus.FAILED }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.downloads_resume_all), color = VeloxColors.CyanPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.PlayArrow, null, tint = VeloxColors.CyanPrimary) },
                                onClick = { onMoreMenuToggle(false); onResumeAll() }
                            )
                        }
                        if (completedCount > 0) {
                            DropdownMenuItem(
                                text = { Text("${stringResource(R.string.downloads_clear_completed)} ($completedCount)", color = VeloxColors.TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.DeleteSweep, null, tint = VeloxColors.TextSecondary) },
                                onClick = { onMoreMenuToggle(false); onClearCompleted() }
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = searchExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChanged,
                placeholder = {
                    Text(stringResource(R.string.downloads_search_hint), color = VeloxColors.TextTertiary)
                },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = veloxTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("downloads_search_input")
            )
        }
    }
}

@Composable
private fun MultiSelectHeader(
    selectedCount: Int,
    canMergePdfs: Boolean,
    canZipFiles: Boolean,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    onMergePdfs: () -> Unit,
    onZipSelected: () -> Unit,
    onPauseSelected: () -> Unit,
    onResumeSelected: () -> Unit,
    onExportSelected: () -> Unit,
    onDeleteSelected: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(VeloxColors.ObsidianElevated)
            .border(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClear) {
            Icon(Icons.Rounded.Close, contentDescription = "Cancel selection", tint = VeloxColors.TextPrimary)
        }
        Text(
            text = "$selectedCount selected",
            style = MaterialTheme.typography.titleMedium,
            color = VeloxColors.CyanPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (canMergePdfs) {
            IconButton(
                onClick = onMergePdfs,
                modifier = Modifier.testTag("multi_select_merge_pdf_button")
            ) {
                Icon(Icons.Rounded.PictureAsPdf, contentDescription = "Merge selected PDFs", tint = VeloxColors.VioletAccent)
            }
        }
        if (canZipFiles) {
            IconButton(
                onClick = onZipSelected,
                modifier = Modifier.testTag("multi_select_zip_button")
            ) {
                Icon(Icons.Rounded.FolderZip, contentDescription = "Pack selected files to ZIP", tint = VeloxColors.AmberPaused)
            }
        }
        IconButton(onClick = onSelectAll) {
            Icon(Icons.Rounded.SelectAll, contentDescription = "Select all", tint = VeloxColors.TextPrimary)
        }
        IconButton(onClick = onResumeSelected) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume selected", tint = VeloxColors.CyanPrimary)
        }
        IconButton(onClick = onPauseSelected) {
            Icon(Icons.Rounded.Pause, contentDescription = "Pause selected", tint = VeloxColors.AmberPaused)
        }
        IconButton(onClick = onExportSelected) {
            Icon(Icons.Rounded.IosShare, contentDescription = "Export selected", tint = VeloxColors.TextSecondary)
        }
        IconButton(onClick = onDeleteSelected) {
            Icon(Icons.Rounded.Delete, contentDescription = "Delete selected", tint = VeloxColors.CoralError)
        }
    }
}

@Composable
private fun ScopedTransferCard(
    item: TaskWithSegments,
    telemetryFlow: StateFlow<EngineTelemetry>,
    isSelected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPause: () -> Unit,
    onStopAndSaveLive: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onOpenFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Only subscribe to live telemetry while this specific task is actively running!
    // Completed, paused, queued, and failed cards do ZERO recompositions at 120Hz.
    val liveMetrics: TaskLiveMetrics? = if (item.task.status.isActive) {
        val collected by remember(telemetryFlow, item.task.id) {
            telemetryFlow.map { it.taskMetrics[item.task.id] }.distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = telemetryFlow.value.taskMetrics[item.task.id])
        collected
    } else {
        null
    }

    TransferCard(
        item = item,
        liveMetrics = liveMetrics,
        isSelected = isSelected,
        selectionMode = selectionMode,
        onClick = onClick,
        onLongClick = onLongClick,
        onPause = onPause,
        onStopAndSaveLive = onStopAndSaveLive,
        onResume = onResume,
        onRetry = onRetry,
        onOpenFile = onOpenFile,
        modifier = modifier
    )
}

@Composable
private fun TransferCard(
    item: TaskWithSegments,
    liveMetrics: TaskLiveMetrics?,
    isSelected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPause: () -> Unit,
    onStopAndSaveLive: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onOpenFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    val task = item.task
    val isLiveProtocol = remember(task.finalUrl) { CategoryClassifier.isLiveStreamProtocolUrl(task.finalUrl) }
    val downloaded = liveMetrics?.downloadedBytes ?: task.downloadedBytes
    val total = liveMetrics?.totalBytes?.takeIf { it > 0L } ?: task.totalBytes
    val speed = liveMetrics?.speedBytesPerSec ?: 0L
    val eta = liveMetrics?.etaSeconds ?: -1L
    val activeThreads = liveMetrics?.activeThreads ?: 0

    val segments = remember(item.segments, liveMetrics?.segments, task.status) {
        liveMetrics?.segments ?: item.segments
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
    }

    val cardBg = if (isSelected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard
    val cardBorder = when {
        isSelected -> VeloxColors.CyanPrimary
        task.status == DownloadStatus.MUXING -> VeloxColors.VioletAccent.copy(alpha = 0.45f)
        task.status == DownloadStatus.DOWNLOADING -> VeloxColors.CyanPrimary.copy(alpha = 0.44f)
        task.status == DownloadStatus.COMPLETED -> VeloxColors.EmeraldSuccess.copy(alpha = 0.20f)
        else -> VeloxColors.HairlineBorder
    }

    OneUiSurfaceCard(
        containerColor = cardBg,
        borderColor = cardBorder,
        cornerRadius = 22.dp,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("download_task_card_${task.id}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectionMode) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) VeloxColors.CyanPrimary else VeloxColors.ObsidianElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = if (isSelected) "Selected" else "Not selected",
                            tint = if (isSelected) VeloxColors.PitchBlack else VeloxColors.TextTertiary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                } else {
                    CategoryIconBadge(category = task.category)
                }

                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        color = VeloxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusPill(status = task.status)
                        PriorityBadge(priority = task.taskPriority)
                        val mirrorCount = remember(task.mirrorUrlsJson) { task.mirrorUrlList().size }
                        MirrorCountBadge(count = mirrorCount)
                        val engineBadge = remember(task.isDashStream, task.isHlsStream, isLiveProtocol, task.fileName) {
                            when {
                                isLiveProtocol -> "LIVE"
                                task.isDashStream -> "DASH"
                                task.isHlsStream -> "HLS"
                                else -> task.fileName.substringAfterLast('.', "")
                                    .takeIf { it.length in 2..5 && it.all { ch -> ch.isLetterOrDigit() } }
                                    ?.uppercase()
                                    .orEmpty()
                            }
                        }
                        if (engineBadge.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(VeloxColors.ObsidianElevated)
                                    .border(0.5.dp, VeloxColors.HairlineBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = engineBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (task.isDashStream || task.isHlsStream || isLiveProtocol) VeloxColors.VioletAccent else VeloxColors.TextSecondary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Text(
                            text = FormatUtils.hostFromUrl(task.url),
                            style = MaterialTheme.typography.bodySmall,
                            color = VeloxColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (!selectionMode) {
                    Spacer(modifier = Modifier.width(8.dp))
                    val action = when (task.status) {
                        DownloadStatus.DOWNLOADING -> if (isLiveProtocol) {
                            CardAction(Icons.Rounded.StopCircle, "Stop and save live recording", VeloxColors.EmeraldContainer, VeloxColors.EmeraldSuccess, onStopAndSaveLive)
                        } else {
                            CardAction(Icons.Rounded.Pause, stringResource(R.string.cd_pause), VeloxColors.CyanContainer, VeloxColors.CyanPrimary, onPause)
                        }
                        DownloadStatus.PROBING, DownloadStatus.QUEUED ->
                            CardAction(Icons.Rounded.Pause, stringResource(R.string.cd_pause), VeloxColors.CyanContainer, VeloxColors.CyanPrimary, onPause)
                        DownloadStatus.MUXING ->
                            CardAction(Icons.Rounded.Pause, stringResource(R.string.cd_pause), Color(0xFF1D1531), VeloxColors.VioletAccent, onPause)
                        DownloadStatus.PAUSED ->
                            CardAction(Icons.Rounded.PlayArrow, stringResource(R.string.cd_resume), VeloxColors.ObsidianElevated, VeloxColors.TextPrimary, onResume)
                        DownloadStatus.FAILED ->
                            CardAction(Icons.Rounded.Refresh, stringResource(R.string.cd_retry), VeloxColors.CoralContainer, VeloxColors.CoralError, onRetry)
                        DownloadStatus.COMPLETED ->
                            CardAction(Icons.Rounded.FileOpen, stringResource(R.string.cd_open_file), VeloxColors.EmeraldContainer, VeloxColors.EmeraldSuccess, onOpenFile)
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(action.bg)
                            .border(1.dp, action.tint.copy(alpha = 0.35f), CircleShape)
                            .clickable(onClick = action.onClick)
                            .testTag("task_action_button_${task.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = action.icon,
                            contentDescription = action.desc,
                            tint = action.tint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SegmentProgressStrip(
                totalBytes = total,
                downloadedBytes = downloaded,
                status = task.status,
                segments = segments,
                height = 7.dp
            )

            Spacer(modifier = Modifier.height(9.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val sizeLabel = if (total > 0L) {
                    "${FormatUtils.formatBytes(downloaded)} / ${FormatUtils.formatBytes(total)}"
                } else {
                    FormatUtils.formatBytes(downloaded)
                }
                Text(
                    text = sizeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = VeloxColors.TextSecondary
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (task.status == DownloadStatus.DOWNLOADING) {
                        if (activeThreads > 1) {
                            Text("${activeThreads}x", style = MaterialTheme.typography.labelSmall, color = VeloxColors.SkyGlow)
                        }
                        Text(
                            text = FormatUtils.formatSpeed(speed),
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (eta > 0L) {
                            Text(FormatUtils.formatEta(eta), style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                        }
                    } else if (task.status == DownloadStatus.MUXING) {
                        Text(
                            text = "Muxing A+V…",
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.VioletAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else if ((task.status == DownloadStatus.FAILED || task.status == DownloadStatus.PAUSED) && task.errorMessage.isNotBlank()) {
                        Text(
                            text = task.errorMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (task.status == DownloadStatus.FAILED) VeloxColors.CoralError else VeloxColors.AmberPaused,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = FormatUtils.formatPercent(downloaded, total),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (task.status == DownloadStatus.COMPLETED) VeloxColors.EmeraldSuccess else VeloxColors.TextTertiary
                        )
                    }
                }
            }
        }
    }
}

private data class CardAction(
    val icon: ImageVector,
    val desc: String,
    val bg: Color,
    val tint: Color,
    val onClick: () -> Unit
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyTransfersState(
    hasAnyTasks: Boolean,
    isWideScreen: Boolean,
    onPasteClipboard: () -> Unit,
    onImportTxtFile: () -> Unit,
    onOpenBrowser: () -> Unit,
    onClearFilter: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = if (isWideScreen) 14.dp else 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!hasAnyTasks) {
                Canvas(modifier = Modifier.size(if (isWideScreen) 64.dp else 80.dp)) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = size.minDimension / 2f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(VeloxColors.CyanPrimary.copy(alpha = 0.24f), Color.Transparent),
                            center = Offset(cx, cy),
                            radius = r
                        )
                    )
                    drawCircle(
                        color = VeloxColors.CyanPrimary.copy(alpha = 0.35f),
                        radius = r * 0.72f,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    // Sharp downward arrow
                    drawLine(
                        color = VeloxColors.CyanPrimary,
                        start = Offset(cx, cy - r * 0.32f),
                        end = Offset(cx, cy + r * 0.24f),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = VeloxColors.CyanPrimary,
                        start = Offset(cx - r * 0.24f, cy + r * 0.04f),
                        end = Offset(cx, cy + r * 0.26f),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = VeloxColors.CyanPrimary,
                        start = Offset(cx + r * 0.24f, cy + r * 0.04f),
                        end = Offset(cx, cy + r * 0.26f),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = VeloxColors.SkyGlow,
                        start = Offset(cx - r * 0.28f, cy + r * 0.42f),
                        end = Offset(cx + r * 0.28f, cy + r * 0.42f),
                        strokeWidth = 2.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                Spacer(modifier = Modifier.height(if (isWideScreen) 10.dp else 18.dp))
            }

            Text(
                text = if (hasAnyTasks) "No matching downloads" else stringResource(R.string.downloads_empty_title),
                style = MaterialTheme.typography.headlineMedium,
                color = VeloxColors.TextPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = if (hasAnyTasks) {
                    "Clear your search or switch back to All to see your downloads."
                } else {
                    stringResource(R.string.downloads_empty_body)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = VeloxColors.TextSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(if (isWideScreen) 14.dp else 18.dp))

            if (!hasAnyTasks) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    listOf("32x TCP", "DoH 1.1.1.1", "Mirror Race", "FFmpeg", "PDFBox", "ARM64").forEach { spec ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(VeloxColors.ObsidianCard)
                                .border(0.67.dp, VeloxColors.LuminousBorder, RoundedCornerShape(percent = 50))
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = spec,
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(if (isWideScreen) 14.dp else 20.dp))
            }

            if (hasAnyTasks) {
                OutlinedButton(
                    onClick = onClearFilter,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .height(50.dp)
                        .testTag("empty_reset_filter_button")
                ) {
                    Text("Show All", color = VeloxColors.CyanPrimary)
                }
            } else {
                Button(
                    onClick = onPasteClipboard,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VeloxColors.CyanPrimary,
                        contentColor = VeloxColors.PitchBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("empty_paste_button")
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.downloads_paste_text), fontWeight = FontWeight.Bold)
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onImportTxtFile,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("empty_import_txt_button")
                    ) {
                        Icon(Icons.Rounded.Description, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(".txt / .html", color = VeloxColors.TextPrimary, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = onOpenBrowser,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.42f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("empty_open_browser_button")
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = null, tint = VeloxColors.VioletAccent, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Browser / PDF", color = VeloxColors.TextPrimary, maxLines = 1)
                    }
                }
            }
        }
    }
}
