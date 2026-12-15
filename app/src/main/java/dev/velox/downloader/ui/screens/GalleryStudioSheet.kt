package dev.velox.downloader.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.RemoveDone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import dev.velox.downloader.data.model.DocumentCaptureBundle
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.GalleryItemKind
import dev.velox.downloader.data.model.PdfCompileOptions
import dev.velox.downloader.data.model.PdfImageQuality
import dev.velox.downloader.data.model.PdfPageSize
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.ui.theme.VeloxColors

private enum class GalleryFilterTab(val label: String) {
    ALL("All"),
    VIEWER_PAGES("Viewer Pages"),
    IMAGES("Images"),
    DOCUMENTS("Documents"),
    VIDEOS("Videos")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryStudioSheet(
    bundle: DocumentCaptureBundle,
    isCompiling: Boolean,
    compileCurrent: Int,
    compileTotal: Int,
    defaultFileName: String = "",
    onCompileToPdf: (List<GalleryItem>, PdfCompileOptions) -> Unit,
    onDownloadSelected: (List<GalleryItem>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val allItems = remember(bundle) {
        buildList {
            addAll(bundle.viewerPages)
            addAll(bundle.embeddedDocuments)
            addAll(bundle.items)
        }
    }

    var activeTab by remember(bundle) {
        mutableStateOf(
            when {
                bundle.viewerPages.isNotEmpty() -> GalleryFilterTab.VIEWER_PAGES
                bundle.items.isNotEmpty() -> GalleryFilterTab.IMAGES
                bundle.embeddedDocuments.isNotEmpty() -> GalleryFilterTab.DOCUMENTS
                else -> GalleryFilterTab.ALL
            }
        )
    }

    val filteredItems = remember(allItems, activeTab) {
        when (activeTab) {
            GalleryFilterTab.ALL -> allItems
            GalleryFilterTab.VIEWER_PAGES -> allItems.filter { it.kind == GalleryItemKind.CANVAS_PAGE }
            GalleryFilterTab.IMAGES -> allItems.filter { it.kind == GalleryItemKind.IMAGE }
            GalleryFilterTab.DOCUMENTS -> allItems.filter { it.kind == GalleryItemKind.DOCUMENT }
            GalleryFilterTab.VIDEOS -> allItems.filter { it.kind == GalleryItemKind.VIDEO }
        }
    }

    var selectedIds by remember(bundle) {
        mutableStateOf(
            (if (bundle.viewerPages.isNotEmpty()) bundle.viewerPages else allItems.take(24))
                .map { it.id }
                .toSet()
        )
    }

    var showPdfOptions by remember { mutableStateOf(bundle.viewerPages.isNotEmpty()) }
    var pdfFileName by remember(bundle, defaultFileName) {
        mutableStateOf(
            UrlParser.sanitizeFileName(
                defaultFileName.ifBlank { bundle.pageTitle.ifBlank { "gallery_document" } }
            ).substringBeforeLast('.')
        )
    }
    var pageSize by remember { mutableStateOf(PdfPageSize.AUTO_FIT) }
    var quality by remember { mutableStateOf(PdfImageQuality.HIGH) }

    val selectedItems = remember(allItems, selectedIds) {
        allItems.filter { it.id in selectedIds }
    }
    val pdfEligibleSelected = remember(selectedItems) {
        selectedItems.filter { it.kind == GalleryItemKind.IMAGE || it.kind == GalleryItemKind.CANVAS_PAGE }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isCompiling) onDismiss() },
        sheetState = sheetState,
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(VeloxColors.CyanContainer)
                            .border(1.dp, VeloxColors.CyanPrimary.copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Collections,
                            contentDescription = "Gallery-DL Studio",
                            tint = VeloxColors.CyanPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Gallery-DL & PDFBox Studio",
                            style = MaterialTheme.typography.titleLarge,
                            color = VeloxColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${allItems.size} items found • ${selectedItems.size} selected",
                            style = MaterialTheme.typography.bodySmall,
                            color = VeloxColors.TextSecondary
                        )
                    }
                }
                IconButton(
                    onClick = { if (!isCompiling) onDismiss() },
                    modifier = Modifier.testTag("gallery_studio_close")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Gallery Studio",
                        tint = VeloxColors.TextSecondary
                    )
                }
            }

            // Filter Pills + Select All/Clear
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(GalleryFilterTab.entries) { tab ->
                        val count = when (tab) {
                            GalleryFilterTab.ALL -> allItems.size
                            GalleryFilterTab.VIEWER_PAGES -> bundle.viewerPages.size
                            GalleryFilterTab.IMAGES -> bundle.items.count { it.kind == GalleryItemKind.IMAGE }
                            GalleryFilterTab.DOCUMENTS -> bundle.embeddedDocuments.size
                            GalleryFilterTab.VIDEOS -> bundle.items.count { it.kind == GalleryItemKind.VIDEO }
                        }
                        if (count > 0 || tab == GalleryFilterTab.ALL) {
                            val selected = activeTab == tab
                            FilterChip(
                                selected = selected,
                                onClick = { activeTab = tab },
                                label = {
                                    Text(
                                        text = "${tab.label} ($count)",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = VeloxColors.CyanContainer,
                                    selectedLabelColor = VeloxColors.CyanPrimary,
                                    containerColor = VeloxColors.ObsidianCard,
                                    labelColor = VeloxColors.TextSecondary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = VeloxColors.HairlineBorder,
                                    selectedBorderColor = VeloxColors.CyanPrimary.copy(alpha = 0.45f)
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))
                val allVisibleSelected = filteredItems.isNotEmpty() && filteredItems.all { it.id in selectedIds }
                IconButton(
                    onClick = {
                        selectedIds = if (allVisibleSelected) {
                            selectedIds - filteredItems.map { it.id }.toSet()
                        } else {
                            selectedIds + filteredItems.map { it.id }.toSet()
                        }
                    },
                    modifier = Modifier.testTag("gallery_select_toggle")
                ) {
                    Icon(
                        imageVector = if (allVisibleSelected) Icons.Rounded.RemoveDone else Icons.Rounded.DoneAll,
                        contentDescription = if (allVisibleSelected) "Deselect visible" else "Select all visible",
                        tint = VeloxColors.CyanPrimary
                    )
                }
            }

            // Preview Grid
            if (filteredItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(VeloxColors.ObsidianCard)
                        .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No items in this category",
                        style = MaterialTheme.typography.bodyMedium,
                        color = VeloxColors.TextSecondary
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(270.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(filteredItems, key = { it.id }) { item ->
                        val isSelected = item.id in selectedIds
                        GalleryPreviewTile(
                            item = item,
                            isSelected = isSelected,
                            referer = bundle.referer,
                            cookieHeader = bundle.cookieHeader,
                            userAgent = bundle.userAgent,
                            onToggle = {
                                selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                            }
                        )
                    }
                }
            }

            // Expandable PDFBox Compiler Configuration
            if (pdfEligibleSelected.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = VeloxColors.ObsidianCard,
                    border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showPdfOptions = !showPdfOptions },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PictureAsPdf,
                                    contentDescription = null,
                                    tint = VeloxColors.VioletAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Apache PDFBox Settings (${pdfEligibleSelected.size} pages)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = VeloxColors.TextPrimary
                                )
                            }
                            Text(
                                text = if (showPdfOptions) "Hide" else "Configure",
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.CyanPrimary
                            )
                        }

                        if (showPdfOptions) {
                            OutlinedTextField(
                                value = pdfFileName,
                                onValueChange = { pdfFileName = it },
                                label = { Text("PDF Filename") },
                                suffix = { Text(".pdf", color = VeloxColors.TextSecondary) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("pdfbox_filename_input"),
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = VeloxColors.CyanPrimary,
                                    unfocusedBorderColor = VeloxColors.HairlineBorder,
                                    focusedTextColor = VeloxColors.TextPrimary,
                                    unfocusedTextColor = VeloxColors.TextPrimary
                                )
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(PdfPageSize.entries) { sizeOption ->
                                    FilterChip(
                                        selected = pageSize == sizeOption,
                                        onClick = { pageSize = sizeOption },
                                        label = { Text(sizeOption.label, style = MaterialTheme.typography.labelSmall) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = VeloxColors.VioletContainer,
                                            selectedLabelColor = VeloxColors.VioletAccent,
                                            containerColor = VeloxColors.ObsidianElevated,
                                            labelColor = VeloxColors.TextSecondary
                                        )
                                    )
                                }
                                items(PdfImageQuality.entries) { qOption ->
                                    FilterChip(
                                        selected = quality == qOption,
                                        onClick = { quality = qOption },
                                        label = { Text(qOption.label, style = MaterialTheme.typography.labelSmall) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = VeloxColors.CyanContainer,
                                            selectedLabelColor = VeloxColors.CyanPrimary,
                                            containerColor = VeloxColors.ObsidianElevated,
                                            labelColor = VeloxColors.TextSecondary
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isCompiling) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Compiling high-res PDF with Apache PDFBox ($compileCurrent / $compileTotal)…",
                        style = MaterialTheme.typography.labelMedium,
                        color = VeloxColors.CyanPrimary
                    )
                    LinearProgressIndicator(
                        progress = {
                            if (compileTotal > 0) (compileCurrent.toFloat() / compileTotal.toFloat()).coerceIn(0f, 1f) else 0f
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(percent = 50)),
                        color = VeloxColors.CyanPrimary,
                        trackColor = VeloxColors.ObsidianElevated
                    )
                }
            }

            // Dual Action Bar: Compile to PDF vs Batch Download
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (pdfEligibleSelected.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            onCompileToPdf(
                                pdfEligibleSelected,
                                PdfCompileOptions(
                                    fileName = pdfFileName.ifBlank { "compiled_document" },
                                    pageSize = pageSize,
                                    quality = quality,
                                    sourceUrl = bundle.pageUrl
                                )
                            )
                        },
                        enabled = !isCompiling,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("gallery_compile_pdf_button"),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = VeloxColors.VioletAccent)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PictureAsPdf,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Build PDF (${pdfEligibleSelected.size})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                Button(
                    onClick = { onDownloadSelected(selectedItems) },
                    enabled = selectedItems.isNotEmpty() && !isCompiling,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("gallery_download_selected_button"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VeloxColors.CyanPrimary,
                        contentColor = VeloxColors.PitchBlack
                    )
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download (${selectedItems.size})", fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun GalleryPreviewTile(
    item: GalleryItem,
    isSelected: Boolean,
    referer: String,
    cookieHeader: String,
    userAgent: String,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    val borderColor = if (isSelected) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder

    Box(
        modifier = Modifier
            .aspectRatio(0.86f)
            .clip(RoundedCornerShape(16.dp))
            .background(VeloxColors.ObsidianCard)
            .border(if (isSelected) 1.5.dp else 0.75.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(onClick = onToggle)
            .testTag("gallery_tile_${item.id}")
    ) {
        when {
            item.dataUri.startsWith("data:", ignoreCase = true) -> {
                val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, key1 = item.dataUri) {
                    value = withContext(Dispatchers.Default) {
                        runCatching {
                            val b64 = item.dataUri.substringAfter(',')
                            val bytes = Base64.decode(b64, Base64.DEFAULT)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            var sample = 1
                            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                            while (maxDim / sample > 360) sample *= 2
                            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
                        }.getOrNull()
                    }
                }
                val loadedBmp = bitmap
                if (loadedBmp != null) {
                    Image(
                        bitmap = loadedBmp,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            item.kind == GalleryItemKind.IMAGE -> {
                val req = remember(item.previewUrl, referer, cookieHeader, userAgent) {
                    ImageRequest.Builder(context)
                        .data(item.previewUrl)
                        .crossfade(true)
                        .apply {
                            if (userAgent.isNotBlank()) addHeader("User-Agent", userAgent)
                            if (referer.isNotBlank()) addHeader("Referer", referer)
                            if (cookieHeader.isNotBlank()) addHeader("Cookie", cookieHeader)
                        }
                        .build()
                }
                AsyncImage(
                    model = req,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = if (item.kind == GalleryItemKind.VIDEO) Icons.Outlined.VideoFile else Icons.Outlined.Description,
                        contentDescription = item.kind.label,
                        tint = if (item.kind == GalleryItemKind.VIDEO) VeloxColors.CyanPrimary else VeloxColors.SkyGlow,
                        modifier = Modifier.size(30.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Top-right selection badge
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(if (isSelected) VeloxColors.CyanPrimary else Color.Black.copy(alpha = 0.65f))
                .border(1.dp, if (isSelected) VeloxColors.CyanPrimary else Color.White.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = VeloxColors.PitchBlack,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        // Bottom resolution / source pill
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                text = item.resolutionBadge,
                style = MaterialTheme.typography.labelSmall,
                color = if (item.upscaledFromThumbnail) VeloxColors.EmeraldSuccess else VeloxColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
