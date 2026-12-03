package dev.velox.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserHistorySheet(
    history: List<BrowserHistoryEntity>,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }

    val filtered = remember(history, query) {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) history
        else history.filter {
            it.title.lowercase(Locale.US).contains(q) ||
                it.url.lowercase(Locale.US).contains(q) ||
                it.host.lowercase(Locale.US).contains(q)
        }
    }

    val grouped = remember(filtered) {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val startOfToday = cal.timeInMillis
        val startOfYesterday = startOfToday - 86_400_000L

        val today = mutableListOf<BrowserHistoryEntity>()
        val yesterday = mutableListOf<BrowserHistoryEntity>()
        val earlier = mutableListOf<BrowserHistoryEntity>()
        for (entry in filtered) {
            when {
                entry.visitedAt >= startOfToday -> today.add(entry)
                entry.visitedAt >= startOfYesterday -> yesterday.add(entry)
                else -> earlier.add(entry)
            }
        }
        buildList {
            if (today.isNotEmpty()) add("Today" to today)
            if (yesterday.isNotEmpty()) add("Yesterday" to yesterday)
            if (earlier.isNotEmpty()) add("Earlier" to earlier)
        }
    }

    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFormat = remember { SimpleDateFormat("MMM d", Locale.getDefault()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = VeloxColors.CyanPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.browser_history_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = VeloxColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${history.size} / ${VeloxDao.MAX_BROWSER_HISTORY_ENTRIES} saved • oldest auto-deleted",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.TextTertiary
                        )
                    }
                }
                if (history.isNotEmpty()) {
                    Text(
                        text = "Clear All",
                        style = MaterialTheme.typography.labelLarge,
                        color = VeloxColors.CoralError,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onClearAll)
                            .testTag("history_clear_all_button")
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (history.isNotEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.browser_history_search_hint),
                            color = VeloxColors.TextTertiary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = VeloxColors.TextTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_close),
                                    tint = VeloxColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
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
                        .testTag("history_search_input")
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = VeloxColors.TextTertiary,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = if (history.isEmpty()) "No browsing history yet" else "No matching sites found",
                            style = MaterialTheme.typography.titleMedium,
                            color = VeloxColors.TextSecondary
                        )
                        if (history.isEmpty()) {
                            Text(
                                text = "Visited sites are saved automatically while WebView cache & cookies stay zeroed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextTertiary
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp)
                ) {
                    grouped.forEach { (sectionTitle, entries) ->
                        item(key = "header_$sectionTitle") {
                            Text(
                                text = sectionTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp)
                            )
                        }
                        items(entries, key = { it.id }) { entry ->
                            OneUiSurfaceCard(
                                containerColor = VeloxColors.ObsidianCard,
                                cornerRadius = 18.dp,
                                onClick = {
                                    onDismiss()
                                    onOpenUrl(entry.url)
                                }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(VeloxColors.ObsidianElevated)
                                            .border(1.dp, VeloxColors.HairlineBorder, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Public,
                                            contentDescription = null,
                                            tint = VeloxColors.TextSecondary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = VeloxColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        val stamp = if (sectionTitle == "Today" || sectionTitle == "Yesterday") {
                                            timeFormat.format(Date(entry.visitedAt))
                                        } else {
                                            dateFormat.format(Date(entry.visitedAt))
                                        }
                                        Text(
                                            text = "${entry.host.ifBlank { entry.url }} • $stamp",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = VeloxColors.TextTertiary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { onCopyUrl(entry.url) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = "Copy website URL",
                                            tint = VeloxColors.TextSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteEntry(entry.id) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete history entry",
                                            tint = VeloxColors.TextTertiary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
