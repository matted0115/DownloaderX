package dev.velox.downloader.engine

import android.util.Xml
import dev.velox.downloader.data.model.StreamAudioTrack
import dev.velox.downloader.data.model.StreamManifestInfo
import dev.velox.downloader.data.model.StreamProtocol
import dev.velox.downloader.data.model.StreamSelectionSpec
import dev.velox.downloader.data.model.StreamVideoVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.io.StringReader
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil

/**
 * High-Speed Parallel MPEG-DASH (.mpd) Parser & Downloader:
 * - XXE-safe XmlPullParser with strict 4 MB manifest cap, 10,000 segment cap, and HTTP/HTTPS URI validation
 * - Supports SegmentTemplate ($Number$, $Time$, $RepresentationID$, $Bandwidth$, SegmentTimeline),
 *   SegmentList, and single-file BaseURL/SegmentBase byte-range DASH representations
 * - Downloads selected Video + Audio tracks simultaneously across parallel TCP sockets at peak speed
 * - Losslessly combines Video + Audio into MP4 / MKV / WebM via MediaMuxerEngine (FFmpeg + MediaMuxer fallback)
 */
class DashDownloader(
    private val manifestClient: OkHttpClient,
    private val turboClient: OkHttpClient,
    private val limiter: TokenBucketLimiter,
    private val muxer: MediaMuxerEngine
) {

    private data class TimelineEntry(
        val t: Long?,
        val d: Long,
        val r: Int
    )

    private class RangeRejectedException : RuntimeException("Server ignored Range header")
    private class RateLimitBackoffException(val httpCode: Int, val delayMs: Long) : RuntimeException()

    private data class SegmentTemplateSpec(
        val media: String = "",
        val initialization: String = "",
        val timescale: Long? = null,
        val duration: Long? = null,
        val startNumber: Long? = null,
        val timeline: List<TimelineEntry> = emptyList()
    )

    private data class SegmentListSpec(
        val initUrl: String = "",
        val segmentUrls: List<String> = emptyList()
    )

    private data class DashRepresentation(
        val id: String,
        val contentType: String, // "video" or "audio"
        val mimeType: String,
        val codecs: String,
        val width: Int,
        val height: Int,
        val fps: Float,
        val bandwidth: Long,
        val lang: String,
        val channels: String,
        val baseUrl: String,
        val segmentTemplate: SegmentTemplateSpec?,
        val segmentList: SegmentListSpec?,
        val isSingleFileBaseUrl: Boolean,
        val durationSeconds: Double
    )

    private data class ParsedMpd(
        val durationSeconds: Double,
        val isLive: Boolean,
        val isDrmProtected: Boolean,
        val representations: List<DashRepresentation>
    )

    private data class DashSegmentJob(
        val index: Int,
        val url: String,
        val rangeStart: Long = -1L,
        val rangeEnd: Long = -1L
    )

    suspend fun inspectManifest(
        mpdUrl: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Result<StreamManifestInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val xml = fetchManifestText(mpdUrl, userAgent, referer, cookieHeader, {}, {})
            val parsed = parseMpd(mpdUrl, xml)

            val videoVariants = parsed.representations
                .filter { it.contentType == "video" }
                .sortedWith(
                    compareByDescending<DashRepresentation> { it.height }
                        .thenByDescending { it.width }
                        .thenByDescending { codecRank(it.codecs) }
                        .thenByDescending { it.bandwidth }
                )
                .map { rep ->
                    val estBytes = estimateBytes(parsed.durationSeconds, rep.bandwidth)
                    StreamVideoVariant(
                        id = rep.id,
                        label = buildVideoLabel(rep.width, rep.height, rep.fps, rep.bandwidth),
                        width = rep.width,
                        height = rep.height,
                        fps = rep.fps,
                        bandwidthBps = rep.bandwidth,
                        codecs = rep.codecs,
                        codecBadge = friendlyCodecBadge(rep.codecs, rep.mimeType),
                        estimatedBytes = estBytes,
                        mediaUrl = mpdUrl,
                        mimeType = rep.mimeType.ifBlank { "video/mp4" },
                        hasEmbeddedAudio = false,
                        dashRepresentationId = rep.id
                    )
                }

            val audioTracks = parsed.representations
                .filter { it.contentType == "audio" }
                .sortedWith(
                    compareByDescending<DashRepresentation> { audioCodecRank(it.codecs) }
                        .thenByDescending { it.bandwidth }
                )
                .mapIndexed { idx, rep ->
                    val badge = friendlyCodecBadge(rep.codecs, rep.mimeType)
                    val kbps = (rep.bandwidth / 1000L).coerceAtLeast(1L)
                    val langDisplay = rep.lang.takeIf { it.isNotBlank() && it != "und" }
                        ?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it.uppercase() } }
                        .orEmpty()
                    val chLabel = when (rep.channels) {
                        "6" -> "5.1"
                        "8" -> "7.1"
                        "2" -> "Stereo"
                        "1" -> "Mono"
                        else -> ""
                    }
                    val parts = listOfNotNull(
                        langDisplay.takeIf { it.isNotBlank() },
                        badge.takeIf { it.isNotBlank() },
                        "${kbps} kbps",
                        chLabel.takeIf { it.isNotBlank() }
                    )
                    StreamAudioTrack(
                        id = rep.id,
                        label = parts.joinToString(" • "),
                        language = rep.lang,
                        bandwidthBps = rep.bandwidth,
                        codecs = rep.codecs,
                        codecBadge = badge,
                        channels = rep.channels,
                        estimatedBytes = estimateBytes(parsed.durationSeconds, rep.bandwidth),
                        mediaUrl = mpdUrl,
                        isDefault = idx == 0,
                        mimeType = rep.mimeType.ifBlank { "audio/mp4" },
                        dashRepresentationId = rep.id
                    )
                }

            val baseTitle = UrlParser.extractFileName(mpdUrl, null, "video/mp4")
                .substringBeforeLast('.')
                .ifBlank { "dash_video" }

            StreamManifestInfo(
                sourceUrl = mpdUrl,
                protocol = StreamProtocol.DASH,
                suggestedTitle = baseTitle,
                durationSeconds = parsed.durationSeconds,
                videoVariants = videoVariants,
                audioTracks = audioTracks,
                isLive = parsed.isLive,
                isDrmProtected = parsed.isDrmProtected,
                userAgent = userAgent,
                referer = referer,
                cookieHeader = cookieHeader
            )
        }
    }

    suspend fun downloadDashStream(
        taskId: Long = 0L,
        mpdUrl: String,
        outputFile: File,
        selection: StreamSelectionSpec?,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        maxParallelWorkers: Int,
        autoRetry: Boolean,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit,
        onProgressEstimate: (downloadedBytes: Long, estimatedTotalBytes: Long) -> Unit,
        onMuxingStarted: suspend () -> Unit = {}
    ): Long = withContext(Dispatchers.IO) {
        val xml = fetchManifestText(mpdUrl, userAgent, referer, cookieHeader, registerCall, unregisterCall)
        val parsed = parseMpd(mpdUrl, xml)
        if (parsed.isDrmProtected) {
            throw IllegalStateException("This DASH stream uses DRM encryption and cannot be downloaded")
        }

        val videos = parsed.representations
            .filter { it.contentType == "video" }
            .sortedWith(
                compareByDescending<DashRepresentation> { it.height }
                    .thenByDescending { it.width }
                    .thenByDescending { codecRank(it.codecs) }
                    .thenByDescending { it.bandwidth }
            )
        val audios = parsed.representations
            .filter { it.contentType == "audio" }
            .sortedWith(
                compareByDescending<DashRepresentation> { audioCodecRank(it.codecs) }
                    .thenByDescending { it.bandwidth }
            )

        val audioOnly = selection?.audioOnly == true
        val chosenVideo = if (audioOnly) {
            null
        } else {
            val wantedId = selection?.videoVariantId.orEmpty()
            videos.firstOrNull { it.id == wantedId } ?: videos.firstOrNull()
        }
        val chosenAudio = run {
            val wantedAudioId = selection?.audioTrackId.orEmpty()
            audios.firstOrNull { it.id == wantedAudioId } ?: audios.firstOrNull()
        }

        if (chosenVideo == null && chosenAudio == null) {
            throw IllegalStateException("No playable video or audio streams found in DASH manifest")
        }

        val dirName = if (taskId > 0L) ".dash_task_$taskId" else ".dash_${System.currentTimeMillis()}"
        val tempDir = File(outputFile.parentFile, dirName).apply { mkdirs() }
        val totalDownloaded = AtomicLong(0L)
        val retries = if (autoRetry) 5 else 1
        val totalWorkers = maxParallelWorkers.coerceIn(4, 24)

        val estVideoBytes = chosenVideo?.let { estimateBytes(parsed.durationSeconds, it.bandwidth) }?.coerceAtLeast(0L) ?: 0L
        val estAudioBytes = chosenAudio?.let { estimateBytes(parsed.durationSeconds, it.bandwidth) }?.coerceAtLeast(0L) ?: 0L
        val initialEstTotal = (estVideoBytes + estAudioBytes).takeIf { it > 0L } ?: -1L
        if (initialEstTotal > 0L) onProgressEstimate(0L, initialEstTotal)

        var completed = false
        try {
            val videoOutFile = File(tempDir, "video_track.bin")
            val audioOutFile = File(tempDir, "audio_track.bin")

            // Download Video and Audio simultaneously for peak aggregate throughput
            coroutineScope {
                val videoWorkers = if (chosenAudio != null) (totalWorkers * 3 / 4).coerceAtLeast(4) else totalWorkers
                val audioWorkers = if (chosenVideo != null) (totalWorkers - videoWorkers).coerceAtLeast(2) else totalWorkers

                val vJob = chosenVideo?.let { rep ->
                    async(Dispatchers.IO) {
                        if (videoOutFile.exists() && videoOutFile.length() > 0L) {
                            val nowBytes = totalDownloaded.addAndGet(videoOutFile.length())
                            val est = if (initialEstTotal > 0L) maxOf(initialEstTotal, nowBytes) else -1L
                            onProgressEstimate(nowBytes, est)
                        } else {
                            downloadRepresentation(
                                rep = rep,
                                destFile = videoOutFile,
                                userAgent = userAgent,
                                referer = referer,
                                cookieHeader = cookieHeader,
                                workers = videoWorkers,
                                retries = retries,
                                registerCall = registerCall,
                                unregisterCall = unregisterCall,
                                onBytesDelta = { delta ->
                                    val nowBytes = totalDownloaded.addAndGet(delta)
                                    onBytesDelta(delta)
                                    val est = if (initialEstTotal > 0L) maxOf(initialEstTotal, nowBytes) else -1L
                                    onProgressEstimate(nowBytes, est)
                                },
                                onCachedBytesRecovered = { cached ->
                                    val nowBytes = totalDownloaded.addAndGet(cached)
                                    val est = if (initialEstTotal > 0L) maxOf(initialEstTotal, nowBytes) else -1L
                                    onProgressEstimate(nowBytes, est)
                                }
                            )
                        }
                    }
                }
                val aJob = chosenAudio?.let { rep ->
                    async(Dispatchers.IO) {
                        if (audioOutFile.exists() && audioOutFile.length() > 0L) {
                            val nowBytes = totalDownloaded.addAndGet(audioOutFile.length())
                            val est = if (initialEstTotal > 0L) maxOf(initialEstTotal, nowBytes) else -1L
                            onProgressEstimate(nowBytes, est)
                        } else {
                            downloadRepresentation(
                                rep = rep,
                                destFile = audioOutFile,
                                userAgent = userAgent,
                                referer = referer,
                                cookieHeader = cookieHeader,
                                workers = audioWorkers,
                                retries = retries,
                                registerCall = registerCall,
                                unregisterCall = unregisterCall,
                                onBytesDelta = { delta ->
                                    val nowBytes = totalDownloaded.addAndGet(delta)
                                    onBytesDelta(delta)
                                    val est = if (initialEstTotal > 0L) maxOf(initialEstTotal, nowBytes) else -1L
                                    onProgressEstimate(nowBytes, est)
                                },
                                onCachedBytesRecovered = { cached ->
                                    val nowBytes = totalDownloaded.addAndGet(cached)
                                    val est = if (initialEstTotal > 0L) maxOf(initialEstTotal, nowBytes) else -1L
                                    onProgressEstimate(nowBytes, est)
                                }
                            )
                        }
                    }
                }
                vJob?.await()
                aJob?.await()
            }

            onMuxingStarted()
            val container = selection?.outputContainer?.lowercase()?.ifBlank {
                if (audioOnly) "m4a" else "mp4"
            } ?: if (audioOnly) "m4a" else "mp4"

            val finalBytes = when {
                chosenVideo != null && chosenAudio != null -> {
                    muxer.muxVideoAndAudio(
                        videoFile = videoOutFile,
                        audioFile = audioOutFile,
                        outputFile = outputFile,
                        outputContainer = container,
                        taskId = taskId
                    )
                }
                chosenVideo != null -> {
                    muxer.remuxToContainer(
                        inputFile = videoOutFile,
                        outputFile = outputFile,
                        outputContainer = container,
                        taskId = taskId
                    )
                }
                else -> {
                    muxer.extractAudio(
                        inputFile = audioOutFile,
                        outputFile = outputFile,
                        outputFormat = container,
                        taskId = taskId
                    )
                }
            }
            onProgressEstimate(finalBytes, finalBytes)
            completed = true
            finalBytes
        } finally {
            // Preserve resumable cached segments across pauses/drops when taskId > 0
            if (completed || taskId <= 0L) {
                tempDir.deleteRecursively()
            }
        }
    }

    private suspend fun downloadRepresentation(
        rep: DashRepresentation,
        destFile: File,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        workers: Int,
        retries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit,
        onCachedBytesRecovered: (Long) -> Unit = {}
    ) {
        val (initUrl, segmentJobs) = buildSegmentPlan(rep)

        // Single-file BaseURL DASH (e.g., SegmentBase) -> high-speed parallel HTTP Byte-Range chunks!
        if (rep.isSingleFileBaseUrl && segmentJobs.size == 1 && initUrl.isBlank()) {
            val tmpDest = File(destFile.parentFile, "${destFile.name}.downloading")
            try {
                downloadSingleFileParallel(
                    url = segmentJobs.first().url,
                    destFile = tmpDest,
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader,
                    workers = workers,
                    retries = retries,
                    registerCall = registerCall,
                    unregisterCall = unregisterCall,
                    onBytesDelta = onBytesDelta
                )
                if (destFile.exists()) destFile.delete()
                if (!tmpDest.renameTo(destFile)) {
                    tmpDest.copyTo(destFile, overwrite = true)
                    tmpDest.delete()
                }
            } catch (t: Throwable) {
                runCatching { tmpDest.delete() }
                throw t
            }
            return
        }

        if (segmentJobs.isEmpty()) {
            throw IllegalStateException("DASH representation '${rep.id}' has no downloadable segments")
        }

        val safeRepId = rep.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "track" }
        val trackDir = File(destFile.parentFile, "rep_${rep.contentType}_$safeRepId").apply { mkdirs() }
        val initFile = if (initUrl.isNotBlank()) {
            val f = File(trackDir, "init.seg")
            if (f.exists() && f.length() > 0L) {
                onCachedBytesRecovered(f.length())
            } else {
                val tmp = File(trackDir, "init.seg.tmp")
                try {
                    streamSegmentToFile(initUrl, -1L, -1L, tmp, userAgent, referer, cookieHeader, retries, registerCall, unregisterCall, onBytesDelta)
                    if (!tmp.renameTo(f)) {
                        tmp.copyTo(f, overwrite = true)
                        tmp.delete()
                    }
                } catch (t: Throwable) {
                    runCatching { tmp.delete() }
                    throw t
                }
            }
            f
        } else null

        val channel = Channel<DashSegmentJob>(Channel.UNLIMITED)
        var pendingCount = 0
        var recoveredBytes = 0L
        for (job in segmentJobs) {
            val segFile = File(trackDir, "s_${job.index.toString().padStart(6, '0')}.seg")
            if (segFile.exists() && segFile.length() > 0L) {
                recoveredBytes += segFile.length()
            } else {
                channel.trySend(job)
                pendingCount++
            }
        }
        channel.close()
        if (recoveredBytes > 0L) onCachedBytesRecovered(recoveredBytes)

        if (pendingCount > 0) {
            val workerCount = workers.coerceIn(2, 24).coerceAtMost(pendingCount)
            coroutineScope {
                (0 until workerCount).map {
                    async(Dispatchers.IO) {
                        for (job in channel) {
                            coroutineContext.ensureActive()
                            val segFile = File(trackDir, "s_${job.index.toString().padStart(6, '0')}.seg")
                            val tmpFile = File(trackDir, "s_${job.index.toString().padStart(6, '0')}.seg.tmp")
                            try {
                                streamSegmentToFile(
                                    url = job.url,
                                    rangeStart = job.rangeStart,
                                    rangeEnd = job.rangeEnd,
                                    destFile = tmpFile,
                                    userAgent = userAgent,
                                    referer = referer,
                                    cookieHeader = cookieHeader,
                                    retries = retries,
                                    registerCall = registerCall,
                                    unregisterCall = unregisterCall,
                                    onBytesDelta = onBytesDelta
                                )
                                if (!tmpFile.renameTo(segFile)) {
                                    tmpFile.copyTo(segFile, overwrite = true)
                                    tmpFile.delete()
                                }
                            } catch (t: Throwable) {
                                runCatching { tmpFile.delete() }
                                throw t
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        val assembling = File(destFile.parentFile, "${destFile.name}.assembling")
        try {
            FileOutputStream(assembling).use { out ->
                val buf = ByteArray(256 * 1024)
                if (initFile != null && initFile.exists()) {
                    copyFileToStream(initFile, out, buf)
                }
                for (i in segmentJobs.indices) {
                    coroutineContext.ensureActive()
                    val segFile = File(trackDir, "s_${i.toString().padStart(6, '0')}.seg")
                    if (!segFile.exists()) throw IllegalStateException("Missing DASH segment #$i")
                    copyFileToStream(segFile, out, buf)
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!assembling.renameTo(destFile)) {
                assembling.copyTo(destFile, overwrite = true)
                assembling.delete()
            }
            trackDir.deleteRecursively()
        } catch (t: Throwable) {
            runCatching { assembling.delete() }
            throw t
        }
    }

    private suspend fun downloadSingleFileParallel(
        url: String,
        destFile: File,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        workers: Int,
        retries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit
    ) {
        // Probe length via Range: bytes=0-0
        var totalLen = -1L
        var supportsRange = false
        val probeReq = buildRequest(url, userAgent, referer, cookieHeader).header("Range", "bytes=0-0").build()
        val probeCall = manifestClient.newCall(probeReq)
        registerCall(probeCall)
        var probeAcceptedRange = false
        try {
            probeCall.execute().use { resp ->
                if (resp.code == 206) {
                    probeAcceptedRange = true
                    supportsRange = true
                    totalLen = resp.header("Content-Range")?.substringAfter('/', "")?.trim()?.toLongOrNull() ?: -1L
                } else if (resp.isSuccessful) {
                    totalLen = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                }
            }
        } finally {
            if (!probeAcceptedRange) runCatching { probeCall.cancel() }
            unregisterCall(probeCall)
        }

        if (!supportsRange || totalLen < 512 * 1024L) {
            streamSegmentToFile(url, -1L, -1L, destFile, userAgent, referer, cookieHeader, retries, registerCall, unregisterCall, onBytesDelta)
            return
        }

        RandomAccessFile(destFile, "rw").use { it.setLength(totalLen) }
        val chunkCount = workers.coerceIn(2, 16)
        val chunkSize = totalLen / chunkCount
        val ranges = (0 until chunkCount).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == chunkCount - 1) totalLen - 1L else ((idx + 1) * chunkSize) - 1L
            start to end
        }

        try {
            coroutineScope {
                ranges.map { (start, end) ->
                    async(Dispatchers.IO) {
                        downloadByteRangeIntoFile(
                            url = url,
                            destFile = destFile,
                            start = start,
                            end = end,
                            userAgent = userAgent,
                            referer = referer,
                            cookieHeader = cookieHeader,
                            retries = retries,
                            registerCall = registerCall,
                            unregisterCall = unregisterCall,
                            onBytesDelta = onBytesDelta
                        )
                    }
                }.awaitAll()
            }
        } catch (_: RangeRejectedException) {
            // Server returned HTTP 200 instead of 206 mid-download — cleanly fall back to sequential stream
            runCatching { destFile.delete() }
            streamSegmentToFile(url, -1L, -1L, destFile, userAgent, referer, cookieHeader, retries, registerCall, unregisterCall, onBytesDelta)
        }
    }

    private suspend fun downloadByteRangeIntoFile(
        url: String,
        destFile: File,
        start: Long,
        end: Long,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        retries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit
    ) {
        var current = start
        var attempt = 0
        while (current <= end) {
            coroutineContext.ensureActive()
            val req = buildRequest(url, userAgent, referer, cookieHeader)
                .header("Range", "bytes=$current-$end")
                .build()
            val call = turboClient.newCall(req)
            registerCall(call)
            var abortSocket = false
            try {
                call.execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        abortSocket = true
                        val retryAfterMs = resp.header("Retry-After")?.trim()?.toLongOrNull()
                            ?.coerceIn(1L, 12L)?.times(1000L)
                            ?: (900L * (attempt + 1))
                        throw RateLimitBackoffException(resp.code, retryAfterMs)
                    }
                    if (resp.code == 200) {
                        // NEVER write HTTP 200 offset-0 bytes into a non-zero offset!
                        abortSocket = true
                        throw RangeRejectedException()
                    }
                    if (resp.code != 206) {
                        throw IllegalStateException("DASH range HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty DASH range body")
                    val buf = ByteArray(256 * 1024)
                    RandomAccessFile(destFile, "rw").use { raf ->
                        raf.seek(current)
                        val input = body.byteStream()
                        while (current <= end) {
                            coroutineContext.ensureActive()
                            val toRead = minOf(buf.size.toLong(), end - current + 1L).toInt()
                            val r = input.read(buf, 0, toRead)
                            if (r <= 0) break
                            limiter.acquire(r)
                            raf.write(buf, 0, r)
                            current += r
                            onBytesDelta(r.toLong())
                        }
                    }
                }
                if (current > end) return
                throw IllegalStateException("DASH range ended early")
            } catch (ce: CancellationException) {
                throw ce
            } catch (rr: RangeRejectedException) {
                throw rr
            } catch (rl: RateLimitBackoffException) {
                if (attempt >= retries) throw IllegalStateException("DASH server throttled (HTTP ${rl.httpCode})")
                attempt++
                delay(rl.delayMs)
            } catch (t: Throwable) {
                if (attempt >= retries) throw t
                attempt++
                delay(450L * attempt)
            } finally {
                if (abortSocket) runCatching { call.cancel() }
                unregisterCall(call)
            }
        }
    }

    private fun buildSegmentPlan(rep: DashRepresentation): Pair<String, List<DashSegmentJob>> {
        if (rep.segmentList != null && rep.segmentList.segmentUrls.isNotEmpty()) {
            val init = rep.segmentList.initUrl.takeIf { it.isNotBlank() }?.let { resolveSafeUri(rep.baseUrl, it) }.orEmpty()
            val jobs = rep.segmentList.segmentUrls.take(MAX_SEGMENTS).mapIndexed { idx, rel ->
                DashSegmentJob(index = idx, url = resolveSafeUri(rep.baseUrl, rel))
            }
            return init to jobs
        }

        val tpl = rep.segmentTemplate
        if (tpl != null && tpl.media.isNotBlank()) {
            val effStartNumber = tpl.startNumber ?: 1L
            val effTimescale = (tpl.timescale ?: 1L).coerceAtLeast(1L)
            val effDuration = tpl.duration ?: 0L
            val init = if (tpl.initialization.isNotBlank()) {
                val expanded = expandTemplate(tpl.initialization, rep.id, rep.bandwidth, effStartNumber, 0L)
                resolveSafeUri(rep.baseUrl, expanded)
            } else ""

            val jobs = mutableListOf<DashSegmentJob>()
            if (tpl.timeline.isNotEmpty()) {
                var currentTime = 0L
                var segNum = effStartNumber
                for (entry in tpl.timeline) {
                    if (entry.t != null) currentTime = entry.t
                    val repeatCount = entry.r.coerceAtLeast(0).coerceAtMost(MAX_SEGMENTS)
                    for (step in 0..repeatCount) {
                        if (jobs.size >= MAX_SEGMENTS) break
                        val expanded = expandTemplate(tpl.media, rep.id, rep.bandwidth, segNum, currentTime)
                        jobs.add(DashSegmentJob(index = jobs.size, url = resolveSafeUri(rep.baseUrl, expanded)))
                        currentTime += entry.d
                        segNum++
                    }
                    if (jobs.size >= MAX_SEGMENTS) break
                }
            } else if (effDuration > 0L && rep.durationSeconds > 0.0) {
                val segDurationSec = effDuration.toDouble() / effTimescale.toDouble()
                val count = ceil(rep.durationSeconds / segDurationSec).toInt().coerceIn(1, MAX_SEGMENTS)
                for (i in 0 until count) {
                    val number = effStartNumber + i
                    val time = i * effDuration
                    val expanded = expandTemplate(tpl.media, rep.id, rep.bandwidth, number, time)
                    jobs.add(DashSegmentJob(index = i, url = resolveSafeUri(rep.baseUrl, expanded)))
                }
            }
            return init to jobs
        }

        // Single-file BaseURL representation
        return "" to listOf(DashSegmentJob(index = 0, url = resolveSafeUri(rep.baseUrl, rep.baseUrl)))
    }

    private fun parseMpd(mpdUrl: String, xml: String): ParsedMpd {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        var mpdDurationSec = -1.0
        var isLive = false
        var isDrmProtected = false
        var mpdBaseUrl = mpdUrl

        var periodBaseUrl = ""
        var periodDurationSec = -1.0

        var inAdaptationSet = false
        var adaptMime = ""
        var adaptContentType = ""
        var adaptLang = ""
        var adaptCodecs = ""
        var adaptFrameRate = ""
        var adaptBaseUrl = ""
        var adaptTemplate: SegmentTemplateSpec? = null
        var adaptList: SegmentListSpec? = null
        var adaptChannels = ""

        var inRepresentation = false
        var repId = ""
        var repMime = ""
        var repCodecs = ""
        var repWidth = 0
        var repHeight = 0
        var repFrameRate = ""
        var repBandwidth = 0L
        var repBaseUrl = ""
        var repHasExplicitBaseUrl = false
        var repTemplate: SegmentTemplateSpec? = null
        var repList: SegmentListSpec? = null
        var repChannels = ""

        var activeTemplate: SegmentTemplateSpec? = null
        var activeTimeline = mutableListOf<TimelineEntry>()
        var inSegmentTimeline = false
        var activeListInit = ""
        var activeListUrls = mutableListOf<String>()
        var inSegmentList = false
        var inBaseUrl = false
        var currentPeriodCount = 0

        val reps = mutableListOf<DashRepresentation>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':')
                    when (tag) {
                        "MPD" -> {
                            val durAttr = parser.getAttributeValue(null, "mediaPresentationDuration")
                            mpdDurationSec = parseIsoDuration(durAttr)
                            val typeAttr = parser.getAttributeValue(null, "type")
                            isLive = typeAttr.equals("dynamic", ignoreCase = true)
                        }
                        "Period" -> {
                            currentPeriodCount++
                            periodBaseUrl = ""
                            periodDurationSec = parseIsoDuration(parser.getAttributeValue(null, "duration"))
                        }
                        "ContentProtection" -> {
                            val scheme = parser.getAttributeValue(null, "schemeIdUri").orEmpty().lowercase()
                            if (scheme.contains("edef8ba9") || scheme.contains("9a04f079") ||
                                scheme.contains("mp4protection") || scheme.contains("cenc") || scheme.contains("widevine")
                            ) {
                                isDrmProtected = true
                            }
                        }
                        "BaseURL" -> inBaseUrl = true
                        "AdaptationSet" -> {
                            inAdaptationSet = true
                            adaptMime = parser.getAttributeValue(null, "mimeType").orEmpty()
                            adaptContentType = parser.getAttributeValue(null, "contentType").orEmpty()
                            adaptLang = parser.getAttributeValue(null, "lang").orEmpty()
                            adaptCodecs = parser.getAttributeValue(null, "codecs").orEmpty()
                            adaptFrameRate = parser.getAttributeValue(null, "frameRate").orEmpty()
                            adaptBaseUrl = ""
                            adaptTemplate = null
                            adaptList = null
                            adaptChannels = ""
                        }
                        "AudioChannelConfiguration" -> {
                            val ch = parser.getAttributeValue(null, "value").orEmpty()
                            if (inRepresentation) repChannels = ch else if (inAdaptationSet) adaptChannels = ch
                        }
                        "Representation" -> {
                            inRepresentation = true
                            repId = parser.getAttributeValue(null, "id").orEmpty().ifBlank { "rep_${reps.size}" }
                            repMime = parser.getAttributeValue(null, "mimeType").orEmpty()
                            repCodecs = parser.getAttributeValue(null, "codecs").orEmpty()
                            repWidth = parser.getAttributeValue(null, "width")?.toIntOrNull() ?: 0
                            repHeight = parser.getAttributeValue(null, "height")?.toIntOrNull() ?: 0
                            repFrameRate = parser.getAttributeValue(null, "frameRate").orEmpty()
                            repBandwidth = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                            repBaseUrl = ""
                            repHasExplicitBaseUrl = false
                            repTemplate = null
                            repList = null
                            repChannels = ""
                        }
                        "SegmentTemplate" -> {
                            activeTimeline = mutableListOf()
                            activeTemplate = SegmentTemplateSpec(
                                media = parser.getAttributeValue(null, "media").orEmpty(),
                                initialization = parser.getAttributeValue(null, "initialization").orEmpty(),
                                timescale = parser.getAttributeValue(null, "timescale")?.toLongOrNull()?.coerceAtLeast(1L),
                                duration = parser.getAttributeValue(null, "duration")?.toLongOrNull(),
                                startNumber = parser.getAttributeValue(null, "startNumber")?.toLongOrNull()
                            )
                        }
                        "SegmentTimeline" -> inSegmentTimeline = true
                        "S" -> if (inSegmentTimeline) {
                            val t = parser.getAttributeValue(null, "t")?.toLongOrNull()
                            val d = parser.getAttributeValue(null, "d")?.toLongOrNull() ?: 0L
                            val r = parser.getAttributeValue(null, "r")?.toIntOrNull() ?: 0
                            if (d > 0L) activeTimeline.add(TimelineEntry(t, d, r))
                        }
                        "SegmentList" -> {
                            inSegmentList = true
                            activeListInit = ""
                            activeListUrls = mutableListOf()
                        }
                        "Initialization" -> if (inSegmentList) {
                            activeListInit = parser.getAttributeValue(null, "sourceURL").orEmpty()
                        }
                        "SegmentURL" -> if (inSegmentList) {
                            val m = parser.getAttributeValue(null, "media").orEmpty()
                            if (m.isNotBlank()) activeListUrls.add(m)
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inBaseUrl) {
                        val text = parser.text?.trim().orEmpty()
                        if (text.isNotBlank()) {
                            when {
                                inRepresentation -> {
                                    repBaseUrl = text
                                    repHasExplicitBaseUrl = true
                                }
                                inAdaptationSet -> adaptBaseUrl = text
                                currentPeriodCount > 0 -> periodBaseUrl = text
                                else -> mpdBaseUrl = resolveSafeUri(mpdUrl, text)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.substringAfter(':')
                    when (tag) {
                        "BaseURL" -> inBaseUrl = false
                        "SegmentTimeline" -> inSegmentTimeline = false
                        "SegmentTemplate" -> {
                            val finished = activeTemplate?.copy(timeline = activeTimeline.toList())
                            if (inRepresentation) repTemplate = finished else if (inAdaptationSet) adaptTemplate = finished
                            activeTemplate = null
                        }
                        "SegmentList" -> {
                            inSegmentList = false
                            val finished = SegmentListSpec(activeListInit, activeListUrls.toList())
                            if (inRepresentation) repList = finished else if (inAdaptationSet) adaptList = finished
                        }
                        "Representation" -> {
                            if (currentPeriodCount <= 1) {
                                val effMime = repMime.ifBlank { adaptMime }.lowercase()
                                val effType = when {
                                    adaptContentType.equals("video", true) || effMime.startsWith("video/") -> "video"
                                    adaptContentType.equals("audio", true) || effMime.startsWith("audio/") -> "audio"
                                    else -> ""
                                }
                                if (effType == "video" || effType == "audio") {
                                    var resolvedBase = mpdBaseUrl
                                    if (periodBaseUrl.isNotBlank()) resolvedBase = resolveSafeUri(resolvedBase, periodBaseUrl)
                                    if (adaptBaseUrl.isNotBlank()) resolvedBase = resolveSafeUri(resolvedBase, adaptBaseUrl)
                                    if (repBaseUrl.isNotBlank()) resolvedBase = resolveSafeUri(resolvedBase, repBaseUrl)

                                    val mergedTemplate = mergeTemplates(adaptTemplate, repTemplate)
                                    val mergedList = repList ?: adaptList
                                    val effDur = if (mpdDurationSec > 0.0) mpdDurationSec else periodDurationSec

                                    reps.add(
                                        DashRepresentation(
                                            id = repId,
                                            contentType = effType,
                                            mimeType = effMime,
                                            codecs = repCodecs.ifBlank { adaptCodecs },
                                            width = repWidth,
                                            height = repHeight,
                                            fps = parseFrameRate(repFrameRate.ifBlank { adaptFrameRate }),
                                            bandwidth = repBandwidth,
                                            lang = adaptLang,
                                            channels = repChannels.ifBlank { adaptChannels },
                                            baseUrl = resolvedBase,
                                            segmentTemplate = mergedTemplate,
                                            segmentList = mergedList,
                                            isSingleFileBaseUrl = mergedTemplate == null && mergedList == null && repHasExplicitBaseUrl,
                                            durationSeconds = effDur
                                        )
                                    )
                                }
                            }
                            inRepresentation = false
                        }
                        "AdaptationSet" -> inAdaptationSet = false
                    }
                }
            }
            event = parser.next()
        }

        val finalDuration = if (mpdDurationSec > 0.0) mpdDurationSec else periodDurationSec
        return ParsedMpd(
            durationSeconds = finalDuration,
            isLive = isLive,
            isDrmProtected = isDrmProtected,
            representations = reps
        )
    }

    private fun mergeTemplates(parent: SegmentTemplateSpec?, child: SegmentTemplateSpec?): SegmentTemplateSpec? {
        if (parent == null) return child
        if (child == null) return parent
        return SegmentTemplateSpec(
            media = child.media.ifBlank { parent.media },
            initialization = child.initialization.ifBlank { parent.initialization },
            timescale = child.timescale ?: parent.timescale,
            duration = child.duration ?: parent.duration,
            startNumber = child.startNumber ?: parent.startNumber,
            timeline = child.timeline.ifEmpty { parent.timeline }
        )
    }

    private fun expandTemplate(
        template: String,
        repId: String,
        bandwidth: Long,
        number: Long,
        time: Long
    ): String {
        var out = template
            .replace("$$", "\u0000")
            .replace("\$RepresentationID$", repId)
            .replace("\$Bandwidth$", bandwidth.toString())
            .replace("\$Number$", number.toString())
            .replace("\$Time$", time.toString())

        // Handle printf-style padded identifiers such as $Number%04d$ or $Time%06d$
        out = Regex("""\$(Number|Time|Bandwidth)%0(\d+)d\$""").replace(out) { m ->
            val kind = m.groupValues[1]
            val width = m.groupValues[2].toIntOrNull()?.coerceIn(1, 16) ?: 1
            val value = when (kind) {
                "Number" -> number
                "Time" -> time
                else -> bandwidth
            }
            value.toString().padStart(width, '0')
        }
        return out.replace("\u0000", "$")
    }

    private fun fetchManifestText(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ): String {
        require(ArticleExtractor.isSafeHttpUrl(url)) { "Only HTTP and HTTPS DASH links are supported" }
        val call = manifestClient.newCall(buildRequest(url, userAgent, referer, cookieHeader).build())
        registerCall(call)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("DASH manifest HTTP ${resp.code}")
                val body = resp.body ?: throw IllegalStateException("Empty DASH manifest")
                val bytes = body.byteStream().use { it.readNBytes(MAX_MANIFEST_BYTES) }
                return String(bytes, Charsets.UTF_8)
            }
        } finally {
            unregisterCall(call)
        }
    }

    private suspend fun streamSegmentToFile(
        url: String,
        rangeStart: Long,
        rangeEnd: Long,
        destFile: File,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        retries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit
    ): Long {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            val reqBuilder = buildRequest(url, userAgent, referer, cookieHeader)
            if (rangeStart >= 0L && rangeEnd >= rangeStart) {
                reqBuilder.header("Range", "bytes=$rangeStart-$rangeEnd")
            }
            val call = turboClient.newCall(reqBuilder.build())
            registerCall(call)
            try {
                call.execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        val retryAfterMs = resp.header("Retry-After")?.trim()?.toLongOrNull()
                            ?.coerceIn(1L, 12L)?.times(1000L)
                            ?: (900L * (attempt + 1))
                        throw RateLimitBackoffException(resp.code, retryAfterMs)
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IllegalStateException("DASH segment HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty DASH segment")
                    var total = 0L
                    val buf = ByteArray(128 * 1024)
                    FileOutputStream(destFile).use { out ->
                        val input = body.byteStream()
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            limiter.acquire(read)
                            out.write(buf, 0, read)
                            total += read
                            onBytesDelta(read.toLong())
                        }
                    }
                    return total
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (rl: RateLimitBackoffException) {
                if (attempt >= retries) throw IllegalStateException("DASH server throttled (HTTP ${rl.httpCode})")
                attempt++
                delay(rl.delayMs)
            } catch (t: Throwable) {
                if (attempt >= retries) throw t
                attempt++
                delay(450L * attempt)
            } finally {
                unregisterCall(call)
            }
        }
    }

    private fun copyFileToStream(src: File, out: FileOutputStream, buf: ByteArray) {
        val len = src.length()
        if (len <= 0L) return
        val copied = runCatching {
            val outCh = out.channel
            var pos = 0L
            FileInputStream(src).channel.use { inCh ->
                while (pos < len) {
                    val transferred = inCh.transferTo(pos, len - pos, outCh)
                    if (transferred <= 0L) break
                    pos += transferred
                }
            }
            pos >= len
        }.getOrDefault(false)
        if (!copied) {
            src.inputStream().use { inp ->
                while (true) {
                    val r = inp.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                }
            }
        }
    }

    private fun buildRequest(url: String, userAgent: String, referer: String, cookieHeader: String): Request.Builder {
        return Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .header("Connection", "keep-alive")
            .apply {
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
    }

    private fun resolveSafeUri(baseUrl: String, relative: String): String {
        val resolved = runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)
        require(ArticleExtractor.isSafeHttpUrl(resolved)) { "Unsupported DASH segment URI scheme" }
        return resolved
    }

    companion object {
        private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
        private const val MAX_SEGMENTS = 10_000

        fun parseIsoDuration(raw: String?): Double {
            if (raw.isNullOrBlank()) return -1.0
            val m = Regex("""^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$""").matchEntire(raw.trim())
                ?: return -1.0
            val days = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val hours = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val mins = m.groupValues[3].toDoubleOrNull() ?: 0.0
            val secs = m.groupValues[4].toDoubleOrNull() ?: 0.0
            val total = days * 86400.0 + hours * 3600.0 + mins * 60.0 + secs
            return if (total > 0.0) total else -1.0
        }

        fun parseFrameRate(raw: String): Float {
            if (raw.isBlank()) return 0f
            if (raw.contains('/')) {
                val num = raw.substringBefore('/').toFloatOrNull() ?: return 0f
                val den = raw.substringAfter('/').toFloatOrNull()?.takeIf { it > 0f } ?: 1f
                return num / den
            }
            return raw.toFloatOrNull() ?: 0f
        }

        fun estimateBytes(durationSeconds: Double, bandwidthBps: Long): Long {
            if (durationSeconds <= 0.0 || bandwidthBps <= 0L) return -1L
            return ((durationSeconds * bandwidthBps.toDouble()) / 8.0).toLong()
        }

        fun buildVideoLabel(width: Int, height: Int, fps: Float, bandwidthBps: Long): String {
            val resPart = when {
                height >= 2160 || width >= 3840 -> "${height.coerceAtLeast(2160)}p 4K"
                height >= 1440 -> "${height}p QHD"
                height > 0 -> "${height}p"
                bandwidthBps > 0L -> "${bandwidthBps / 1000L} kbps"
                else -> "Best Video"
            }
            val fpsPart = if (fps >= 48f) "${fps.toInt()}" else ""
            return if (fpsPart.isNotEmpty() && resPart.contains('p')) {
                resPart.replace("p", "p$fpsPart")
            } else {
                resPart
            }
        }

        fun friendlyCodecBadge(codecs: String, mimeType: String): String {
            val c = codecs.lowercase()
            return when {
                c.contains("av01") -> "AV1"
                c.contains("hvc1") || c.contains("hev1") || c.contains("hevc") -> "HEVC"
                c.contains("vp09") || c.contains("vp9") -> "VP9"
                c.contains("avc1") || c.contains("avc3") || c.contains("h264") -> "H.264"
                c.contains("ec-3") || c.contains("ec3") -> "Dolby DD+"
                c.contains("ac-3") || c.contains("ac3") -> "AC-3"
                c.contains("opus") -> "Opus"
                c.contains("mp4a") || c.contains("aac") -> "AAC"
                c.contains("flac") -> "FLAC"
                mimeType.contains("webm", true) -> "WebM"
                mimeType.contains("mp4", true) -> "MP4"
                else -> ""
            }
        }

        fun codecRank(codecs: String): Int {
            val c = codecs.lowercase()
            return when {
                c.contains("av01") -> 4
                c.contains("hvc1") || c.contains("hev1") -> 3
                c.contains("vp09") || c.contains("vp9") -> 2
                c.contains("avc1") || c.contains("avc3") -> 1
                else -> 0
            }
        }

        fun audioCodecRank(codecs: String): Int {
            val c = codecs.lowercase()
            return when {
                c.contains("flac") -> 5
                c.contains("ec-3") -> 4
                c.contains("opus") -> 3
                c.contains("mp4a") || c.contains("aac") -> 2
                c.contains("ac-3") -> 1
                else -> 0
            }
        }
    }
}
