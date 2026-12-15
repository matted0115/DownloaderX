package dev.velox.downloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.DocumentCaptureBundle
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.PdfCompileOptions
import dev.velox.downloader.ui.DocumentCaptureUiState
import dev.velox.downloader.ui.ModelAnalysisUiState
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentCaptureSheet(
    captureState: DocumentCaptureUiState,
    analysisState: ModelAnalysisUiState,
    aiModels: List<CustomModelEntity>,
    canPrintWebView: Boolean,
    onPrintWebView: () -> Unit,
    onIsolateArticle: (DocumentCaptureBundle) -> Unit,
    onCompileGalleryToPdf: (DocumentCaptureBundle, List<GalleryItem>, PdfCompileOptions) -> Unit,
    onDownloadGalleryItems: (DocumentCaptureBundle, List<GalleryItem>) -> Unit,
    onRunAiAnalysis: (DocumentCaptureBundle, CustomModelEntity?) -> Unit,
    onDownloadExtractedLinks: (List<String>) -> Unit,
    onOpenModelsStudio: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showGalleryStudio by remember { mutableStateOf(false) }

    val activeBundle = when (captureState) {
        is DocumentCaptureUiState.Ready -> captureState.bundle
        is DocumentCaptureUiState.CompilingPdf -> captureState.bundle
        else -> null
    }

    if (showGalleryStudio && activeBundle != null) {
        val suggestedName = (analysisState as? ModelAnalysisUiState.Ready)?.result?.suggestedFileName.orEmpty()
        GalleryStudioSheet(
            bundle = activeBundle,
            isCompiling = captureState is DocumentCaptureUiState.CompilingPdf,
            compileCurrent = (captureState as? DocumentCaptureUiState.CompilingPdf)?.current ?: 0,
            compileTotal = (captureState as? DocumentCaptureUiState.CompilingPdf)?.total ?: 0,
            defaultFileName = suggestedName,
            onCompileToPdf = { items, options ->
                onCompileGalleryToPdf(activeBundle, items, options)
            },
            onDownloadSelected = { items ->
                onDownloadGalleryItems(activeBundle, items)
                showGalleryStudio = false
            },
            onDismiss = { showGalleryStudio = false }
        )
        return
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
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Universal Document & Capture Hub",
                        style = MaterialTheme.typography.titleLarge,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = "Preview & choose format before downloading",
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.TextSecondary
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("doc_capture_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Capture Hub",
                        tint = VeloxColors.TextSecondary
                    )
                }
            }

            when (captureState) {
                is DocumentCaptureUiState.Scanning -> {
                    OneUiSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(26.dp),
                                color = VeloxColors.CyanPrimary,
                                strokeWidth = 2.5.dp
                            )
                            Column {
                                Text(
                                    text = "Inspecting Page & Viewers",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = VeloxColors.TextPrimary
                                )
                                Text(
                                    text = captureState.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VeloxColors.TextSecondary
                                )
                            }
                        }
                    }
                }
                is DocumentCaptureUiState.Error -> {
                    OneUiSurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = VeloxColors.CoralError.copy(alpha = 0.45f)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Capture Scan Error",
                                style = MaterialTheme.typography.titleMedium,
                                color = VeloxColors.CoralError
                            )
                            Text(
                                text = captureState.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = VeloxColors.TextSecondary
                            )
                        }
                    }
                }
                is DocumentCaptureUiState.Ready, is DocumentCaptureUiState.CompilingPdf -> {
                    val bundle = activeBundle!!
                    CaptureHubReadyContent(
                        bundle = bundle,
                        analysisState = analysisState,
                        aiModels = aiModels,
                        canPrintWebView = canPrintWebView,
                        onPrintWebView = onPrintWebView,
                        onIsolateArticle = { onIsolateArticle(bundle) },
                        onOpenGalleryStudio = { showGalleryStudio = true },
                        onDownloadDocument = { item -> onDownloadGalleryItems(bundle, listOf(item)) },
                        onDownloadAllDocuments = { onDownloadGalleryItems(bundle, bundle.embeddedDocuments) },
                        onRunAiAnalysis = { model -> onRunAiAnalysis(bundle, model) },
                        onDownloadExtractedLinks = onDownloadExtractedLinks,
                        onOpenModelsStudio = onOpenModelsStudio
                    )
                }
                DocumentCaptureUiState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun CaptureHubReadyContent(
    bundle: DocumentCaptureBundle,
    analysisState: ModelAnalysisUiState,
    aiModels: List<CustomModelEntity>,
    canPrintWebView: Boolean,
    onPrintWebView: () -> Unit,
    onIsolateArticle: () -> Unit,
    onOpenGalleryStudio: () -> Unit,
    onDownloadDocument: (GalleryItem) -> Unit,
    onDownloadAllDocuments: () -> Unit,
    onRunAiAnalysis: (CustomModelEntity?) -> Unit,
    onDownloadExtractedLinks: (List<String>) -> Unit,
    onOpenModelsStudio: () -> Unit
) {
    val enabledAi = remember(aiModels) {
        aiModels.filter { it.isEnabled && it.role == ModelRole.AI_ASSISTANT }
    }
    var selectedAiId by remember(enabledAi) {
        mutableStateOf(
            (enabledAi.firstOrNull { it.isDefault } ?: enabledAi.firstOrNull())?.id ?: -1L
        )
    }

    // Page Summary Banner
    OneUiSurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = VeloxColors.LuminousBorder
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = bundle.pageTitle.ifBlank { bundle.pageUrl },
                style = MaterialTheme.typography.titleMedium,
                color = VeloxColors.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = bundle.pageUrl,
                style = MaterialTheme.typography.labelSmall,
                color = VeloxColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (bundle.detectedViewerType.isNotBlank()) {
                    item {
                        CaptureStatPill(
                            text = bundle.detectedViewerType,
                            accent = VeloxColors.VioletAccent,
                            bg = VeloxColors.VioletContainer
                        )
                    }
                }
                item {
                    CaptureStatPill(
                        text = "${bundle.embeddedDocuments.size} Docs",
                        accent = VeloxColors.SkyGlow,
                        bg = Color(0xFF092032)
                    )
                }
                item {
                    CaptureStatPill(
                        text = "${bundle.viewerPages.size} Viewer Pages",
                        accent = VeloxColors.EmeraldSuccess,
                        bg = VeloxColors.EmeraldContainer
                    )
                }
                item {
                    CaptureStatPill(
                        text = "${bundle.items.size} Gallery Media",
                        accent = VeloxColors.CyanPrimary,
                        bg = VeloxColors.CyanContainer
                    )
                }
            }
        }
    }

    // Primary Capture Pipelines (Pre-Download User Choice)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (canPrintWebView) {
            CaptureActionCard(
                icon = Icons.Outlined.Print,
                accent = VeloxColors.CyanPrimary,
                title = "Print / Save Exact Vector PDF",
                subtitle = "Android PrintDocumentAdapter — captures rendered web viewers, Word/Office previews & full CSS layout at 300 DPI",
                tag = "capture_print_vector_pdf",
                onClick = onPrintWebView
            )
        }

        CaptureActionCard(
            icon = Icons.AutoMirrored.Outlined.Article,
            accent = VeloxColors.EmeraldSuccess,
            title = "Clean Article Studio → PDF / HTML / MD",
            subtitle = "Readability + Jsoup DOM isolation — strip clutter, pick font, theme & images before saving",
            tag = "capture_article_studio",
            onClick = onIsolateArticle
        )

        if (bundle.totalCount > 0) {
            CaptureActionCard(
                icon = Icons.Outlined.Collections,
                accent = VeloxColors.VioletAccent,
                title = "Gallery-DL & Viewer Pages Studio (${bundle.totalCount})",
                subtitle = "Visual preview grid • Pick high-res images/pages • Batch max-speed download OR compile with Apache PDFBox",
                tag = "capture_open_gallery_studio",
                onClick = onOpenGalleryStudio
            )
        }
    }

    // Direct Embedded Documents List (PDF, Word, Excel, PowerPoint, EPUB)
    if (bundle.embeddedDocuments.isNotEmpty()) {
        OneUiSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Detected Direct Documents (${bundle.embeddedDocuments.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = VeloxColors.SkyGlow
                    )
                    if (bundle.embeddedDocuments.size > 1) {
                        Text(
                            text = "Download All",
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onDownloadAllDocuments)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("capture_download_all_docs")
                        )
                    }
                }

                bundle.embeddedDocuments.take(8).forEach { docItem ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(VeloxColors.ObsidianElevated)
                            .border(0.75.dp, VeloxColors.HairlineBorder, RoundedCornerShape(14.dp))
                            .clickable { onDownloadDocument(docItem) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Description,
                            contentDescription = "Document",
                            tint = VeloxColors.SkyGlow,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = docItem.fileName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = VeloxColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${docItem.sourceTag} • ${docItem.url.substringAfter("://").substringBefore('/')}",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = "Download document",
                            tint = VeloxColors.CyanPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }

    // Multi-Source AI Model Analysis Panel
    OneUiSurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = VeloxColors.VioletAccent.copy(alpha = 0.35f)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = VeloxColors.VioletAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "AI Model Page Analyst",
                        style = MaterialTheme.typography.titleSmall,
                        color = VeloxColors.TextPrimary
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenModelsStudio)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("capture_open_models_studio"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = "Manage Models",
                        tint = VeloxColors.CyanPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Models",
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.CyanPrimary
                    )
                }
            }

            if (enabledAi.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(enabledAi, key = { it.id }) { model ->
                        val selected = model.id == selectedAiId
                        FilterChip(
                            selected = selected,
                            onClick = { selectedAiId = model.id },
                            label = { Text(model.name, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VeloxColors.VioletContainer,
                                selectedLabelColor = VeloxColors.VioletAccent,
                                containerColor = VeloxColors.ObsidianElevated,
                                labelColor = VeloxColors.TextSecondary
                            )
                        )
                    }
                }
            }

            when (analysisState) {
                is ModelAnalysisUiState.Analyzing -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = VeloxColors.VioletAccent,
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Running ${analysisState.modelName}…",
                            style = MaterialTheme.typography.bodySmall,
                            color = VeloxColors.TextSecondary
                        )
                    }
                }
                is ModelAnalysisUiState.Ready -> {
                    val res = analysisState.result
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(VeloxColors.ObsidianElevated)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${res.modelName} • ${res.sourceLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VeloxColors.VioletAccent
                        )
                        if (res.suggestedFileName.isNotBlank()) {
                            Text(
                                text = "Suggested Name: ${res.suggestedFileName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.CyanPrimary
                            )
                        }
                        if (res.summary.isNotBlank()) {
                            Text(
                                text = res.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.TextPrimary
                            )
                        }
                        if (res.recommendedAction.isNotBlank()) {
                            Text(
                                text = "Tip: ${res.recommendedAction}",
                                style = MaterialTheme.typography.bodySmall,
                                color = VeloxColors.EmeraldSuccess
                            )
                        }
                        if (res.extractedLinks.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { onDownloadExtractedLinks(res.extractedLinks) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.5f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = VeloxColors.CyanPrimary)
                            ) {
                                Text("Queue ${res.extractedLinks.size} AI-Extracted Links")
                            }
                        }
                    }
                }
                is ModelAnalysisUiState.Error -> {
                    Text(
                        text = analysisState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.CoralError
                    )
                }
                ModelAnalysisUiState.Idle -> Unit
            }

            Button(
                onClick = {
                    val chosen = enabledAi.firstOrNull { it.id == selectedAiId }
                    onRunAiAnalysis(chosen)
                },
                enabled = analysisState !is ModelAnalysisUiState.Analyzing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("capture_run_ai_analysis"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.VioletContainer,
                    contentColor = VeloxColors.VioletAccent
                ),
                border = BorderStroke(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.45f))
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Analyze Page & Suggest Best Download", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CaptureActionCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    OneUiSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        borderColor = accent.copy(alpha = 0.34f),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = VeloxColors.TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = VeloxColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun CaptureStatPill(text: String, accent: Color, bg: Color) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = bg,
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.35f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
