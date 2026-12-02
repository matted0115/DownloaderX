package dev.velox.downloader.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

class StorageHelper(private val context: Context) {

    fun getDownloadsDirectory(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun partFileFor(savePath: String): File = File("$savePath.veloxpart")

    fun confinedTargetFile(fileName: String): File {
        val dir = getDownloadsDirectory()
        val safeName = UrlParser.sanitizeFileName(fileName)
        val candidate = File(dir, safeName)
        val basePrefix = dir.canonicalPath + File.separator
        require(candidate.canonicalPath.startsWith(basePrefix)) {
            "Invalid destination filename"
        }
        return candidate
    }

    fun isInsideDownloadsDir(file: File): Boolean {
        val basePrefix = getDownloadsDirectory().canonicalPath + File.separator
        return runCatching { file.canonicalPath.startsWith(basePrefix) }.getOrDefault(false)
    }

    fun resolveUniqueFileName(desired: String): String {
        val dir = getDownloadsDirectory()
        val safe = UrlParser.sanitizeFileName(desired)
        val candidate = File(dir, safe)
        if (!candidate.exists() && !partFileFor(candidate.absolutePath).exists()) return safe

        val dotIdx = safe.lastIndexOf('.')
        val stem = if (dotIdx > 0) safe.substring(0, dotIdx) else safe
        val ext = if (dotIdx > 0) safe.substring(dotIdx) else ""
        var counter = 1
        while (counter < 1000) {
            val next = "${stem}_($counter)$ext"
            val f = File(dir, next)
            if (!f.exists() && !partFileFor(f.absolutePath).exists()) return next
            counter++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    fun calculateLocalStorageBytes(): Long {
        val dir = getDownloadsDirectory()
        return calculateDirSize(dir)
    }

    private fun calculateDirSize(dir: File): Long {
        val children = dir.listFiles() ?: return 0L
        var sum = 0L
        for (child in children) {
            sum += if (child.isDirectory) calculateDirSize(child) else child.length()
        }
        return sum
    }

    fun calculateAvailableStorageBytes(): Long {
        return runCatching {
            val dir = getDownloadsDirectory()
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes
        }.getOrDefault(-1L)
    }

    fun hasSufficientSpace(requiredBytes: Long): Boolean {
        if (requiredBytes <= 0L) return true
        val available = calculateAvailableStorageBytes()
        if (available < 0L) return true
        // Leave at least 64 MB breathing room on device storage
        return available > requiredBytes + (64L * 1024L * 1024L)
    }

    fun clearOrphanedTempFiles(activePartPaths: Set<String>, hasActiveDownloads: Boolean = false): Int {
        val dir = getDownloadsDirectory()
        var deletedCount = 0
        dir.listFiles()?.forEach { file ->
            val isPart = file.name.endsWith(".veloxpart")
            val isStreamTmp = file.name.startsWith(".hls_") || file.name.startsWith(".dash_") || file.name.startsWith(".audio_")
            val shouldDelete = (isPart && file.absolutePath !in activePartPaths) ||
                (isStreamTmp && !hasActiveDownloads)
            if (shouldDelete) {
                val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
                if (deleted) deletedCount++
            }
        }
        return deletedCount
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun resolveCleanMimeType(fileName: String, rawMime: String?): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val extMime = knownMimeByExtension(ext)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        val cleaned = rawMime?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val isGeneric = cleaned.isBlank() ||
            cleaned == "application/octet-stream" ||
            cleaned == "binary/octet-stream" ||
            cleaned == "application/force-download" ||
            cleaned == "application/x-download" ||
            cleaned == "application/download" ||
            cleaned == "application/unknown" ||
            cleaned == "*/*"
        return when {
            !isGeneric -> cleaned
            !extMime.isNullOrBlank() -> extMime
            else -> "application/octet-stream"
        }
    }

    fun exportToMediaStoreDownloads(
        sourceFile: File,
        displayName: String,
        mimeType: String,
        subFolder: String = ""
    ): String? {
        return runCatching {
            val resolver = context.contentResolver
            val cleanMime = resolveCleanMimeType(displayName, mimeType)
            val relPath = if (subFolder.isBlank()) {
                "${Environment.DIRECTORY_DOWNLOADS}/DownloaderX"
            } else {
                "${Environment.DIRECTORY_DOWNLOADS}/DownloaderX/$subFolder"
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, cleanMime)
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, bufferSize = 256 * 1024)
                    }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }.getOrNull()
    }

    fun renameMediaStoreEntry(mediaStoreUri: String, newDisplayName: String) {
        if (mediaStoreUri.isBlank()) return
        runCatching {
            val uri = Uri.parse(mediaStoreUri)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, newDisplayName)
            }
            context.contentResolver.update(uri, values, null, null)
        }
    }

    fun deleteMediaStoreEntry(mediaStoreUri: String) {
        if (mediaStoreUri.isBlank()) return
        runCatching {
            context.contentResolver.delete(Uri.parse(mediaStoreUri), null, null)
        }
    }

    companion object {
        fun knownMimeByExtension(ext: String): String? = when (ext.lowercase(Locale.US)) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts", "m2ts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            "m4a", "aac" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "opus", "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "apk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "gz" -> "application/gzip"
            "tar" -> "application/x-tar"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "svg" -> "image/svg+xml"
            "txt", "log" -> "text/plain"
            "md" -> "text/markdown"
            "html", "htm" -> "text/html"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "xml" -> "application/xml"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> null
        }
    }
}
