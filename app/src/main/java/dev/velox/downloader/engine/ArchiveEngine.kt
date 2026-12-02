package dev.velox.downloader.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipFile

data class ArchiveEntryInfo(
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean
)

data class ArchiveSummary(
    val fileCount: Int = 0,
    val totalUncompressedBytes: Long = 0L,
    val previewEntries: List<ArchiveEntryInfo> = emptyList(),
    val isInspectable: Boolean = false
)

data class ArchiveExtractResult(
    val extractedCount: Int,
    val totalExtractedBytes: Long,
    val outputFolderName: String,
    val firstExtractedFile: File?
)

/**
 * Native Zip-Slip-Protected Archive Inspector & Extractor Engine:
 * - Inspects ZIP / JAR / EPUB / APK archives instantaneously using java.util.zip.ZipFile
 * - Extracts archives cleanly into a dedicated subfolder under Downloads/DownloaderX
 * - Enforces canonical path confinement (immune to Zip-Slip) and a 2 GB extraction cap (zip-bomb protection)
 */
object ArchiveEngine {

    private const val MAX_EXTRACT_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB safety cap
    private const val MAX_EXTRACT_ENTRIES = 2_000

    fun isSupportedZipArchive(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext == "zip" || ext == "jar"
    }

    suspend fun inspectZip(file: File): ArchiveSummary = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return@withContext ArchiveSummary()
        runCatching {
            ZipFile(file).use { zip ->
                var files = 0
                var totalBytes = 0L
                val preview = mutableListOf<ArchiveEntryInfo>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory) {
                        files++
                        val sz = entry.size.coerceAtLeast(0L)
                        totalBytes += sz
                        if (preview.size < 16) {
                            preview.add(ArchiveEntryInfo(entry.name, sz, false))
                        }
                    }
                }
                ArchiveSummary(
                    fileCount = files,
                    totalUncompressedBytes = totalBytes,
                    previewEntries = preview,
                    isInspectable = files > 0
                )
            }
        }.getOrDefault(ArchiveSummary())
    }

    suspend fun extractZip(
        zipFile: File,
        storage: StorageHelper,
        exportToPublicDownloads: Boolean
    ): ArchiveExtractResult = withContext(Dispatchers.IO) {
        require(zipFile.exists() && zipFile.isFile) { "Archive file not found on storage" }
        val baseDir = storage.getDownloadsDirectory()
        val folderBase = UrlParser.sanitizeFileName(zipFile.nameWithoutExtension.ifBlank { "extracted_archive" })
        var targetDir = File(baseDir, folderBase)
        var suffix = 1
        while (targetDir.exists() && suffix < 100) {
            targetDir = File(baseDir, "${folderBase}_$suffix")
            suffix++
        }
        targetDir.mkdirs()

        val canonicalRoot = targetDir.canonicalPath + File.separator
        var extractedFiles = 0
        var extractedBytes = 0L
        var firstFile: File? = null
        val buffer = ByteArray(128 * 1024)

        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val rawName = entry.name.replace('\\', '/').trimStart('/')
                if (rawName.isBlank() || rawName.contains("..")) continue

                val outFile = File(targetDir, rawName)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalRoot)) {
                    throw SecurityException("Blocked unsafe path traversal in archive entry: $rawName")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                    continue
                }

                if (extractedFiles >= MAX_EXTRACT_ENTRIES) break
                outFile.parentFile?.mkdirs()

                zip.getInputStream(entry).use { input ->
                    BufferedOutputStream(FileOutputStream(outFile), 128 * 1024).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            extractedBytes += read
                            if (extractedBytes > MAX_EXTRACT_TOTAL_BYTES) {
                                throw IllegalStateException("Archive exceeds 2 GB extraction safety limit")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }

                extractedFiles++
                if (firstFile == null) firstFile = outFile

                if (exportToPublicDownloads && extractedFiles <= 60) {
                    val mime = storage.resolveCleanMimeType(outFile.name, null)
                    storage.exportToMediaStoreDownloads(
                        sourceFile = outFile,
                        displayName = outFile.name,
                        mimeType = mime,
                        subFolder = targetDir.name
                    )
                }
            }
        }

        require(extractedFiles > 0) { "Archive contained no extractable files" }
        ArchiveExtractResult(
            extractedCount = extractedFiles,
            totalExtractedBytes = extractedBytes,
            outputFolderName = targetDir.name,
            firstExtractedFile = firstFile
        )
    }
}
