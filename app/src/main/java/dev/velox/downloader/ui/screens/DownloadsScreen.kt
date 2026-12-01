package dev.velox.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.SortMode
import dev.velox.downloader.data.model.TaskFilter
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.engine.LiveSegmentSnapshot
import dev.velox.downloader.engine.TaskLiveMetrics
import dev.velox.downloader.ui.VeloxUiState
import dev.velox.downloader.ui.components.CategoryIconBadge
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.components.SegmentProgressStrip
import dev.velox.downloader.ui.components.StatusPill
import dev.velox.downloader.ui.theme.VeloxColors

@Composable
fun DownloadsScreen(
    uiState: VeloxUiState,
    onFilterSelected: (TaskFilter) -> Unit,
    onSortSelected: (SortMode) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onOpenAddSheet: (String?) -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenTaskDetail: (Long) -> Unit,
    onPauseTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onRetryTask: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var searchExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    val hasActive = uiState.telemetry.activeTaskCount > 0
    val hasPausedOrFailed = uiState.allTasks.any {
        it.task.status == DownloadStatus.PAUSED || it.task.status == DownloadStatus.FAILED
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Crisp One UI 7 Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.transfers_title),
                            style = MaterialTheme.typography.headlineLarge,
                            color = VeloxColors.TextPrimary
                        )
                        if (hasActive) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${FormatUtils.formatSpeed(uiState.telemetry.aggregateSpeedBytesPerSec)}  •  ${uiState.telemetry.activeThreadCount} threads",
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.CyanPrimary
                            )
                        } else if (uiState.allTasks.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${uiState.allTasks.size} item${if (uiState.allTasks.size == 1) "" else "s"}  •  ${FormatUtils.formatBytes(uiState.localStorageBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextSecondary
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasActive) {
                            IconButton(
                                onClick = onPauseAll,
                                modifier = Modifier.testTag("pause_all_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Pause,
                                    contentDescription = stringResource(R.string.transfers_pause_all),
                                    tint = VeloxColors.AmberPaused
                                )
                            }
                        } else if (hasPausedOrFailed) {
                            IconButton(
                                onClick = onResumeAll,
                                modifier = Modifier.testTag("resume_all_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(R.string.transfers_resume_all),
                                    tint = VeloxColors.CyanPrimary
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                searchExpanded = !searchExpanded
                                if (!searchExpanded) onSearchQueryChanged("")
                            },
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
                                onClick = { sortMenuExpanded = true },
                                modifier = Modifier.testTag("downloads_sort_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapVert,
                                    contentDescription = "Sort transfers",
                                    tint = VeloxColors.TextPrimary
                                )
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false },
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
                                            sortMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }

                        if (uiState.allTasks.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    FormatUtils.shareExportedLinks(context, uiState.allTasks.map { it.task })
                                },
                                modifier = Modifier.testTag("downloads_export_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.IosShare,
                                    contentDescription = stringResource(R.string.cd_export),
                                    tint = VeloxColors.TextPrimary
                                )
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
                            Text(
                                text = stringResource(R.string.transfers_search_hint),
                                color = VeloxColors.TextTertiary
                            )
                        },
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
                            .padding(top = 10.dp)
                            .testTag("downloads_search_input")
                    )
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
                Spacer(modifier = Modifier.height(12.dp))
            }

            // Transfer List or Clean Empty State
            if (uiState.filteredTasks.isEmpty()) {
                EmptyTransfersState(
                    hasAnyTasks = uiState.allTasks.isNotEmpty(),
                    onPasteClipboard = {
                        val clip = FormatUtils.readClipboardText(context)
                        onOpenAddSheet(clip)
                    },
                    onOpenBrowser = onOpenBrowser,
                    onClearFilter = {
                        onFilterSelected(TaskFilter.ALL)
                        onSearchQueryChanged("")
                    }
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        items = uiState.filteredTasks,
                        key = { it.task.id }
                    ) { item ->
                        val liveMetrics = uiState.telemetry.taskMetrics[item.task.id]
                        TransferCard(
                            item = item,
                            liveMetrics = liveMetrics,
                            onClick = { onOpenTaskDetail(item.task.id) },
                            onPause = { onPauseTask(item.task.id) },
                            onResume = { onResumeTask(item.task.id) },
                            onRetry = { onRetryTask(item.task.id) },
                            onOpenFile = { FormatUtils.openDownloadedFile(context, item.task) }
                        )
                    }
                }
            }
        }

        // Thumb-Reachable Floating Action Pill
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
                    text = stringResource(R.string.transfers_add),
                    fontWeight = FontWeight.Bold
                )
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 16.dp)
                .testTag("transfers_add_fab")
        )
    }
}

@Composable
private fun TransferCard(
    item: TaskWithSegments,
    liveMetrics: TaskLiveMetrics?,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onOpenFile: () -> Unit
) {
    val task = item.task
    val downloaded = liveMetrics?.downloadedBytes ?: task.downloadedBytes
    val total = liveMetrics?.totalBytes?.takeIf { it > 0L } ?: task.totalBytes
    val speed = liveMetrics?.speedBytesPerSec ?: 0L
    val eta = liveMetrics?.etaSeconds ?: -1L
    val activeThreads = liveMetrics?.activeThreads ?: 0

    val segments = liveMetrics?.segments ?: item.segments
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

    OneUiSurfaceCard(
        containerColor = VeloxColors.ObsidianCard,
        borderColor = if (task.status == DownloadStatus.DOWNLOADING) {
            VeloxColors.CyanPrimary.copy(alpha = 0.35f)
        } else {
            VeloxColors.HairlineBorder
        },
        cornerRadius = 22.dp,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("download_task_card_${task.id}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CategoryIconBadge(category = task.category)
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(status = task.status)
                        Text(
                            text = FormatUtils.hostFromUrl(task.url),
                            style = MaterialTheme.typography.bodySmall,
                            color = VeloxColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))

                val action = when (task.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.QUEUED ->
                        CardAction(
                            Icons.Rounded.Pause,
                            stringResource(R.string.cd_pause),
                            VeloxColors.CyanContainer,
                            VeloxColors.CyanPrimary,
                            onPause
                        )
                    DownloadStatus.PAUSED ->
                        CardAction(
                            Icons.Rounded.PlayArrow,
                            stringResource(R.string.cd_resume),
                            VeloxColors.ObsidianElevated,
                            VeloxColors.TextPrimary,
                            onResume
                        )
                    DownloadStatus.FAILED ->
                        CardAction(
                            Icons.Rounded.Refresh,
                            stringResource(R.string.cd_retry),
                            VeloxColors.CoralContainer,
                            VeloxColors.CoralError,
                            onRetry
                        )
                    DownloadStatus.COMPLETED ->
                        CardAction(
                            Icons.Rounded.FileOpen,
                            stringResource(R.string.cd_open_file),
                            VeloxColors.EmeraldContainer,
                            VeloxColors.EmeraldSuccess,
                            onOpenFile
                        )
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(action.bg)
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

            Spacer(modifier = Modifier.height(12.dp))

            SegmentProgressStrip(
                totalBytes = total,
                downloadedBytes = downloaded,
                status = task.status,
                segments = segments,
                height = 6.dp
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (task.status == DownloadStatus.DOWNLOADING) {
                        if (activeThreads > 1) {
                            Text(
                                text = "${activeThreads}x",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.SkyGlow
                            )
                        }
                        Text(
                            text = FormatUtils.formatSpeed(speed),
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (eta > 0L) {
                            Text(
                                text = FormatUtils.formatEta(eta),
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextTertiary
                            )
                        }
                    } else if (task.status == DownloadStatus.FAILED && task.errorMessage.isNotBlank()) {
                        Text(
                            text = task.errorMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.CoralError,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = FormatUtils.formatPercent(downloaded, total),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (task.status == DownloadStatus.COMPLETED) {
                                VeloxColors.EmeraldSuccess
                            } else {
                                VeloxColors.TextTertiary
                            }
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

@Composable
private fun EmptyTransfersState(
    hasAnyTasks: Boolean,
    onPasteClipboard: () -> Unit,
    onOpenBrowser: () -> Unit,
    onClearFilter: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (hasAnyTasks) "No matching transfers" else stringResource(R.string.transfers_empty_title),
            style = MaterialTheme.typography.headlineMedium,
            color = VeloxColors.TextPrimary
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (hasAnyTasks) {
                "Clear your search or switch back to All to see your transfers."
            } else {
                stringResource(R.string.transfers_empty_body)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = VeloxColors.TextSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(24.dp))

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
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onPasteClipboard,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("empty_paste_clipboard_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentPaste,
                        contentDescription = null,
                        tint = VeloxColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.transfers_paste_link), color = VeloxColors.TextPrimary)
                }

                Button(
                    onClick = onOpenBrowser,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VeloxColors.ObsidianElevated,
                        contentColor = VeloxColors.TextPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("empty_open_browser_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        tint = VeloxColors.CyanPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.transfers_open_browser), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
