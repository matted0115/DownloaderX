package dev.velox.downloader.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebStorage
import androidx.compose.runtime.Immutable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32

@Immutable
data class StorageBreakdown(
    val appDownloadsBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val browserDataBytes: Long = 0L,
    val databaseBytes: Long = 0L,
    val availableDeviceBytes: Long = -1L
) {
    val totalAppFootprintBytes: Long
        get() = appDownloadsBytes + cacheBytes + browserDataBytes + databaseBytes
}

data class StorageCleanupReport(
    val reclaimedBytes: Long,
    val deletedFilesCount: Int,
    val deduplicatedTasksCount: Int
)

class StorageHelper(private val context: Context) {

    fun getDownloadsDirectory(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        if (!base.exists()) base.mkdirs()
        return base
    }

    private fun getLegacyInternalDownloadsDirectory(): File = File(context.filesDir, "downloads")

    fun partFileFor(savePath: String): File = File("$savePath.veloxpart")

    fun streamCacheDirsForTask(taskId: Long): List<File> {
        val dir = getDownloadsDirectory()
        return listOf(
            File(dir, ".hls_task_$taskId"),
            File(dir, ".dash_task_$taskId")
        )
    }

    fun deleteStreamCachesForTask(taskId: Long) {
        streamCacheDirsForTask(taskId).forEach { cacheDir ->
            if (cacheDir.exists()) runCatching { cacheDir.deleteRecursively() }
        }
    }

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
        val primaryPrefix = getDownloadsDirectory().canonicalPath + File.separator
        val legacyDir = getLegacyInternalDownloadsDirectory()
        val legacyPrefix = runCatching { legacyDir.canonicalPath + File.separator }.getOrNull()
        return runCatching {
            val canon = file.canonicalPath
            canon.startsWith(primaryPrefix) || (legacyPrefix != null && canon.startsWith(legacyPrefix))
        }.getOrDefault(false)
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
        val primary = calculateDirSize(getDownloadsDirectory())
        val legacyDir = getLegacyInternalDownloadsDirectory()
        val legacy = if (legacyDir.exists() && legacyDir.canonicalPath != getDownloadsDirectory().canonicalPath) {
            calculateDirSize(legacyDir)
        } else 0L
        return primary + legacy
    }

    fun inspectStorageBreakdown(): StorageBreakdown {
        val appDownloads = calculateLocalStorageBytes()
        val cachePrimary = calculateDirSize(context.cacheDir)
        val cacheExt = context.externalCacheDir?.let { calculateDirSize(it) } ?: 0L
        val appWebViewDir = File(context.dataDir, "app_webview")
        val browserData = if (appWebViewDir.exists()) calculateDirSize(appWebViewDir) else 0L
        val dbDir = File(context.dataDir, "databases")
        val dbBytes = if (dbDir.exists()) calculateDirSize(dbDir) else 0L
        return StorageBreakdown(
            appDownloadsBytes = appDownloads,
            cacheBytes = cachePrimary + cacheExt,
            browserDataBytes = browserData,
            databaseBytes = dbBytes,
            availableDeviceBytes = calculateAvailableStorageBytes()
        )
    }

    private fun calculateDirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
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
        return available > requiredBytes + (64L * 1024L * 1024L)
    }

    fun isMediaStoreUriReadable(mediaStoreUri: String): Boolean {
        if (mediaStoreUri.isBlank()) return false
        return runCatching {
            val uri = Uri.parse(mediaStoreUri)
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length != 0L
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * Provides a readable local File for FFmpeg or ZipFile operations.
     * If the file is stored solely in public MediaStore (zero-duplication mode), stages it briefly
     * in cacheDir and unconditionally deletes the temporary copy in `finally`.
     */
    suspend fun <T> withReadableLocalFile(
        savePath: String,
        mediaStoreUri: String,
        fileName: String,
        block: suspend (File) -> T
    ): T {
        if (savePath.isNotBlank()) {
            val localFile = File(savePath)
            if (localFile.exists() && localFile.isFile && isInsideDownloadsDir(localFile)) {
                return block(localFile)
            }
        }
        require(mediaStoreUri.isNotBlank()) { "Downloaded file is missing from storage" }
        val ext = fileName.substringAfterLast('.', "bin")
            .replace(Regex("[^A-Za-z0-9]"), "")
            .take(8)
            .ifBlank { "bin" }
        val staged = File.createTempFile("velox_tmp_", ".$ext", context.cacheDir)
        try {
            val uri = Uri.parse(mediaStoreUri)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(staged).use { output ->
                    input.copyTo(output, bufferSize = 256 * 1024)
                }
            } ?: error("Unable to open downloaded file from public Downloads")
            require(staged.exists() && staged.length() > 0L) { "Downloaded file is empty or deleted" }
            return block(staged)
        } finally {
            runCatching { staged.delete() }
        }
    }

    /**
     * Deletes orphaned files, temp folders, and unreferenced private downloads in app storage.
     * Returns Pair(deletedFileCount, reclaimedBytes).
     */
    fun purgeOrphanedPrivateFiles(
        retainedCanonicalPaths: Set<String>,
        activePartCanonicalPaths: Set<String>,
        hasActiveDownloads: Boolean,
        retainedStreamCacheCanonicalPaths: Set<String> = emptySet()
    ): Pair<Int, Long> {
        var deletedCount = 0
        var reclaimedBytes = 0L

        val dirsToClean = buildList {
            add(getDownloadsDirectory())
            val legacy = getLegacyInternalDownloadsDirectory()
            if (legacy.exists() && runCatching { legacy.canonicalPath != getDownloadsDirectory().canonicalPath }.getOrDefault(false)) {
                add(legacy)
            }
        }

        for (dir in dirsToClean) {
            dir.listFiles()?.forEach { file ->
                val canon = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                val isPart = file.name.endsWith(".veloxpart")
                val isResumableStreamCache = file.name.startsWith(".hls_task_") || file.name.startsWith(".dash_task_")
                val isStreamTmp = file.name.startsWith(".hls_") ||
                    file.name.startsWith(".dash_") ||
                    file.name.startsWith(".audio_") ||
                    file.name.startsWith(".velox_")

                val shouldDelete = when {
                    isPart -> canon !in activePartCanonicalPaths
                    isResumableStreamCache -> canon !in retainedStreamCacheCanonicalPaths
                    isStreamTmp -> !hasActiveDownloads
                    else -> canon !in retainedCanonicalPaths && canon !in activePartCanonicalPaths
                }

                if (shouldDelete) {
                    val bytes = calculateDirSize(file)
                    val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
                    if (deleted) {
                        deletedCount++
                        reclaimedBytes += bytes
                    }
                }
            }
        }

        return deletedCount to reclaimedBytes
    }

    fun clearOrphanedTempFiles(activePartPaths: Set<String>, hasActiveDownloads: Boolean = false): Int {
        val dir = getDownloadsDirectory()
        var deletedCount = 0
        dir.listFiles()?.forEach { file ->
            val isPart = file.name.endsWith(".veloxpart")
            val isStreamTmp = file.name.startsWith(".hls_") ||
                file.name.startsWith(".dash_") ||
                file.name.startsWith(".audio_") ||
                file.name.startsWith(".velox_")
            val shouldDelete = (isPart && file.absolutePath !in activePartPaths) ||
                (isStreamTmp && !hasActiveDownloads)
            if (shouldDelete) {
                val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
                if (deleted) deletedCount++
            }
        }
        return deletedCount
    }

    /**
     * Aggressively purges Chromium/WebView disk caches, cookies, IndexedDB, LocalStorage,
     * ServiceWorkers, GPU shader cache, and temporary export/blob staging files.
     * Guarantees the built-in browser does NOT accumulate hidden "Data" or "Cache".
     */
    fun purgeWebViewStorageAndCache(clearCookiesAndSiteData: Boolean = true): Pair<Int, Long> {
        var deletedCount = 0
        var reclaimedBytes = 0L

        runCatching {
            WebStorage.getInstance().deleteAllData()
        }
        if (clearCookiesAndSiteData) {
            runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
            }
        }

        val appWebView = File(context.dataDir, "app_webview")
        if (appWebView.exists()) {
            val defaultProfile = File(appWebView, "Default")
            val nestedWebViewProfile = File(appWebView, "WebView/Default")
            val targets = buildList {
                add(File(appWebView, "Cache"))
                add(File(appWebView, "Code Cache"))
                add(File(appWebView, "GPUCache"))
                add(File(appWebView, "ShaderCache"))
                add(File(appWebView, "GrShaderCache"))
                add(File(appWebView, "GraphiteDawnCache"))
                add(File(appWebView, "DawnGraphiteCache"))
                add(File(appWebView, "DawnWebGPUCache"))
                add(File(appWebView, "component_crx_cache"))
                add(File(appWebView, "OptimizationGuide"))
                listOf(defaultProfile, nestedWebViewProfile).forEach { profile ->
                    add(File(profile, "Cache"))
                    add(File(profile, "HTTP Cache"))
                    add(File(profile, "Code Cache"))
                    add(File(profile, "GPUCache"))
                    add(File(profile, "DawnCache"))
                    add(File(profile, "DawnGraphiteCache"))
                    add(File(profile, "DawnWebGPUCache"))
                    add(File(profile, "Service Worker"))
                    add(File(profile, "IndexedDB"))
                    add(File(profile, "Local Storage"))
                    add(File(profile, "Session Storage"))
                    add(File(profile, "File System"))
                    add(File(profile, "blob_storage"))
                    add(File(profile, "WebStorage"))
                    add(File(profile, "shared_proto_db"))
                    add(File(profile, "Shared Dictionary"))
                    add(File(profile, "Site Characteristics Database"))
                    add(File(profile, "QuotaManager"))
                    add(File(profile, "QuotaManager-journal"))
                    add(File(profile, "Visited Links"))
                    add(File(profile, "Web Data"))
                    add(File(profile, "Web Data-journal"))
                    add(File(profile, "History"))
                    add(File(profile, "History-journal"))
                    add(File(profile, "Top Sites"))
                    add(File(profile, "Trust Tokens"))
                    add(File(profile, "Network Persistent State"))
                    if (clearCookiesAndSiteData) {
                        add(File(profile, "Cookies"))
                        add(File(profile, "Cookies-journal"))
                        add(File(profile, "Safe Browsing Cookies"))
                        add(File(profile, "Network"))
                    }
                }
            }
            for (target in targets) {
                if (!target.exists()) continue
                val bytes = calculateDirSize(target)
                val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
                if (deleted) {
                    deletedCount++
                    reclaimedBytes += bytes
                }
            }
        }

        val webViewCacheDirs = listOf(
            File(context.cacheDir, "WebView"),
            File(context.cacheDir, "org.chromium.android_webview")
        )
        for (dir in webViewCacheDirs) {
            if (!dir.exists()) continue
            val bytes = calculateDirSize(dir)
            if (dir.deleteRecursively()) {
                deletedCount++
                reclaimedBytes += bytes
            }
        }

        return deletedCount to reclaimedBytes
    }

    /**
     * Purges all safe app caches (internal cacheDir + externalCacheDir), skipping any file currently locked.
     */
    fun purgeAppCaches(): Pair<Int, Long> {
        var deletedCount = 0
        var reclaimedBytes = 0L

        val cacheRoots = listOfNotNull(context.cacheDir, context.externalCacheDir)
        for (root in cacheRoots) {
            root.listFiles()?.forEach { child ->
                val bytes = calculateDirSize(child)
                val deleted = if (child.isDirectory) child.deleteRecursively() else child.delete()
                if (deleted) {
                    deletedCount++
                    reclaimedBytes += bytes
                }
            }
        }
        return deletedCount to reclaimedBytes
    }

    fun detectChecksumAlgorithm(expectedHex: String): String =
        Companion.detectChecksumAlgorithm(expectedHex)

    fun computeDigest(savePath: String, mediaStoreUri: String, algorithm: String = "SHA-256"): String {
        val buffer = ByteArray(256 * 1024)
        val localFile = if (savePath.isNotBlank()) File(savePath) else null

        val input: InputStream = when {
            localFile != null && localFile.exists() && localFile.isFile -> FileInputStream(localFile)
            mediaStoreUri.isNotBlank() -> context.contentResolver.openInputStream(Uri.parse(mediaStoreUri))
                ?: error("File is no longer accessible on storage")
            else -> error("Downloaded file does not exist")
        }

        if (algorithm.equals("CRC32", ignoreCase = true)) {
            val crc = CRC32()
            input.use { stream ->
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    crc.update(buffer, 0, read)
                }
            }
            return String.format(Locale.US, "%08x", crc.value)
        }

        val digest = MessageDigest.getInstance(algorithm)
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeSha256(savePath: String, mediaStoreUri: String): String =
        computeDigest(savePath, mediaStoreUri, "SHA-256")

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
            FileInputStream(sourceFile).use { input ->
                exportStreamToMediaStoreDownloads(input, displayName, mimeType, subFolder)
            }
        }.getOrNull()
    }

    /**
     * Streams bytes directly into Android MediaStore (Downloads/DownloaderX[/subFolder])
     * without requiring a persistent duplicate file inside private app storage.
     */
    fun exportStreamToMediaStoreDownloads(
        input: InputStream,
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
                    input.copyTo(out, bufferSize = 256 * 1024)
                } ?: error("Cannot open MediaStore output stream")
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

    /**
     * Exports a finished private file to public Downloads/DownloaderX and IMMEDIATELY deletes the
     * private duplicate once MediaStore readability is verified, keeping App "Data" at ~0 bytes.
     * Returns Pair(finalSavePath, mediaStoreUri).
     */
    fun finalizeCompletedFile(
        privateFile: File,
        displayName: String,
        mimeType: String,
        exportToPublicDownloads: Boolean
    ): Pair<String, String> {
        if (!exportToPublicDownloads) {
            return privateFile.absolutePath to ""
        }
        val exportedUri = exportToMediaStoreDownloads(privateFile, displayName, mimeType).orEmpty()
        if (exportedUri.isNotBlank() && isMediaStoreUriReadable(exportedUri)) {
            if (isInsideDownloadsDir(privateFile)) {
                runCatching { privateFile.delete() }
            }
            return "" to exportedUri
        }
        return privateFile.absolutePath to exportedUri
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
        fun detectChecksumAlgorithm(expectedHex: String): String {
            val cleaned = expectedHex.trim().substringAfter(':').replace(" ", "")
            return when (cleaned.length) {
                8 -> "CRC32"
                32 -> "MD5"
                40 -> "SHA-1"
                128 -> "SHA-512"
                else -> "SHA-256"
            }
        }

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
            "jar" -> "application/java-archive"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "gz", "tgz" -> "application/gzip"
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
