package dev.velox.downloader.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dev.velox.downloader.data.model.DownloadTaskEntity
import java.io.File
import java.util.Locale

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

    fun openDownloadedFile(context: Context, task: DownloadTaskEntity): Boolean {
        val uri = resolveShareableUri(context, task) ?: return false
        val mime = resolveMimeType(task)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "Open ${task.fileName}"))
            true
        }.getOrDefault(false)
    }

    fun shareDownloadedFile(context: Context, task: DownloadTaskEntity): Boolean {
        val uri = resolveShareableUri(context, task) ?: return false
        val mime = resolveMimeType(task)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, task.fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "Share ${task.fileName}"))
            true
        }.getOrDefault(false)
    }

    fun shareExportedLinks(context: Context, tasks: List<DownloadTaskEntity>): Boolean {
        if (tasks.isEmpty()) return false
        val exportText = buildExportText(tasks)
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
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Export Download Links"))
            true
        }.getOrDefault(false)
    }

    private fun resolveShareableUri(context: Context, task: DownloadTaskEntity): Uri? {
        val localFile = File(task.savePath)
        if (localFile.exists()) {
            return runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
            }.getOrNull()
        }
        if (task.mediaStoreUri.isNotBlank()) {
            return runCatching { Uri.parse(task.mediaStoreUri) }.getOrNull()
        }
        return null
    }

    private fun resolveMimeType(task: DownloadTaskEntity): String {
        if (task.mimeType.isNotBlank() && task.mimeType != "application/octet-stream") {
            return task.mimeType
        }
        val ext = task.fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }
}
