package dev.velox.downloader.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.engine.StorageHelper
import java.io.File
import java.util.Locale

enum class OpenFileOutcome {
    OPENED,
    NO_APP_FOUND,
    FILE_MISSING
}

enum class InAppPreviewKind {
    PDF,
    VIDEO,
    AUDIO,
    IMAGE,
    TEXT
}

object FormatUtils {

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0.0 KB/s"
        val kb = bytesPerSec / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB/s", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB/s", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB/s", gb)
    }

    fun formatSpeedLimit(limitKbps: Long): String {
        if (limitKbps <= 0L) return "Unlimited"
        return if (limitKbps >= 1024L) {
            val mb = limitKbps / 1024.0
            if (mb == mb.toLong().toDouble()) "${mb.toLong()} MB/s"
            else String.format(Locale.US, "%.1f MB/s", mb)
        } else {
            "$limitKbps KB/s"
        }
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L) return "--"
        if (seconds < 60L) return "${seconds}s"
        val mins = seconds / 60L
        val remSec = seconds % 60L
        if (mins < 60L) return "${mins}m ${remSec}s"
        val hours = mins / 60L
        val remMin = mins % 60L
        return "${hours}h ${remMin}m"
    }

    fun formatPercent(downloaded: Long, total: Long): String {
        if (total <= 0L) return "--"
        val pct = ((downloaded.toDouble() / total.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        return String.format(Locale.US, "%.1f%%", pct)
    }

    fun formatDuration(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0L)
        val hrs = total / 3600L
        val mins = (total % 3600L) / 60L
        val secs = total % 60L
        return if (hrs > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatBitrate(bps: Long): String {
        if (bps <= 0L) return ""
        val kbps = bps / 1000.0
        return if (kbps >= 1000.0) {
            String.format(Locale.US, "%.1f Mbps", kbps / 1000.0)
        } else {
            String.format(Locale.US, "%.0f kbps", kbps)
        }
    }

    fun hostFromUrl(url: String): String {
        return url.substringAfter("://", url)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore(':')
    }

    fun buildExportText(tasks: List<DownloadTaskEntity>): String {
        val sb = StringBuilder()
        sb.appendLine("Name\tURL\tSize (bytes)")
        for (task in tasks) {
            val cleanName = task.fileName.replace("\t", " ").replace("\n", " ")
            val sizeStr = if (task.totalBytes >= 0L) task.totalBytes.toString() else ""
            sb.append(cleanName).append('\t').append(task.url).append('\t').appendLine(sizeStr)
        }
        return sb.toString()
    }

    fun readTextFromUri(context: Context, uri: Uri, maxBytes: Int = 5 * 1024 * 1024): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readNBytes(maxBytes)
                String(bytes, Charsets.UTF_8)
            }
        }.getOrNull()
    }

    fun resolveFileNameFromUri(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty()
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun readClipboardText(context: Context): String? {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()?.trim()
    }

    fun detectPreviewKind(task: DownloadTaskEntity): InAppPreviewKind? {
        val ext = task.fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = resolveMimeType(task)
        return when {
            ext == "pdf" || mime == "application/pdf" -> InAppPreviewKind.PDF
            ext in setOf("mp4", "m4v", "webm", "mkv", "mov", "3gp", "ts") || mime.startsWith("video/") -> InAppPreviewKind.VIDEO
            ext in setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav") || mime.startsWith("audio/") -> InAppPreviewKind.AUDIO
            ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "avif") || mime.startsWith("image/") -> InAppPreviewKind.IMAGE
            ext in setOf("txt", "md", "html", "htm", "json", "csv", "xml", "log", "yaml", "yml", "ini", "srt", "vtt") || mime.startsWith("text/") -> InAppPreviewKind.TEXT
            else -> null
        }
    }

    /**
     * Opens a completed download reliably on Android 15 / One UI 7:
     * - Resolves valid FileProvider URI or falls back cleanly to MediaStore URI
     * - Attaches ClipData + FLAG_GRANT_READ_URI_PERMISSION so target apps always receive read access
     * - Tries specific MIME -> category wildcard MIME -> universal fallback so no file ever fails silently
     */
    fun openDownloadedFile(context: Context, task: DownloadTaskEntity): OpenFileOutcome {
        val uri = resolveShareableUri(context, task) ?: return OpenFileOutcome.FILE_MISSING
        val primaryMime = resolveMimeType(task)
        val mimeCandidates = buildList {
            add(primaryMime)
            val prefix = primaryMime.substringBefore('/')
            if (prefix in setOf("video", "audio", "image", "text") && primaryMime != "$prefix/*") {
                add("$prefix/*")
            }
            if (primaryMime != "*/*") add("*/*")
        }.distinct()

        val isNonActivity = findActivity(context) == null
        for (mime in mimeCandidates) {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                clipData = ClipData.newRawUri(task.fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (isNonActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // Prefer direct ACTION_VIEW launch (honors default app or opens system resolver sheet directly)
            val launchedDirectly = runCatching {
                context.startActivity(viewIntent)
                true
            }.getOrDefault(false)
            if (launchedDirectly) return OpenFileOutcome.OPENED

            // Fallback via explicit chooser with propagated grant flags
            val chooser = Intent.createChooser(viewIntent, "Open ${task.fileName}").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (isNonActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launchedChooser = runCatching {
                context.startActivity(chooser)
                true
            }.getOrDefault(false)
            if (launchedChooser) return OpenFileOutcome.OPENED
        }
        return OpenFileOutcome.NO_APP_FOUND
    }

    fun shareDownloadedFile(context: Context, task: DownloadTaskEntity): Boolean {
        val uri = resolveShareableUri(context, task) ?: return false
        val mime = resolveMimeType(task)
        val isNonActivity = findActivity(context) == null
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, task.fileName)
            clipData = ClipData.newRawUri(task.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share ${task.fileName}").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (isNonActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun shareExportedLinks(context: Context, tasks: List<DownloadTaskEntity>): Boolean {
        if (tasks.isEmpty()) return false
        val exportText = buildExportText(tasks)
        val isNonActivity = findActivity(context) == null
        return runCatching {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "downloaderx_links_${System.currentTimeMillis()}.txt")
            file.writeText(exportText, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, exportText)
                putExtra(Intent.EXTRA_SUBJECT, "DownloaderX Links (${tasks.size})")
                clipData = ClipData.newRawUri(file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Export Download Links").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (isNonActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun resolveShareableUri(context: Context, task: DownloadTaskEntity): Uri? {
        if (task.savePath.isNotBlank()) {
            val localFile = File(task.savePath)
            if (localFile.exists() && localFile.isFile) {
                val fpUri = runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
                }.getOrNull()
                if (fpUri != null) return fpUri
            }
        }
        if (task.mediaStoreUri.isNotBlank()) {
            val msUri = runCatching { Uri.parse(task.mediaStoreUri) }.getOrNull()
            if (msUri != null && isUriReadable(context, msUri)) {
                return msUri
            }
        }
        return null
    }

    private fun isUriReadable(context: Context, uri: Uri): Boolean {
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    private fun findActivity(context: Context): Activity? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    fun resolveMimeType(task: DownloadTaskEntity): String {
        val ext = task.fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val extMime = StorageHelper.knownMimeByExtension(ext)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)

        val cleaned = task.mimeType.substringBefore(';').trim().lowercase(Locale.US)
        val isGeneric = cleaned.isBlank() ||
            cleaned == "application/octet-stream" ||
            cleaned == "binary/octet-stream" ||
            cleaned == "application/force-download" ||
            cleaned == "application/x-download" ||
            cleaned == "application/download" ||
            cleaned == "application/unknown" ||
            cleaned == "*/*"

        return when {
            !extMime.isNullOrBlank() -> extMime
            !isGeneric -> cleaned
            else -> "*/*"
        }
    }
}
