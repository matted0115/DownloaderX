package dev.velox.downloader.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.InAppPreviewKind
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Fullscreen Pitch-Black AMOLED Built-In File Previewer:
 * - PDF Reader (Android 15 native PdfRenderer with high-DPI rendering & page controls)
 * - Video Theater (native Android VideoView + MediaController)
 * - Audio Player (native MediaPlayer with seek bar & playback controls)
 * - Image Viewer (pinch-to-zoom & pan with safe subsampling)
 * - Text / Markdown / Code / HTML Viewer
 */
@Composable
fun InAppFileViewerOverlay(
    task: DownloadTaskEntity,
    previewKind: InAppPreviewKind,
    onOpenExternally: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("in_app_viewer_overlay")
    ) {
        // Slim AMOLED Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(VeloxColors.ObsidianSurface)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp).testTag("in_app_viewer_close")
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close viewer", tint = VeloxColors.TextPrimary)
            }
            Spacer(modifier = Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = VeloxColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis
                )
                Text(
                    text = "${previewKind.name} • ${FormatUtils.formatBytes(task.totalBytes.coerceAtLeast(task.downloadedBytes))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = VeloxColors.CyanPrimary
                )
            }
            IconButton(
                onClick = onOpenExternally,
                modifier = Modifier.size(48.dp).testTag("in_app_viewer_external")
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open with another app", tint = VeloxColors.CyanPrimary)
            }
            IconButton(
                onClick = onShare,
                modifier = Modifier.size(48.dp).testTag("in_app_viewer_share")
            ) {
                Icon(Icons.Rounded.Share, contentDescription = "Share file", tint = VeloxColors.TextPrimary)
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VeloxColors.SubtleDivider))

        // Body
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(VeloxColors.PitchBlack),
            contentAlignment = Alignment.Center
        ) {
            when (previewKind) {
                InAppPreviewKind.PDF -> NativePdfPreview(task = task)
                InAppPreviewKind.VIDEO -> NativeVideoPreview(task = task)
                InAppPreviewKind.AUDIO -> NativeAudioPreview(task = task)
                InAppPreviewKind.IMAGE -> NativeImagePreview(task = task)
                InAppPreviewKind.TEXT -> NativeTextPreview(task = task)
            }
        }
    }
}

@Composable
private fun NativePdfPreview(task: DownloadTaskEntity) {
    val context = LocalContext.current
    var pageIndex by remember(task.id) { mutableIntStateOf(0) }
    var pageCount by remember(task.id) { mutableIntStateOf(0) }
    var renderedBitmap by remember(task.id) { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember(task.id) { mutableStateOf<String?>(null) }
    var scale by remember(task.id, pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(task.id, pageIndex) { mutableStateOf(Offset.Zero) }

    // Keep ParcelFileDescriptor + PdfRenderer alive across page flips for instant 120Hz page turns
    val pdfSession = remember(task.id, task.savePath, task.mediaStoreUri) {
        runCatching {
            val pfd = openReadablePfd(context, task) ?: error("PDF file not found on storage")
            val renderer = PdfRenderer(pfd)
            Triple(pfd, renderer, Any())
        }
    }

    DisposableEffect(task.id) {
        onDispose {
            renderedBitmap = null
            pdfSession.getOrNull()?.let { (pfd, renderer, lock) ->
                synchronized(lock) {
                    runCatching { renderer.close() }
                    runCatching { pfd.close() }
                }
            }
        }
    }

    LaunchedEffect(task.id, pageIndex) {
        errorMsg = null
        val session = pdfSession.getOrElse { err ->
            errorMsg = err.message ?: "Unable to open PDF"
            return@LaunchedEffect
        }
        val (_, renderer, lock) = session
        val result = withContext(Dispatchers.IO) {
            runCatching {
                synchronized(lock) {
                    val count = renderer.pageCount
                    if (count <= 0) error("PDF has no pages")
                    val safeIdx = pageIndex.coerceIn(0, count - 1)
                    renderer.openPage(safeIdx).use { page ->
                        val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                        var targetW = (page.width * 2).coerceIn(720, 1920)
                        var targetH = (aspect * targetW).toInt().coerceIn(720, 2800)
                        val maxPixels = 1920L * 2560L
                        if (targetW.toLong() * targetH.toLong() > maxPixels) {
                            val factor = kotlin.math.sqrt(maxPixels.toDouble() / (targetW.toDouble() * targetH.toDouble()))
                            targetW = (targetW * factor).toInt().coerceAtLeast(512)
                            targetH = (targetH * factor).toInt().coerceAtLeast(512)
                        }
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        count to bmp
                    }
                }
            }
        }
        result.onSuccess { (count, bmp) ->
            pageCount = count
            // Never call old.recycle() manually while Compose/HWUI RenderThread may still draw the previous frame
            renderedBitmap = bmp
        }.onFailure { err ->
            errorMsg = err.message ?: "Unable to render PDF"
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(pageIndex) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.25f
                            }
                        }
                    )
                }
                .pointerInput(pageIndex) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = nextScale
                        offset = if (nextScale > 1f) offset + pan else Offset.Zero
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            when {
                errorMsg != null -> Text(errorMsg!!, color = VeloxColors.CoralError, style = MaterialTheme.typography.bodyMedium)
                renderedBitmap != null -> Image(
                    bitmap = renderedBitmap!!.asImageBitmap(),
                    contentDescription = "PDF page ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y
                        )
                )
                else -> CircularProgressIndicator(color = VeloxColors.CyanPrimary)
            }
        }

        if (pageCount > 1) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VeloxColors.ObsidianSurface)
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                if (pageCount >= 4) {
                    Slider(
                        value = pageIndex.toFloat(),
                        onValueChange = { pageIndex = it.toInt().coerceIn(0, pageCount - 1) },
                        valueRange = 0f..(pageCount - 1).toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = VeloxColors.CyanPrimary,
                            activeTrackColor = VeloxColors.CyanPrimary,
                            inactiveTrackColor = VeloxColors.ObsidianElevated
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { if (pageIndex > 0) pageIndex-- },
                        enabled = pageIndex > 0,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Previous page",
                            tint = if (pageIndex > 0) VeloxColors.TextPrimary else VeloxColors.TextTertiary
                        )
                    }
                    Text(
                        text = "Page ${pageIndex + 1} of $pageCount",
                        style = MaterialTheme.typography.labelLarge,
                        color = VeloxColors.TextPrimary
                    )
                    IconButton(
                        onClick = { if (pageIndex < pageCount - 1) pageIndex++ },
                        enabled = pageIndex < pageCount - 1,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Next page",
                            tint = if (pageIndex < pageCount - 1) VeloxColors.TextPrimary else VeloxColors.TextTertiary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NativeVideoPreview(task: DownloadTaskEntity) {
    val context = LocalContext.current
    val mediaUri = remember(task.id, task.savePath, task.mediaStoreUri) {
        val localFile = File(task.savePath)
        if (localFile.exists()) Uri.fromFile(localFile)
        else task.mediaStoreUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }

    if (mediaUri == null) {
        Text("Video file not found on storage", color = VeloxColors.CoralError)
        return
    }

    var playbackError by remember { mutableStateOf<String?>(null) }

    if (playbackError != null) {
        Text(playbackError!!, color = VeloxColors.CoralError, style = MaterialTheme.typography.bodyMedium)
        return
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val container = FrameLayout(ctx).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val vv = VideoView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
                val controller = MediaController(ctx)
                controller.setAnchorView(this)
                setMediaController(controller)
                setVideoURI(mediaUri)
                setOnPreparedListener { mp ->
                    mp.isLooping = false
                    start()
                }
                setOnErrorListener { _, _, _ ->
                    playbackError = "Tap the external open icon above to play this codec with your preferred video player"
                    true
                }
            }
            container.addView(vv)
            container
        },
        onRelease = { container ->
            val vv = container.getChildAt(0) as? VideoView
            runCatching { vv?.stopPlayback() }
        }
    )
}

@Composable
private fun NativeAudioPreview(task: DownloadTaskEntity) {
    val context = LocalContext.current
    var isPrepared by remember(task.id) { mutableStateOf(false) }
    var isPlaying by remember(task.id) { mutableStateOf(false) }
    var durationMs by remember(task.id) { mutableIntStateOf(1) }
    var positionMs by remember(task.id) { mutableIntStateOf(0) }
    var errorMsg by remember(task.id) { mutableStateOf<String?>(null) }

    val player = remember(task.id) { MediaPlayer() }

    DisposableEffect(task.id) {
        var released = false
        runCatching {
            val localFile = File(task.savePath)
            if (localFile.exists()) {
                player.setDataSource(localFile.absolutePath)
            } else if (task.mediaStoreUri.isNotBlank()) {
                player.setDataSource(context, Uri.parse(task.mediaStoreUri))
            } else {
                error("Audio file not found")
            }
            player.setOnPreparedListener { mp ->
                if (released) return@setOnPreparedListener
                isPrepared = true
                durationMs = mp.duration.coerceAtLeast(1)
                mp.start()
                isPlaying = true
            }
            player.setOnCompletionListener {
                if (!released) {
                    isPlaying = false
                    positionMs = durationMs
                }
            }
            player.setOnErrorListener { _, _, _ ->
                if (!released) {
                    isPlaying = false
                    errorMsg = "Tap the external open icon above to play this audio codec"
                }
                true
            }
            player.prepareAsync()
        }.onFailure { err ->
            errorMsg = err.message ?: "Unable to play audio"
        }
        onDispose {
            released = true
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
    }

    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            positionMs = runCatching { player.currentPosition }.getOrDefault(positionMs)
            delay(250L)
        }
    }

    if (errorMsg != null) {
        Text(errorMsg!!, color = VeloxColors.CoralError, modifier = Modifier.padding(24.dp))
        return
    }

    if (!isPrepared) {
        CircularProgressIndicator(color = VeloxColors.CyanPrimary)
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Box(
            modifier = Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(VeloxColors.ObsidianCard)
                .border(1.5.dp, VeloxColors.CyanPrimary.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(48.dp))
        }
        Text(
            text = task.fileName,
            style = MaterialTheme.typography.titleMedium,
            color = VeloxColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Slider(
            value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat()),
            onValueChange = { pos ->
                positionMs = pos.toInt()
                runCatching { player.seekTo(positionMs) }
            },
            valueRange = 0f..durationMs.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = VeloxColors.CyanPrimary,
                activeTrackColor = VeloxColors.CyanPrimary,
                inactiveTrackColor = VeloxColors.ObsidianElevated
            )
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(FormatUtils.formatEta(positionMs / 1000L), style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary)
            Text(FormatUtils.formatEta(durationMs / 1000L), style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary)
        }
        IconButton(
            onClick = {
                runCatching {
                    if (player.isPlaying) {
                        player.pause()
                        isPlaying = false
                    } else {
                        player.start()
                        isPlaying = true
                    }
                }
            },
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(VeloxColors.CyanPrimary)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "Pause audio" else "Play audio",
                tint = VeloxColors.PitchBlack,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

@Composable
private fun NativeImagePreview(task: DownloadTaskEntity) {
    val context = LocalContext.current
    var bitmap by remember(task.id) { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember(task.id) { mutableStateOf<String?>(null) }
    var scale by remember(task.id) { mutableFloatStateOf(1f) }
    var offset by remember(task.id) { mutableStateOf(Offset.Zero) }

    DisposableEffect(task.id) {
        onDispose {
            bitmap = null
        }
    }

    LaunchedEffect(task.id) {
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val pfd = openReadablePfd(context, task) ?: error("Image file not found")
                pfd.use { fd ->
                    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFileDescriptor(fd.fileDescriptor, null, boundsOpts)
                    var sample = 1
                    val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
                    while (maxDim / sample > 2560) sample *= 2
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeFileDescriptor(fd.fileDescriptor, null, decodeOpts)
                        ?: error("Unsupported image format")
                }
            }
        }
        res.onSuccess { bmp ->
            bitmap = bmp
        }.onFailure { errorMsg = it.message ?: "Unable to decode image" }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(task.id) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            }
            .pointerInput(task.id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = nextScale
                    offset = if (nextScale > 1f) offset + pan else Offset.Zero
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when {
            errorMsg != null -> Text(errorMsg!!, color = VeloxColors.CoralError)
            bitmap != null -> Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = task.fileName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
            else -> CircularProgressIndicator(color = VeloxColors.CyanPrimary)
        }
    }
}

@Composable
private fun NativeTextPreview(task: DownloadTaskEntity) {
    val context = LocalContext.current
    var textContent by remember(task.id) { mutableStateOf<String?>(null) }
    var errorMsg by remember(task.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(task.id) {
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val localFile = File(task.savePath)
                val bytes = if (localFile.exists()) {
                    localFile.inputStream().use { it.readNBytes(512 * 1024) }
                } else if (task.mediaStoreUri.isNotBlank()) {
                    context.contentResolver.openInputStream(Uri.parse(task.mediaStoreUri))?.use { it.readNBytes(512 * 1024) }
                        ?: error("Unable to read file")
                } else {
                    error("File not found on storage")
                }
                String(bytes, Charsets.UTF_8)
            }
        }
        res.onSuccess { textContent = it }.onFailure { errorMsg = it.message ?: "Unable to read text file" }
    }

    when {
        errorMsg != null -> Text(errorMsg!!, color = VeloxColors.CoralError, modifier = Modifier.padding(20.dp))
        textContent != null -> Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text(
                text = textContent!!,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = VeloxColors.TextPrimary
            )
        }
        else -> CircularProgressIndicator(color = VeloxColors.CyanPrimary)
    }
}

private fun openReadablePfd(context: android.content.Context, task: DownloadTaskEntity): ParcelFileDescriptor? {
    if (task.savePath.isNotBlank()) {
        val f = File(task.savePath)
        if (f.exists() && f.isFile) {
            val pfd = runCatching { ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
            if (pfd != null) return pfd
        }
    }
    if (task.mediaStoreUri.isNotBlank()) {
        return runCatching { context.contentResolver.openFileDescriptor(Uri.parse(task.mediaStoreUri), "r") }.getOrNull()
    }
    return null
}
