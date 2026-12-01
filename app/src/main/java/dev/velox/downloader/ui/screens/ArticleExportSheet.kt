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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Subject
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Schedule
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.R
import dev.velox.downloader.data.model.ArticleExportFormat
import dev.velox.downloader.data.model.ArticleExportOptions
import dev.velox.downloader.data.model.ArticleFontScale
import dev.velox.downloader.data.model.ArticlePdfTheme
import dev.velox.downloader.data.model.ExtractedArticle
import dev.velox.downloader.ui.ArticleUiState
import dev.velox.downloader.ui.theme.VeloxColors

/**
 * Article Reader & PDF Studio Sheet:
 * Shows the isolated article preview (stripped of ads, menus, sidebars, comments)
 * and exports a publication-grade PDF (White, Sepia, or AMOLED Dark), Clean HTML, Markdown, or Text.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ArticleExportSheet(
    state: ArticleUiState,
    onExport: (ExtractedArticle, ArticleExportOptions) -> Unit,
    onDismiss: () -> Unit
) {
    if (state is ArticleUiState.Idle) return

    ModalBottomSheet(
        onDismissRequest = {
            if (state !is ArticleUiState.Exporting) onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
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
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (state) {
                is ArticleUiState.Extracting -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(VeloxColors.VioletAccent.copy(alpha = 0.14f))
                                .border(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.6.dp,
                                color = VeloxColors.VioletAccent
                            )
                        }
                        Text(
                            text = stringResource(R.string.article_extracting_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = VeloxColors.TextPrimary
                        )
                        Text(
                            text = state.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = VeloxColors.TextSecondary
                        )
                    }
                }

                is ArticleUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(VeloxColors.CoralContainer)
                            .border(1.dp, VeloxColors.CoralError.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = VeloxColors.CoralError)
                            Text("Article Isolation Failed", style = MaterialTheme.typography.titleMedium, color = VeloxColors.TextPrimary)
                        }
                        Text(state.message, style = MaterialTheme.typography.bodyMedium, color = VeloxColors.TextSecondary)
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Close", color = VeloxColors.TextPrimary)
                    }
                }

                is ArticleUiState.Ready, is ArticleUiState.Exporting -> {
                    val article = when (state) {
                        is ArticleUiState.Ready -> state.article
                        is ArticleUiState.Exporting -> state.article
                    }
                    val isExporting = state is ArticleUiState.Exporting
                    val exportingLabel = (state as? ArticleUiState.Exporting)?.formatLabel.orEmpty()

                    var fileName by remember(article.title, article.sourceUrl) { mutableStateOf(article.title.take(100)) }
                    var selectedFormat by remember { mutableStateOf(ArticleExportFormat.PDF) }
                    var selectedTheme by remember { mutableStateOf(ArticlePdfTheme.CLEAN_LIGHT) }
                    var selectedScale by remember { mutableStateOf(ArticleFontScale.STANDARD) }
                    var includeImages by remember { mutableStateOf(true) }
                    var includeFooter by remember { mutableStateOf(true) }

                    // Header with Article Isolated Badge
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(15.dp))
                                .background(VeloxColors.VioletAccent.copy(alpha = 0.16f))
                                .border(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.42f), RoundedCornerShape(15.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoStories,
                                contentDescription = null,
                                tint = VeloxColors.VioletAccent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.article_studio_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = VeloxColors.TextPrimary
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(VeloxColors.EmeraldContainer)
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Clean",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VeloxColors.EmeraldSuccess
                                    )
                                }
                            }
                            val metaLine = listOfNotNull(
                                article.siteName.takeIf { it.isNotBlank() },
                                article.byline.takeIf { it.isNotBlank() },
                                article.publishedDate.takeIf { it.isNotBlank() }
                            ).joinToString(" • ").ifBlank { "Article content isolated" }
                            Text(
                                text = metaLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Isolated Article Preview Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(VeloxColors.ObsidianCard)
                            .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(20.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = article.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = VeloxColors.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (article.excerpt.isNotBlank()) {
                            Text(
                                text = article.excerpt,
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextSecondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ArticleMetricChip(Icons.AutoMirrored.Rounded.Subject, "${article.wordCount} words")
                            ArticleMetricChip(Icons.Rounded.Schedule, "${article.estimatedReadMinutes} min")
                            if (article.imageCount > 0) {
                                ArticleMetricChip(Icons.Rounded.Image, "${article.imageCount} img")
                            }
                        }
                    }

                    // Output File Name
                    OutlinedTextField(
                        value = fileName,
                        onValueChange = { fileName = it },
                        enabled = !isExporting,
                        label = { Text("Document Name (.${selectedFormat.extension})", color = VeloxColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VeloxColors.VioletAccent,
                            unfocusedBorderColor = VeloxColors.HairlineBorder,
                            focusedContainerColor = VeloxColors.ObsidianCard,
                            unfocusedContainerColor = VeloxColors.ObsidianCard,
                            focusedTextColor = VeloxColors.TextPrimary,
                            unfocusedTextColor = VeloxColors.TextPrimary,
                            cursorColor = VeloxColors.VioletAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("article_filename_input")
                    )

                    // Output Format Selector
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Output Format", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ArticleExportFormat.entries.forEach { fmt ->
                                val selected = fmt == selectedFormat
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (selected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                                        .border(
                                            1.dp,
                                            if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                            RoundedCornerShape(14.dp)
                                        )
                                        .clickable(enabled = !isExporting) { selectedFormat = fmt }
                                        .testTag("article_format_${fmt.name.lowercase()}")
                                        .padding(horizontal = 14.dp, vertical = 9.dp)
                                ) {
                                    Text(
                                        text = fmt.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    // Paper Theme Swatches (for PDF & Clean HTML)
                    AnimatedVisibility(visible = selectedFormat == ArticleExportFormat.PDF || selectedFormat == ArticleExportFormat.READER_HTML) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Page Style", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ArticlePdfTheme.entries.forEach { theme ->
                                    val selected = theme == selectedTheme
                                    val (swatchBg, swatchFg) = when (theme) {
                                        ArticlePdfTheme.CLEAN_LIGHT -> Color.White to Color(0xFF111827)
                                        ArticlePdfTheme.WARM_SEPIA -> Color(0xFFF8F2E4) to Color(0xFF2B2118)
                                        ArticlePdfTheme.AMOLED_DARK -> Color.Black to Color(0xFF00D8FF)
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(if (selected) VeloxColors.CyanContainer else VeloxColors.ObsidianCard)
                                            .border(
                                                width = if (selected) 1.5.dp else 1.dp,
                                                color = if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                                shape = RoundedCornerShape(16.dp)
                                            )
                                            .clickable(enabled = !isExporting) { selectedTheme = theme }
                                            .padding(10.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = 40.dp, height = 26.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(swatchBg)
                                                .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(6.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("Aa", style = MaterialTheme.typography.labelSmall, color = swatchFg, fontWeight = FontWeight.Bold)
                                        }
                                        Text(
                                            text = theme.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // PDF Typography Size & Image Options
                    AnimatedVisibility(visible = selectedFormat == ArticleExportFormat.PDF) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Typography Size", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ArticleFontScale.entries.forEach { scale ->
                                    val selected = scale == selectedScale
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(if (selected) VeloxColors.ObsidianElevated else VeloxColors.ObsidianCard)
                                            .border(
                                                1.dp,
                                                if (selected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                                RoundedCornerShape(14.dp)
                                            )
                                            .clickable(enabled = !isExporting) { selectedScale = scale }
                                            .padding(vertical = 9.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = scale.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (selected) VeloxColors.CyanPrimary else VeloxColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Options Toggles
                    if (selectedFormat != ArticleExportFormat.PLAIN_TEXT && article.imageCount > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(VeloxColors.ObsidianCard)
                                .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Embed Article Images", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                                Text(
                                    text = "Include ${article.imageCount} isolated figure${if (article.imageCount == 1) "" else "s"} inside the document",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VeloxColors.TextTertiary
                                )
                            }
                            Switch(
                                checked = includeImages,
                                onCheckedChange = { includeImages = it },
                                enabled = !isExporting,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = VeloxColors.PitchBlack,
                                    checkedTrackColor = VeloxColors.CyanPrimary,
                                    uncheckedThumbColor = VeloxColors.TextSecondary,
                                    uncheckedTrackColor = VeloxColors.ObsidianElevated
                                )
                            )
                        }
                    }

                    if (selectedFormat == ArticleExportFormat.PDF && article.sourceUrl.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(VeloxColors.ObsidianCard)
                                .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Include Source Attribution", style = MaterialTheme.typography.titleSmall, color = VeloxColors.TextPrimary)
                                Text(
                                    text = "Add original article link at the end of the PDF",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VeloxColors.TextTertiary
                                )
                            }
                            Switch(
                                checked = includeFooter,
                                onCheckedChange = { includeFooter = it },
                                enabled = !isExporting,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = VeloxColors.PitchBlack,
                                    checkedTrackColor = VeloxColors.CyanPrimary,
                                    uncheckedThumbColor = VeloxColors.TextSecondary,
                                    uncheckedTrackColor = VeloxColors.ObsidianElevated
                                )
                            )
                        }
                    }

                    // Primary Save CTA
                    Button(
                        onClick = {
                            onExport(
                                article,
                                ArticleExportOptions(
                                    fileName = fileName.trim().ifBlank { article.title },
                                    format = selectedFormat,
                                    pdfTheme = selectedTheme,
                                    fontScale = selectedScale,
                                    includeImages = includeImages,
                                    includeSourceFooter = includeFooter
                                )
                            )
                        },
                        enabled = !isExporting,
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VeloxColors.CyanPrimary,
                            contentColor = VeloxColors.PitchBlack,
                            disabledContainerColor = VeloxColors.ObsidianElevated,
                            disabledContentColor = VeloxColors.TextSecondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .testTag("article_export_save_button")
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.2.dp,
                                color = VeloxColors.CyanPrimary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Building $exportingLabel…", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(
                                imageVector = if (selectedFormat == ArticleExportFormat.PDF) Icons.Rounded.PictureAsPdf else Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Save Isolated Article as ${selectedFormat.label}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                ArticleUiState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun ArticleMetricChip(icon: ImageVector, label: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(VeloxColors.ObsidianElevated)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(13.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary)
    }
}
