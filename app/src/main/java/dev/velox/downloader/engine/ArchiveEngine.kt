package dev.velox.downloader.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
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
    val formatLabel: String = "ZIP",
    val isInspectable: Boolean = false
)

data class ArchiveExtractResult(
    val extractedCount: Int,
    val totalExtractedBytes: Long,
    val outputFolderName: String,
    val exportedToPublic: Boolean
)

/**
 * Native Zero-Duplication Multi-Archive Engine (ZIP, JAR, GZ, TAR.GZ / TGZ):
 * - Inspects ZIP/JAR and TAR.GZ/TGZ/GZ archives safely on IO dispatcher
 * - Streams extracted files directly into public Downloads/DownloaderX/<folder> via MediaStore
 *   when public export is enabled — leaving 0 bytes of duplicate data in private app storage
 * - Enforces canonical Zip-Slip path confinement and a 2 GB extraction cap (zip-bomb protection)
 */
object ArchiveEngine {

    private const val MAX_EXTRACT_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB safety cap
    private const val MAX_EXTRACT_ENTRIES = 2_000

    fun isSupportedArchive(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".zip") ||
            lower.endsWith(".jar") ||
            lower.endsWith(".tar.gz") ||
            lower.endsWith(".tgz") ||
            lower.endsWith(".gz")
    }

    fun isSupportedZipArchive(fileName: String): Boolean = isSupportedArchive(fileName)

    private fun isTarGz(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".tar.gz") || lower.endsWith(".tgz")
    }

    private fun isPlainGz(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".gz") && !lower.endsWith(".tar.gz")
    }

    suspend fun inspectArchive(file: File, displayName: String = file.name): ArchiveSummary = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return@withContext ArchiveSummary()
        when {
            isTarGz(displayName) -> inspectTarGz(file)
            isPlainGz(displayName) -> inspectPlainGz(file, displayName)
            else -> inspectZip(file)
        }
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
                    formatLabel = "ZIP",
                    isInspectable = files > 0
                )
            }
        }.getOrDefault(ArchiveSummary())
    }

    private fun inspectPlainGz(file: File, displayName: String): ArchiveSummary {
        val innerName = displayName.removeSuffix(".gz").removeSuffix(".GZ").ifBlank { "decompressed_file" }
        return ArchiveSummary(
            fileCount = 1,
            totalUncompressedBytes = file.length(),
            previewEntries = listOf(ArchiveEntryInfo(innerName, file.length(), false)),
            formatLabel = "GZIP",
            isInspectable = true
        )
    }

    private fun inspectTarGz(file: File): ArchiveSummary {
        return runCatching {
            var files = 0
            var totalBytes = 0L
            val preview = mutableListOf<ArchiveEntryInfo>()
            GZIPInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { gz ->
                val header = ByteArray(512)
                while (true) {
                    if (!readFully(gz, header)) break
                    if (isAllZeroBlock(header)) break
                    val name = parseTarString(header, 0, 100)
                    val prefix = parseTarString(header, 345, 155)
                    val fullName = if (prefix.isNotBlank()) "$prefix/$name" else name
                    val size = parseTarOctal(header, 124, 12)
                    val typeFlag = header[156].toInt().toChar()
                    val isDir = typeFlag == '5' || fullName.endsWith("/")
                    if (!isDir && fullName.isNotBlank() && (typeFlag == '0' || typeFlag == '\u0000')) {
                        files++
                        totalBytes += size
                        if (preview.size < 16) {
                            preview.add(ArchiveEntryInfo(fullName, size, false))
                        }
                    }
                    val paddedSize = ((size + 511L) / 512L) * 512L
                    if (paddedSize > 0L) skipFully(gz, paddedSize)
                    if (files >= MAX_EXTRACT_ENTRIES) break
                }
            }
            ArchiveSummary(
                fileCount = files,
                totalUncompressedBytes = totalBytes,
                previewEntries = preview,
                formatLabel = "TAR.GZ",
                isInspectable = files > 0
            )
        }.getOrDefault(ArchiveSummary())
    }

    suspend fun extractArchive(
        archiveFile: File,
        displayName: String,
        storage: StorageHelper,
        exportToPublicDownloads: Boolean
    ): ArchiveExtractResult = withContext(Dispatchers.IO) {
        require(archiveFile.exists() && archiveFile.isFile) { "Archive file not found on storage" }
        when {
            isTarGz(displayName) -> extractTarGz(archiveFile, displayName, storage, exportToPublicDownloads)
            isPlainGz(displayName) -> extractPlainGz(archiveFile, displayName, storage, exportToPublicDownloads)
            else -> extractZip(archiveFile, displayName, storage, exportToPublicDownloads)
        }
    }

    suspend fun extractZip(
        zipFile: File,
        displayName: String = zipFile.name,
        storage: StorageHelper,
        exportToPublicDownloads: Boolean
    ): ArchiveExtractResult = withContext(Dispatchers.IO) {
        require(zipFile.exists() && zipFile.isFile) { "Archive file not found on storage" }
        val folderName = UrlParser.sanitizeFileName(
            displayName.substringBeforeLast('.').ifBlank { "extracted_archive" }
        )

        var extractedFiles = 0
        var extractedBytes = 0L

        if (exportToPublicDownloads) {
            // Stream every entry directly into public MediaStore Downloads/DownloaderX/<folderName>
            // with ZERO persistent private copy in App Data!
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val cleanRel = sanitizeArchiveRelativePath(entry.name) ?: continue
                    if (entry.isDirectory) continue
                    if (extractedFiles >= MAX_EXTRACT_ENTRIES) break

                    val leafName = UrlParser.sanitizeFileName(cleanRel.substringAfterLast('/'))
                    val subDir = cleanRel.substringBeforeLast('/', "")
                    val targetSubFolder = if (subDir.isBlank()) folderName else "$folderName/$subDir"
                    val mime = storage.resolveCleanMimeType(leafName, null)

                    val bounded = BoundedInputStream(zip.getInputStream(entry), MAX_EXTRACT_TOTAL_BYTES - extractedBytes)
                    bounded.use { input ->
                        storage.exportStreamToMediaStoreDownloads(
                            input = input,
                            displayName = leafName,
                            mimeType = mime,
                            subFolder = targetSubFolder
                        )
                        extractedBytes += bounded.bytesRead
                    }
                    extractedFiles++
                }
            }
        } else {
            val baseDir = storage.getDownloadsDirectory()
            var targetDir = File(baseDir, folderName)
            var suffix = 1
            while (targetDir.exists() && suffix < 100) {
                targetDir = File(baseDir, "${folderName}_$suffix")
                suffix++
            }
            targetDir.mkdirs()
            val canonicalRoot = targetDir.canonicalPath + File.separator
            val buffer = ByteArray(128 * 1024)

            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val cleanRel = sanitizeArchiveRelativePath(entry.name) ?: continue
                    val outFile = File(targetDir, cleanRel)
                    if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                        throw SecurityException("Blocked unsafe path traversal in archive entry: $cleanRel")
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
                }
            }
        }

        require(extractedFiles > 0) { "Archive contained no extractable files" }
        ArchiveExtractResult(
            extractedCount = extractedFiles,
            totalExtractedBytes = extractedBytes,
            outputFolderName = folderName,
            exportedToPublic = exportToPublicDownloads
        )
    }

    private fun extractPlainGz(
        gzFile: File,
        displayName: String,
        storage: StorageHelper,
        exportToPublicDownloads: Boolean
    ): ArchiveExtractResult {
        val innerName = UrlParser.sanitizeFileName(
            displayName.removeSuffix(".gz").removeSuffix(".GZ").ifBlank { "decompressed_file.bin" }
        )
        var totalBytes = 0L
        GZIPInputStream(BufferedInputStream(FileInputStream(gzFile), 64 * 1024)).use { gz ->
            val bounded = BoundedInputStream(gz, MAX_EXTRACT_TOTAL_BYTES)
            if (exportToPublicDownloads) {
                val mime = storage.resolveCleanMimeType(innerName, null)
                storage.exportStreamToMediaStoreDownloads(bounded, innerName, mime)
                totalBytes = bounded.bytesRead
            } else {
                val outFile = storage.confinedTargetFile(storage.resolveUniqueFileName(innerName))
                BufferedOutputStream(FileOutputStream(outFile), 128 * 1024).use { out ->
                    bounded.copyTo(out, bufferSize = 128 * 1024)
                }
                totalBytes = bounded.bytesRead
            }
        }
        return ArchiveExtractResult(
            extractedCount = 1,
            totalExtractedBytes = totalBytes,
            outputFolderName = innerName,
            exportedToPublic = exportToPublicDownloads
        )
    }

    private fun extractTarGz(
        tarGzFile: File,
        displayName: String,
        storage: StorageHelper,
        exportToPublicDownloads: Boolean
    ): ArchiveExtractResult {
        val folderName = UrlParser.sanitizeFileName(
            displayName
                .replace(Regex("""\.tar\.gz$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\.tgz$""", RegexOption.IGNORE_CASE), "")
                .ifBlank { "extracted_tar" }
        )
        var extractedFiles = 0
        var extractedBytes = 0L

        val localTargetDir = if (!exportToPublicDownloads) {
            val baseDir = storage.getDownloadsDirectory()
            var dir = File(baseDir, folderName)
            var suffix = 1
            while (dir.exists() && suffix < 100) {
                dir = File(baseDir, "${folderName}_$suffix")
                suffix++
            }
            dir.mkdirs()
            dir
        } else null
        val canonicalRoot = localTargetDir?.let { it.canonicalPath + File.separator }

        GZIPInputStream(BufferedInputStream(FileInputStream(tarGzFile), 64 * 1024)).use { gz ->
            val header = ByteArray(512)
            while (true) {
                if (!readFully(gz, header)) break
                if (isAllZeroBlock(header)) break

                val name = parseTarString(header, 0, 100)
                val prefix = parseTarString(header, 345, 155)
                val rawFull = if (prefix.isNotBlank()) "$prefix/$name" else name
                val size = parseTarOctal(header, 124, 12)
                val typeFlag = header[156].toInt().toChar()
                val paddedSize = ((size + 511L) / 512L) * 512L
                val padding = paddedSize - size

                val cleanRel = sanitizeArchiveRelativePath(rawFull)
                val isRegularFile = cleanRel != null && (typeFlag == '0' || typeFlag == '\u0000') && !rawFull.endsWith("/")

                if (!isRegularFile || extractedFiles >= MAX_EXTRACT_ENTRIES) {
                    if (paddedSize > 0L) skipFully(gz, paddedSize)
                    continue
                }

                if (extractedBytes + size > MAX_EXTRACT_TOTAL_BYTES) {
                    throw IllegalStateException("Archive exceeds 2 GB extraction safety limit")
                }

                val entryStream = FixedLengthInputStream(gz, size)
                if (exportToPublicDownloads) {
                    val leafName = UrlParser.sanitizeFileName(cleanRel!!.substringAfterLast('/'))
                    val subDir = cleanRel.substringBeforeLast('/', "")
                    val targetSubFolder = if (subDir.isBlank()) folderName else "$folderName/$subDir"
                    val mime = storage.resolveCleanMimeType(leafName, null)
                    storage.exportStreamToMediaStoreDownloads(entryStream, leafName, mime, targetSubFolder)
                    // Drain any unread bytes of this entry if export failed
                    val remaining = size - entryStream.bytesRead
                    if (remaining > 0L) skipFully(gz, remaining)
                } else {
                    val outFile = File(localTargetDir!!, cleanRel!!)
                    if (!outFile.canonicalPath.startsWith(canonicalRoot!!)) {
                        throw SecurityException("Blocked unsafe path traversal in TAR entry: $cleanRel")
                    }
                    outFile.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(outFile), 128 * 1024).use { out ->
                        entryStream.copyTo(out, bufferSize = 64 * 1024)
                    }
                }
                if (padding > 0L) skipFully(gz, padding)
                extractedBytes += size
                extractedFiles++
            }
        }

        require(extractedFiles > 0) { "TAR.GZ archive contained no extractable files" }
        return ArchiveExtractResult(
            extractedCount = extractedFiles,
            totalExtractedBytes = extractedBytes,
            outputFolderName = folderName,
            exportedToPublic = exportToPublicDownloads
        )
    }

    private fun sanitizeArchiveRelativePath(rawName: String): String? {
        val normalized = rawName.replace('\\', '/').trimStart('/')
        if (normalized.isBlank()) return null
        val segments = normalized.split('/').filter { it.isNotBlank() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        return segments.joinToString("/")
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var offset = 0
        while (offset < buf.size) {
            val read = input.read(buf, offset, buf.size - offset)
            if (read <= 0) return false
            offset += read
        }
        return true
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var rem = bytesToSkip
        val scratch = ByteArray(8192)
        while (rem > 0L) {
            val toRead = minOf(rem, scratch.size.toLong()).toInt()
            val r = input.read(scratch, 0, toRead)
            if (r <= 0) break
            rem -= r
        }
    }

    private fun isAllZeroBlock(block: ByteArray): Boolean = block.all { it == 0.toByte() }

    private fun parseTarString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = (offset + length).coerceAtMost(buf.size)
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun parseTarOctal(buf: ByteArray, offset: Int, length: Int): Long {
        val raw = parseTarString(buf, offset, length).trim()
        if (raw.isEmpty()) return 0L
        return raw.toLongOrNull(8) ?: 0L
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long
    ) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) {
                bytesRead++
                if (bytesRead > maxBytes) throw IllegalStateException("Archive exceeds 2 GB extraction safety limit")
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) {
                bytesRead += n
                if (bytesRead > maxBytes) throw IllegalStateException("Archive exceeds 2 GB extraction safety limit")
            }
            return n
        }

        override fun close() = delegate.close()
    }

    private class FixedLengthInputStream(
        private val delegate: InputStream,
        private val totalLength: Long
    ) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            if (bytesRead >= totalLength) return -1
            val b = delegate.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val remaining = totalLength - bytesRead
            if (remaining <= 0L) return -1
            val n = delegate.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n > 0) bytesRead += n
            return n
        }

        // Do not close underlying tar stream!
        override fun close() = Unit
    }
}
