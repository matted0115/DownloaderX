package dev.velox.downloader.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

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
 * Native Zero-Duplication Multi-Archive Engine (ZIP, JAR, TAR, TAR.GZ / TGZ, GZ):
 * - Supports GNU LongLink ('L'), PAX ('x') extended >100-char paths, and GNU base-256 large sizes
 * - Streams extracted files directly into public Downloads/DownloaderX/<folder> via MediaStore
 *   when public export is enabled — leaving 0 bytes of duplicate data in private app storage
 * - Verifies every MediaStore export succeeded before counting extracted files
 * - Enforces canonical Zip-Slip path confinement and a 2 GB extraction cap (zip-bomb protection)
 */
object ArchiveEngine {

    private const val MAX_EXTRACT_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB safety cap
    private const val MAX_EXTRACT_ENTRIES = 2_000
    private const val MAX_METADATA_BLOCK_BYTES = 64 * 1024

    fun isSupportedArchive(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".zip") ||
            lower.endsWith(".jar") ||
            lower.endsWith(".tar") ||
            lower.endsWith(".tar.gz") ||
            lower.endsWith(".tgz") ||
            lower.endsWith(".gz")
    }

    fun isSupportedZipArchive(fileName: String): Boolean = isSupportedArchive(fileName)

    private fun isTarGz(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".tar.gz") || lower.endsWith(".tgz")
    }

    private fun isPlainTar(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".tar")
    }

    private fun isPlainGz(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".gz") && !lower.endsWith(".tar.gz")
    }

    suspend fun inspectArchive(file: File, displayName: String = file.name): ArchiveSummary = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return@withContext ArchiveSummary()
        when {
            isTarGz(displayName) -> inspectTarStream(file, gzipped = true)
            isPlainTar(displayName) -> inspectTarStream(file, gzipped = false)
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

    private fun inspectTarStream(file: File, gzipped: Boolean): ArchiveSummary {
        return runCatching {
            var files = 0
            var totalBytes = 0L
            val preview = mutableListOf<ArchiveEntryInfo>()
            openTarInputStream(file, gzipped).use { tar ->
                val header = ByteArray(512)
                var nextLongName: String? = null
                var nextPaxSize: Long? = null
                while (true) {
                    if (!readFully(tar, header)) break
                    if (isAllZeroBlock(header)) break
                    val rawSize = parseTarSize(header, 124, 12)
                    val typeFlag = header[156].toInt().toChar()

                    // Handle GNU LongLink ('L') and PAX extended header ('x')
                    if (typeFlag == 'L' || typeFlag == 'x') {
                        val metaBytes = readTarMetadataBytes(tar, rawSize)
                        if (typeFlag == 'L') {
                            nextLongName = String(metaBytes, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                        } else {
                            val pax = parsePaxRecords(metaBytes)
                            pax["path"]?.let { nextLongName = it }
                            pax["size"]?.toLongOrNull()?.let { nextPaxSize = it }
                        }
                        continue
                    }

                    val size = nextPaxSize ?: rawSize
                    val name = parseTarString(header, 0, 100)
                    val prefix = parseTarString(header, 345, 155)
                    val fullName = nextLongName ?: if (prefix.isNotBlank()) "$prefix/$name" else name
                    nextLongName = null
                    nextPaxSize = null

                    val isDir = typeFlag == '5' || fullName.endsWith("/")
                    if (!isDir && fullName.isNotBlank() && (typeFlag == '0' || typeFlag == '\u0000')) {
                        files++
                        totalBytes += size
                        if (preview.size < 16) {
                            preview.add(ArchiveEntryInfo(fullName, size, false))
                        }
                    }
                    val paddedSize = ((size + 511L) / 512L) * 512L
                    if (paddedSize > 0L) skipFully(tar, paddedSize)
                    if (files >= MAX_EXTRACT_ENTRIES) break
                }
            }
            ArchiveSummary(
                fileCount = files,
                totalUncompressedBytes = totalBytes,
                previewEntries = preview,
                formatLabel = if (gzipped) "TAR.GZ" else "TAR",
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
            isTarGz(displayName) -> extractTarStream(archiveFile, displayName, gzipped = true, storage, exportToPublicDownloads)
            isPlainTar(displayName) -> extractTarStream(archiveFile, displayName, gzipped = false, storage, exportToPublicDownloads)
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
                    val exportedUri = bounded.use { input ->
                        storage.exportStreamToMediaStoreDownloads(
                            input = input,
                            displayName = leafName,
                            mimeType = mime,
                            subFolder = targetSubFolder
                        )
                    }
                    if (exportedUri != null) {
                        extractedBytes += bounded.bytesRead
                        extractedFiles++
                    }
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
                val uri = storage.exportStreamToMediaStoreDownloads(bounded, innerName, mime)
                    ?: throw IllegalStateException("Could not write decompressed file to Downloads")
                require(uri.isNotBlank())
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

    private fun extractTarStream(
        tarFile: File,
        displayName: String,
        gzipped: Boolean,
        storage: StorageHelper,
        exportToPublicDownloads: Boolean
    ): ArchiveExtractResult {
        val folderName = UrlParser.sanitizeFileName(
            displayName
                .replace(Regex("""\.tar\.gz$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\.tgz$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\.tar$""", RegexOption.IGNORE_CASE), "")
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

        openTarInputStream(tarFile, gzipped).use { tar ->
            val header = ByteArray(512)
            var nextLongName: String? = null
            var nextPaxSize: Long? = null

            while (true) {
                if (!readFully(tar, header)) break
                if (isAllZeroBlock(header)) break

                val rawSize = parseTarSize(header, 124, 12)
                val typeFlag = header[156].toInt().toChar()

                if (typeFlag == 'L' || typeFlag == 'x') {
                    val metaBytes = readTarMetadataBytes(tar, rawSize)
                    if (typeFlag == 'L') {
                        nextLongName = String(metaBytes, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                    } else {
                        val pax = parsePaxRecords(metaBytes)
                        pax["path"]?.let { nextLongName = it }
                        pax["size"]?.toLongOrNull()?.let { nextPaxSize = it }
                    }
                    continue
                }

                val size = nextPaxSize ?: rawSize
                val name = parseTarString(header, 0, 100)
                val prefix = parseTarString(header, 345, 155)
                val rawFull = nextLongName ?: if (prefix.isNotBlank()) "$prefix/$name" else name
                nextLongName = null
                nextPaxSize = null

                val paddedSize = ((size + 511L) / 512L) * 512L
                val padding = paddedSize - size

                val cleanRel = sanitizeArchiveRelativePath(rawFull)
                val isRegularFile = cleanRel != null && (typeFlag == '0' || typeFlag == '\u0000') && !rawFull.endsWith("/")

                if (!isRegularFile || extractedFiles >= MAX_EXTRACT_ENTRIES) {
                    if (paddedSize > 0L) skipFully(tar, paddedSize)
                    continue
                }

                if (extractedBytes + size > MAX_EXTRACT_TOTAL_BYTES) {
                    throw IllegalStateException("Archive exceeds 2 GB extraction safety limit")
                }

                val entryStream = FixedLengthInputStream(tar, size)
                var wroteOk = true
                if (exportToPublicDownloads) {
                    val leafName = UrlParser.sanitizeFileName(cleanRel.substringAfterLast('/'))
                    val subDir = cleanRel.substringBeforeLast('/', "")
                    val targetSubFolder = if (subDir.isBlank()) folderName else "$folderName/$subDir"
                    val mime = storage.resolveCleanMimeType(leafName, null)
                    val exportedUri = storage.exportStreamToMediaStoreDownloads(entryStream, leafName, mime, targetSubFolder)
                    wroteOk = exportedUri != null
                    val remaining = size - entryStream.bytesRead
                    if (remaining > 0L) skipFully(tar, remaining)
                } else {
                    val outFile = File(localTargetDir!!, cleanRel)
                    if (!outFile.canonicalPath.startsWith(canonicalRoot!!)) {
                        throw SecurityException("Blocked unsafe path traversal in TAR entry: $cleanRel")
                    }
                    outFile.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(outFile), 128 * 1024).use { out ->
                        entryStream.copyTo(out, bufferSize = 64 * 1024)
                    }
                }
                if (padding > 0L) skipFully(tar, padding)
                if (wroteOk) {
                    extractedBytes += size
                    extractedFiles++
                }
            }
        }

        require(extractedFiles > 0) { "TAR archive contained no extractable files" }
        return ArchiveExtractResult(
            extractedCount = extractedFiles,
            totalExtractedBytes = extractedBytes,
            outputFolderName = folderName,
            exportedToPublic = exportToPublicDownloads
        )
    }

    private fun openTarInputStream(file: File, gzipped: Boolean): InputStream {
        val buffered = BufferedInputStream(FileInputStream(file), 64 * 1024)
        return if (gzipped) GZIPInputStream(buffered) else buffered
    }

    private fun readTarMetadataBytes(tar: InputStream, size: Long): ByteArray {
        val padded = ((size + 511L) / 512L) * 512L
        if (size <= 0L || size > MAX_METADATA_BLOCK_BYTES) {
            if (padded > 0L) skipFully(tar, padded)
            return ByteArray(0)
        }
        val data = ByteArray(size.toInt())
        readFully(tar, data)
        val pad = padded - size
        if (pad > 0L) skipFully(tar, pad)
        return data
    }

    private fun parsePaxRecords(data: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var pos = 0
        while (pos < data.size) {
            var spaceIdx = pos
            while (spaceIdx < data.size && data[spaceIdx] != ' '.code.toByte()) {
                spaceIdx++
            }
            if (spaceIdx <= pos || spaceIdx >= data.size) break
            val recLen = String(data, pos, spaceIdx - pos, Charsets.US_ASCII).toIntOrNull() ?: break
            if (recLen <= 0) break
            val end = (pos + recLen).coerceAtMost(data.size)
            if (spaceIdx + 1 >= end) {
                pos += recLen
                continue
            }
            val kv = String(data, spaceIdx + 1, end - (spaceIdx + 1), Charsets.UTF_8).trimEnd('\n', '\r')
            val eq = kv.indexOf('=')
            if (eq > 0) {
                out[kv.substring(0, eq)] = kv.substring(eq + 1)
            }
            pos += recLen
        }
        return out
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

    /**
     * Parses both standard POSIX octal sizes and GNU base-256 binary sizes (>8 GB entries).
     */
    private fun parseTarSize(buf: ByteArray, offset: Int, length: Int): Long {
        if (offset < buf.size && (buf[offset].toInt() and 0x80) != 0) {
            var value = 0L
            for (i in 1 until length) {
                value = (value shl 8) or (buf[offset + i].toInt() and 0xFF).toLong()
            }
            return value.coerceAtLeast(0L)
        }
        val raw = parseTarString(buf, offset, length).trim()
        if (raw.isEmpty()) return 0L
        return raw.toLongOrNull(8)?.coerceAtLeast(0L) ?: 0L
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

        override fun close() = Unit
    }

    /**
     * Streams multiple local files into a clean, deduplicated ZIP archive using fast adaptive deflation.
     */
    suspend fun packFilesToZip(
        sources: List<Pair<String, File>>,
        outputFile: File
    ): Long = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "Select at least one file to pack" }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val alreadyCompressedExts = setOf(
            "mp4", "mkv", "webm", "mov", "avi", "mp3", "m4a", "aac", "ogg", "opus",
            "jpg", "jpeg", "png", "webp", "gif", "heic", "avif",
            "zip", "gz", "7z", "rar", "xz", "bz2", "zst", "apk", "pdf"
        )
        val usedNames = HashSet<String>()
        val buffer = ByteArray(64 * 1024)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile), 128 * 1024)).use { zos ->
            for ((rawName, file) in sources) {
                coroutineContext.ensureActive()
                if (!file.exists() || !file.isFile) continue
                val cleanBase = UrlParser.sanitizeFileName(rawName.ifBlank { file.name })
                var entryName = cleanBase
                var dup = 1
                while (!usedNames.add(entryName.lowercase(Locale.US))) {
                    val stem = cleanBase.substringBeforeLast('.', cleanBase)
                    val ext = cleanBase.substringAfterLast('.', "")
                    entryName = if (ext.isNotEmpty() && ext != cleanBase) "${stem}_$dup.$ext" else "${stem}_$dup"
                    dup++
                }
                val extLower = entryName.substringAfterLast('.', "").lowercase(Locale.US)
                zos.setLevel(if (extLower in alreadyCompressedExts) Deflater.BEST_SPEED else Deflater.DEFAULT_COMPRESSION)
                zos.putNextEntry(ZipEntry(entryName).apply { time = file.lastModified() })
                FileInputStream(file).use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n <= 0) break
                        zos.write(buffer, 0, n)
                    }
                }
                zos.closeEntry()
            }
        }
        require(outputFile.exists() && outputFile.length() > 0L) { "ZIP archive could not be created" }
        outputFile.length()
    }
}
