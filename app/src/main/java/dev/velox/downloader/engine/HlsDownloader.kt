package dev.velox.downloader.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Multi-threaded HLS (.m3u8) downloader:
 * - Resolves master playlists and automatically selects the highest-bandwidth stream variant
 * - Supports AES-128 encrypted segments (#EXT-X-KEY) and fMP4 init maps (#EXT-X-MAP)
 * - Downloads media segments in parallel and assembles them sequentially with zero corruption
 */
class HlsDownloader(
    private val client: OkHttpClient,
    private val limiter: TokenBucketLimiter
) {

    private data class HlsKeySpec(
        val keyUri: String,
        val explicitIv: ByteArray?
    )

    private data class HlsSegmentSpec(
        val index: Int,
        val sequenceNumber: Long,
        val url: String,
        val keySpec: HlsKeySpec?
    )

    private data class ParsedMediaPlaylist(
        val initMapUrl: String?,
        val segments: List<HlsSegmentSpec>
    )

    suspend fun downloadHlsStream(
        playlistUrl: String,
        outputFile: File,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        maxParallelWorkers: Int,
        autoRetry: Boolean,
        onBytesDelta: (Long) -> Unit,
        onProgressEstimate: (downloadedBytes: Long, estimatedTotalBytes: Long) -> Unit
    ): Long {
        val (mediaPlaylistUrl, mediaPlaylistText) = resolveMediaPlaylist(
            url = playlistUrl,
            userAgent = userAgent,
            referer = referer,
            cookieHeader = cookieHeader
        )

        val parsed = parseMediaPlaylist(mediaPlaylistUrl, mediaPlaylistText)
        if (parsed.segments.isEmpty()) {
            throw IllegalStateException("HLS playlist contains no playable segments")
        }

        val tempDir = File(outputFile.parentFile, ".hls_${System.currentTimeMillis()}").apply { mkdirs() }
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val downloadedBytes = AtomicLong(0L)
        val completedCount = AtomicLong(0L)
        val totalSegments = parsed.segments.size
        val semaphore = Semaphore(maxParallelWorkers.coerceIn(2, 16))
        val retries = if (autoRetry) 3 else 0

        try {
            // Optional fMP4 init segment (#EXT-X-MAP)
            val initFile = parsed.initMapUrl?.let { mapUrl ->
                val f = File(tempDir, "init.seg")
                val bytes = fetchBytesWithRetry(mapUrl, userAgent, referer, cookieHeader, retries, onBytesDelta)
                f.writeBytes(bytes)
                downloadedBytes.addAndGet(bytes.size.toLong())
                f
            }

            // Download all media segments concurrently
            val segmentFiles = coroutineScope {
                parsed.segments.map { seg ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val raw = fetchBytesWithRetry(
                                url = seg.url,
                                userAgent = userAgent,
                                referer = referer,
                                cookieHeader = cookieHeader,
                                maxRetries = retries,
                                onBytesDelta = onBytesDelta
                            )
                            val finalData = if (seg.keySpec != null) {
                                val keyBytes = keyCache.getOrPut(seg.keySpec.keyUri) {
                                    fetchBytesWithRetry(
                                        url = seg.keySpec.keyUri,
                                        userAgent = userAgent,
                                        referer = referer,
                                        cookieHeader = cookieHeader,
                                        maxRetries = retries,
                                        onBytesDelta = {}
                                    )
                                }
                                decryptAes128(raw, keyBytes, seg.keySpec.explicitIv, seg.sequenceNumber)
                            } else {
                                raw
                            }

                            val segFile = File(tempDir, "seg_${seg.index.toString().padStart(6, '0')}.ts")
                            segFile.writeBytes(finalData)

                            val doneNow = completedCount.incrementAndGet()
                            val bytesNow = downloadedBytes.addAndGet(finalData.size.toLong())
                            val avgPerSeg = (bytesNow / doneNow).coerceAtLeast(1L)
                            val estTotal = if (doneNow >= totalSegments) bytesNow else avgPerSeg * totalSegments
                            onProgressEstimate(bytesNow, estTotal)
                            seg.index to segFile
                        }
                    }
                }.awaitAll()
            }.sortedBy { it.first }

            // Assemble sequentially into outputFile
            var totalWritten = 0L
            FileOutputStream(outputFile).use { out ->
                val buf = ByteArray(128 * 1024)
                if (initFile != null && initFile.exists()) {
                    initFile.inputStream().use { inp ->
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            totalWritten += r
                        }
                    }
                }
                for ((_, segFile) in segmentFiles) {
                    segFile.inputStream().use { inp ->
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            totalWritten += r
                        }
                    }
                    segFile.delete()
                }
            }
            return totalWritten
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun resolveMediaPlaylist(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Pair<String, String> {
        val text = fetchText(url, userAgent, referer, cookieHeader)
        if (!text.contains("#EXT-X-STREAM-INF")) {
            return url to text
        }

        // Master playlist: select highest BANDWIDTH variant
        val lines = text.lines()
        var bestBandwidth = -1L
        var bestVariantUri: String? = null
        var pendingBandwidth = -1L

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val match = Regex("""BANDWIDTH=(\d+)""").find(line)
                pendingBandwidth = match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            } else if (!line.startsWith("#") && pendingBandwidth >= 0L) {
                if (pendingBandwidth > bestBandwidth) {
                    bestBandwidth = pendingBandwidth
                    bestVariantUri = resolveUri(url, line)
                }
                pendingBandwidth = -1L
            }
        }

        val chosenUrl = bestVariantUri ?: throw IllegalStateException("No playable variant in master HLS playlist")
        val variantText = fetchText(chosenUrl, userAgent, referer, cookieHeader)
        return chosenUrl to variantText
    }

    private fun parseMediaPlaylist(baseUrl: String, playlistText: String): ParsedMediaPlaylist {
        val segments = mutableListOf<HlsSegmentSpec>()
        var initMapUrl: String? = null
        var mediaSequence = 0L
        var currentKey: HlsKeySpec? = null
        var segIdx = 0

        for (rawLine in playlistText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uriMatch = Regex("""URI="([^"]+)"""").find(line)
                    val mapRel = uriMatch?.groupValues?.getOrNull(1)
                    if (!mapRel.isNullOrBlank()) {
                        initMapUrl = resolveUri(baseUrl, mapRel)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("""METHOD=([^,\s]+)""").find(line)?.groupValues?.getOrNull(1)
                    if (method.equals("AES-128", ignoreCase = true)) {
                        val keyRel = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        val ivHex = Regex("""IV=0[xX]([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)
                        if (!keyRel.isNullOrBlank()) {
                            currentKey = HlsKeySpec(
                                keyUri = resolveUri(baseUrl, keyRel),
                                explicitIv = ivHex?.let { parseHex16(it) }
                            )
                        }
                    } else if (method.equals("NONE", ignoreCase = true)) {
                        currentKey = null
                    }
                }
                !line.startsWith("#") -> {
                    val segUrl = resolveUri(baseUrl, line)
                    segments.add(
                        HlsSegmentSpec(
                            index = segIdx,
                            sequenceNumber = mediaSequence + segIdx,
                            url = segUrl,
                            keySpec = currentKey
                        )
                    )
                    segIdx++
                }
            }
        }
        return ParsedMediaPlaylist(initMapUrl, segments)
    }

    private fun fetchText(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): String {
        val req = buildRequest(url, userAgent, referer, cookieHeader)
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HLS HTTP ${resp.code}")
            return resp.body?.string() ?: throw IllegalStateException("Empty HLS playlist")
        }
    }

    private suspend fun fetchBytesWithRetry(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        maxRetries: Int,
        onBytesDelta: (Long) -> Unit
    ): ByteArray {
        var attempt = 0
        while (true) {
            try {
                val req = buildRequest(url, userAgent, referer, cookieHeader)
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("Segment HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty segment")
                    val input = body.byteStream()
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        limiter.acquire(read)
                        out.write(buf, 0, read)
                        onBytesDelta(read.toLong())
                    }
                    return out.toByteArray()
                }
            } catch (t: Throwable) {
                if (attempt >= maxRetries) throw t
                attempt++
                delay(700L * attempt)
            }
        }
    }

    private fun buildRequest(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Request {
        return Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .apply {
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
            .build()
    }

    private fun resolveUri(baseUrl: String, relative: String): String {
        val resolved = runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)
        val lower = resolved.lowercase()
        require(lower.startsWith("http://") || lower.startsWith("https://")) {
            "Unsupported HLS URI scheme"
        }
        return resolved
    }

    private fun decryptAes128(
        data: ByteArray,
        key: ByteArray,
        explicitIv: ByteArray?,
        sequenceNumber: Long
    ): ByteArray {
        val iv = explicitIv ?: ByteArray(16).also { arr ->
            val bb = ByteBuffer.wrap(arr, 8, 8)
            bb.putLong(sequenceNumber)
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun parseHex16(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i ->
            padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
