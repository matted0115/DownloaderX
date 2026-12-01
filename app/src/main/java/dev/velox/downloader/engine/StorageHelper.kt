package dev.velox.downloader.engine

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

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
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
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

    fun clearOrphanedTempFiles(activePartPaths: Set<String>): Int {
        val dir = getDownloadsDirectory()
        var deletedCount = 0
        dir.listFiles()?.forEach { file ->
            if ((file.name.endsWith(".veloxpart") || file.name.startsWith(".hls_") || file.name.startsWith(".dash_")) &&
                file.absolutePath !in activePartPaths
            ) {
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

    fun exportToMediaStoreDownloads(sourceFile: File, displayName: String, mimeType: String): String? {
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DownloaderX")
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
}
