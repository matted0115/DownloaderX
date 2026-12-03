package dev.velox.downloader.engine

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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToLong

/**
 * High-Speed Adaptive HLS (.m3u8) Inspector & Parallel Downloader:
 * - Parses master playlists into full StreamManifestInfo (all video resolutions, FPS, codecs,
 *   separate #EXT-X-MEDIA:TYPE=AUDIO renditions, #EXTINF duration, estimated file sizes, DRM checks)
 * - Supports #EXT-X-MAP (fMP4 init), #EXT-X-BYTERANGE, and AES-128 segment decryption
 * - Downloads video & separate audio renditions simultaneously across parallel HTTP/1.1 TCP sockets
 * - Losslessly remuxes/combines into clean fast-start MP4 / MKV / WebM / M4A via MediaMuxerEngine
 */
class HlsDownloader(
    private val manifestClient: OkHttpClient,
    private val turboClient: OkHttpClient,
    private val limiter: TokenBucketLimiter,
    private val muxer: MediaMuxerEngine
) {

    class LiveHlsPlaylistException(val mediaUrl: String) :
        IllegalStateException("Live HLS stream detected — switching to live recorder")

    private data class HlsKeySpec(
        val keyUri: String,
        val explicitIv: ByteArray?
    )

    private data class ByteRangeSpec(
        val start: Long,
        val end: Long
    )

    private data class HlsSegmentSpec(
        val index: Int,
        val sequenceNumber: Long,
        val url: String,
        val keySpec: HlsKeySpec?,
        val byteRange: ByteRangeSpec? = null
    )

    private data class ParsedMediaPlaylist(
        val initMapUrl: String?,
        val initMapByteRange: ByteRangeSpec?,
        val segments: List<HlsSegmentSpec>,
        val totalDurationSeconds: Double,
        val hasEndList: Boolean,
        val isLowLatency: Boolean,
        val isDrmProtected: Boolean
    )

    private data class ParsedMasterPlaylist(
        val videoVariants: List<StreamVideoVariant>,
        val audioTracks: List<StreamAudioTrack>
    )

    suspend fun inspectPlaylist(
        playlistUrl: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Result<StreamManifestInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val text = fetchText(playlistUrl, userAgent, referer, cookieHeader, {}, {})
            val baseTitle = UrlParser.extractFileName(playlistUrl, null, "video/mp4")
                .substringBeforeLast('.')
                .ifBlank { "hls_video" }

            if (text.contains("#EXT-X-STREAM-INF")) {
                val master = parseMasterPlaylist(playlistUrl, text)
                // Probe the top variant playlist for accurate duration, LL-HLS, live status, and DRM check
                var durationSeconds = -1.0
                var isLive = false
                var isLowLatency = text.contains("#EXT-X-PART-INF") || text.contains("#EXT-X-SERVER-CONTROL")
                var isDrm = false
                val probeUrl = master.videoVariants.firstOrNull()?.mediaUrl
                    ?: master.audioTracks.firstOrNull()?.mediaUrl
                if (!probeUrl.isNullOrBlank()) {
                    runCatching {
                        val variantText = fetchText(probeUrl, userAgent, referer, cookieHeader, {}, {})
                        val parsedMedia = parseMediaPlaylist(probeUrl, variantText)
                        if (parsedMedia.totalDurationSeconds > 0.0) {
                            durationSeconds = parsedMedia.totalDurationSeconds
                        }
                        isLive = !parsedMedia.hasEndList && parsedMedia.segments.isNotEmpty()
                        isLowLatency = isLowLatency || parsedMedia.isLowLatency
                        isDrm = parsedMedia.isDrmProtected
                    }
                }

                val enrichedVideos = master.videoVariants.map { v ->
                    v.copy(estimatedBytes = estimateBytes(durationSeconds, v.bandwidthBps))
                }
                val enrichedAudios = master.audioTracks.map { a ->
                    a.copy(estimatedBytes = estimateBytes(durationSeconds, a.bandwidthBps))
                }

                StreamManifestInfo(
                    sourceUrl = playlistUrl,
                    protocol = if (isLowLatency) StreamProtocol.LL_HLS else StreamProtocol.HLS,
                    suggestedTitle = baseTitle,
                    durationSeconds = durationSeconds,
                    videoVariants = enrichedVideos,
                    audioTracks = enrichedAudios,
                    isLive = isLive,
                    isLowLatency = isLowLatency,
                    isDrmProtected = isDrm,
                    fileTypeLabel = if (isLowLatency) "Low-Latency HLS Stream" else "HLS Media Stream",
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader
                )
            } else {
                val media = parseMediaPlaylist(playlistUrl, text)
                val variant = StreamVideoVariant(
                    id = "hls_direct_0",
                    label = if (media.isLowLatency) {
                        "LL-HLS Original (${media.segments.size} parts/segs)"
                    } else {
                        "Original Stream (${media.segments.size} segments)"
                    },
                    mediaUrl = playlistUrl,
                    mimeType = "video/mp4",
                    hasEmbeddedAudio = true
                )
                StreamManifestInfo(
                    sourceUrl = playlistUrl,
                    protocol = if (media.isLowLatency) StreamProtocol.LL_HLS else StreamProtocol.HLS,
                    suggestedTitle = baseTitle,
                    durationSeconds = media.totalDurationSeconds.takeIf { it > 0.0 } ?: -1.0,
                    videoVariants = listOf(variant),
                    audioTracks = emptyList(),
                    isLive = !media.hasEndList && media.segments.isNotEmpty(),
                    isLowLatency = media.isLowLatency,
                    isDrmProtected = media.isDrmProtected,
                    fileTypeLabel = if (media.isLowLatency) "Low-Latency HLS Stream" else "HLS Media Stream",
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader
                )
            }
        }
    }

    suspend fun downloadHlsStream(
        taskId: Long = 0L,
        playlistUrl: String,
        outputFile: File,
        selection: StreamSelectionSpec? = null,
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
        val outputContainer = selection?.outputContainer?.lowercase()?.ifBlank { "mp4" } ?: "mp4"
        val audioOnly = selection?.audioOnly == true

        // Resolve video & separate audio media playlist URLs
        var videoPlaylistUrl = selection?.videoMediaUrl.orEmpty()
        var audioPlaylistUrl = selection?.audioMediaUrl.orEmpty()

        if (videoPlaylistUrl.isBlank() && audioPlaylistUrl.isBlank()) {
            val rootText = fetchText(playlistUrl, userAgent, referer, cookieHeader, registerCall, unregisterCall)
            if (rootText.contains("#EXT-X-STREAM-INF")) {
                val master = parseMasterPlaylist(playlistUrl, rootText)
                val chosenVideo = if (selection != null && selection.videoVariantId.isNotBlank()) {
                    master.videoVariants.firstOrNull { it.id == selection.videoVariantId }
                        ?: master.videoVariants.firstOrNull()
                } else {
                    master.videoVariants.firstOrNull()
                }
                val chosenAudio = if (selection != null && selection.audioTrackId.isNotBlank()) {
                    master.audioTracks.firstOrNull { it.id == selection.audioTrackId }
                } else if (chosenVideo != null && chosenVideo.audioGroupId.isNotBlank()) {
                    master.audioTracks.firstOrNull { it.groupId == chosenVideo.audioGroupId && it.isDefault }
                        ?: master.audioTracks.firstOrNull { it.groupId == chosenVideo.audioGroupId }
                } else {
                    null
                }
                videoPlaylistUrl = chosenVideo?.mediaUrl.orEmpty()
                audioPlaylistUrl = chosenAudio?.mediaUrl.orEmpty()
            } else {
                videoPlaylistUrl = playlistUrl
            }
        }

        if (audioOnly && audioPlaylistUrl.isBlank() && videoPlaylistUrl.isBlank()) {
            throw IllegalStateException("No playable HLS audio or video stream found")
        }
        if (!audioOnly && videoPlaylistUrl.isBlank()) {
            throw IllegalStateException("No playable video variant in HLS playlist")
        }

        val dirName = if (taskId > 0L) ".hls_task_$taskId" else ".hls_${System.currentTimeMillis()}"
        val tempDir = File(outputFile.parentFile, dirName).apply { mkdirs() }
        val totalDownloadedAtomic = AtomicLong(0L)
        val retries = if (autoRetry) 5 else 1
        var completed = false

        try {
            if (audioOnly && audioPlaylistUrl.isNotBlank()) {
                val audioRaw = File(tempDir, "audio_raw.dat")
                if (!audioRaw.exists() || audioRaw.length() <= 0L) {
                    downloadSingleMediaPlaylist(
                        mediaPlaylistUrl = audioPlaylistUrl,
                        destFile = audioRaw,
                        tempSubDir = File(tempDir, "audio_segs"),
                        userAgent = userAgent,
                        referer = referer,
                        cookieHeader = cookieHeader,
                        workers = maxParallelWorkers.coerceIn(4, 20),
                        retries = retries,
                        registerCall = registerCall,
                        unregisterCall = unregisterCall,
                        onBytesDelta = onBytesDelta,
                        onTrackProgress = { done, est -> onProgressEstimate(done, est) }
                    )
                }
                onMuxingStarted()
                val audioFormat = outputContainer.takeIf { it in setOf("m4a", "aac", "opus", "flac", "wav") } ?: "m4a"
                val result = muxer.extractAudio(audioRaw, outputFile, audioFormat, taskId = taskId)
                completed = true
                return@withContext result
            }

            if (audioOnly && videoPlaylistUrl.isNotBlank()) {
                val videoRaw = File(tempDir, "video_raw.dat")
                if (!videoRaw.exists() || videoRaw.length() <= 0L) {
                    downloadSingleMediaPlaylist(
                        mediaPlaylistUrl = videoPlaylistUrl,
                        destFile = videoRaw,
                        tempSubDir = File(tempDir, "video_segs"),
                        userAgent = userAgent,
                        referer = referer,
                        cookieHeader = cookieHeader,
                        workers = maxParallelWorkers.coerceIn(4, 20),
                        retries = retries,
                        registerCall = registerCall,
                        unregisterCall = unregisterCall,
                        onBytesDelta = onBytesDelta,
                        onTrackProgress = { done, est -> onProgressEstimate(done, est) }
                    )
                }
                onMuxingStarted()
                val audioFormat = outputContainer.takeIf { it in setOf("m4a", "aac", "opus", "flac", "wav") } ?: "m4a"
                val result = muxer.extractAudio(videoRaw, outputFile, audioFormat, taskId = taskId)
                completed = true
                return@withContext result
            }

            if (audioPlaylistUrl.isNotBlank() && audioPlaylistUrl != videoPlaylistUrl) {
                // Download video & separate audio track simultaneously at full parallel speed
                val videoRaw = File(tempDir, "video_raw.dat")
                val audioRaw = File(tempDir, "audio_raw.dat")
                val videoDone = AtomicLong(if (videoRaw.exists()) videoRaw.length() else 0L)
                val videoEst = AtomicLong(if (videoRaw.exists()) videoRaw.length() else 0L)
                val audioDone = AtomicLong(if (audioRaw.exists()) audioRaw.length() else 0L)
                val audioEst = AtomicLong(if (audioRaw.exists()) audioRaw.length() else 0L)

                fun reportCombined() {
                    val d = videoDone.get() + audioDone.get()
                    val e = videoEst.get() + audioEst.get()
                    totalDownloadedAtomic.set(d)
                    onProgressEstimate(d, e.coerceAtLeast(d))
                }

                val totalWorkers = maxParallelWorkers.coerceIn(6, 24)
                val audioWorkers = (totalWorkers / 4).coerceIn(2, 6)
                val videoWorkers = (totalWorkers - audioWorkers).coerceAtLeast(4)

                coroutineScope {
                    val vJob = async(Dispatchers.IO) {
                        if (!videoRaw.exists() || videoRaw.length() <= 0L) {
                            downloadSingleMediaPlaylist(
                                mediaPlaylistUrl = videoPlaylistUrl,
                                destFile = videoRaw,
                                tempSubDir = File(tempDir, "video_segs"),
                                userAgent = userAgent,
                                referer = referer,
                                cookieHeader = cookieHeader,
                                workers = videoWorkers,
                                retries = retries,
                                registerCall = registerCall,
                                unregisterCall = unregisterCall,
                                onBytesDelta = onBytesDelta,
                                onTrackProgress = { d, e ->
                                    videoDone.set(d)
                                    videoEst.set(e)
                                    reportCombined()
                                }
                            )
                        }
                    }
                    val aJob = async(Dispatchers.IO) {
                        if (!audioRaw.exists() || audioRaw.length() <= 0L) {
                            downloadSingleMediaPlaylist(
                                mediaPlaylistUrl = audioPlaylistUrl,
                                destFile = audioRaw,
                                tempSubDir = File(tempDir, "audio_segs"),
                                userAgent = userAgent,
                                referer = referer,
                                cookieHeader = cookieHeader,
                                workers = audioWorkers,
                                retries = retries,
                                registerCall = registerCall,
                                unregisterCall = unregisterCall,
                                onBytesDelta = onBytesDelta,
                                onTrackProgress = { d, e ->
                                    audioDone.set(d)
                                    audioEst.set(e)
                                    reportCombined()
                                }
                            )
                        }
                    }
                    awaitAll(vJob, aJob)
                }

                onMuxingStarted()
                val result = muxer.muxVideoAndAudio(
                    videoFile = videoRaw,
                    audioFile = audioRaw,
                    outputFile = outputFile,
                    outputContainer = outputContainer,
                    taskId = taskId
                )
                completed = true
                return@withContext result
            } else {
                // Single muxed HLS stream (TS or fMP4)
                val combinedRaw = File(tempDir, "stream_raw.dat")
                if (!combinedRaw.exists() || combinedRaw.length() <= 0L) {
                    downloadSingleMediaPlaylist(
                        mediaPlaylistUrl = videoPlaylistUrl,
                        destFile = combinedRaw,
                        tempSubDir = File(tempDir, "segs"),
                        userAgent = userAgent,
                        referer = referer,
                        cookieHeader = cookieHeader,
                        workers = maxParallelWorkers.coerceIn(6, 24),
                        retries = retries,
                        registerCall = registerCall,
                        unregisterCall = unregisterCall,
                        onBytesDelta = onBytesDelta,
                        onTrackProgress = { d, e ->
                            totalDownloadedAtomic.set(d)
                            onProgressEstimate(d, e)
                        }
                    )
                }

                onMuxingStarted()
                val result = muxer.remuxToContainer(
                    inputFile = combinedRaw,
                    outputFile = outputFile,
                    outputContainer = outputContainer,
                    taskId = taskId
                )
                completed = true
                return@withContext result
            }
        } finally {
            // Preserve partial cached segments across pauses/network drops when taskId > 0; clean up on completion
            if (completed || taskId <= 0L) {
                tempDir.deleteRecursively()
            }
        }
    }

    private suspend fun downloadSingleMediaPlaylist(
        mediaPlaylistUrl: String,
        destFile: File,
        tempSubDir: File,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        workers: Int,
        retries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit,
        onTrackProgress: (downloadedBytes: Long, estimatedTotalBytes: Long) -> Unit
    ): Long {
        val mediaText = fetchText(mediaPlaylistUrl, userAgent, referer, cookieHeader, registerCall, unregisterCall)
        val parsed = parseMediaPlaylist(mediaPlaylistUrl, mediaText)
        if (parsed.isDrmProtected) {
            throw IllegalStateException("This HLS stream uses DRM encryption and cannot be downloaded")
        }
        if (parsed.segments.isEmpty()) {
            throw IllegalStateException("HLS playlist contains no playable segments")
        }
        if (!parsed.hasEndList && parsed.segments.size <= 12) {
            throw LiveHlsPlaylistException(mediaPlaylistUrl)
        }

        tempSubDir.mkdirs()
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val keyMutex = Mutex()
        val downloadedBytes = AtomicLong(0L)
        val completedCount = AtomicLong(0L)
        val totalSegments = parsed.segments.size
        val workerCount = workers.coerceIn(2, 24).coerceAtMost(totalSegments)

        val initFile = parsed.initMapUrl?.let { mapUrl ->
            val f = File(tempSubDir, "init.seg")
            if (f.exists() && f.length() > 0L) {
                downloadedBytes.addAndGet(f.length())
                f
            } else {
                val tmp = File(tempSubDir, "init.seg.tmp")
                val bytes = fetchBytesWithRetry(
                    url = mapUrl,
                    byteRange = parsed.initMapByteRange,
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader,
                    maxRetries = retries,
                    registerCall = registerCall,
                    unregisterCall = unregisterCall,
                    onBytesDelta = onBytesDelta
                )
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) {
                    tmp.copyTo(f, overwrite = true)
                    tmp.delete()
                }
                downloadedBytes.addAndGet(bytes.size.toLong())
                f
            }
        }

        val queue = Channel<HlsSegmentSpec>(Channel.UNLIMITED)
        var pendingSegments = 0
        for (seg in parsed.segments) {
            val segFile = File(tempSubDir, "seg_${seg.index.toString().padStart(6, '0')}.bin")
            if (segFile.exists() && segFile.length() > 0L) {
                completedCount.incrementAndGet()
                downloadedBytes.addAndGet(segFile.length())
            } else {
                queue.trySend(seg)
                pendingSegments++
            }
        }
        queue.close()

        if (completedCount.get() > 0L) {
            val doneNow = completedCount.get()
            val bytesNow = downloadedBytes.get()
            val avgPerSeg = (bytesNow / doneNow).coerceAtLeast(1L)
            val estTotal = if (doneNow >= totalSegments) bytesNow else avgPerSeg * totalSegments
            onTrackProgress(bytesNow, estTotal)
        }

        if (pendingSegments > 0) {
            val effectiveWorkers = workerCount.coerceAtMost(pendingSegments)
            coroutineScope {
                val workerJobs = (0 until effectiveWorkers).map {
                    async(Dispatchers.IO) {
                        for (seg in queue) {
                            coroutineContext.ensureActive()
                            val segFile = File(tempSubDir, "seg_${seg.index.toString().padStart(6, '0')}.bin")
                            val tmpFile = File(tempSubDir, "seg_${seg.index.toString().padStart(6, '0')}.bin.tmp")
                            val writtenSize = try {
                                val size = if (seg.keySpec != null) {
                                    val raw = fetchBytesWithRetry(
                                        url = seg.url,
                                        byteRange = seg.byteRange,
                                        userAgent = userAgent,
                                        referer = referer,
                                        cookieHeader = cookieHeader,
                                        maxRetries = retries,
                                        registerCall = registerCall,
                                        unregisterCall = unregisterCall,
                                        onBytesDelta = onBytesDelta
                                    )
                                    val keyBytes = keyCache[seg.keySpec.keyUri] ?: keyMutex.withLock {
                                        keyCache[seg.keySpec.keyUri] ?: fetchBytesWithRetry(
                                            url = seg.keySpec.keyUri,
                                            byteRange = null,
                                            userAgent = userAgent,
                                            referer = referer,
                                            cookieHeader = cookieHeader,
                                            maxRetries = retries,
                                            registerCall = registerCall,
                                            unregisterCall = unregisterCall,
                                            onBytesDelta = {}
                                        ).also { keyCache[seg.keySpec.keyUri] = it }
                                    }
                                    val decrypted = decryptAes128(raw, keyBytes, seg.keySpec.explicitIv, seg.sequenceNumber)
                                    tmpFile.writeBytes(decrypted)
                                    decrypted.size.toLong()
                                } else {
                                    streamToFileWithRetry(
                                        url = seg.url,
                                        byteRange = seg.byteRange,
                                        destFile = tmpFile,
                                        userAgent = userAgent,
                                        referer = referer,
                                        cookieHeader = cookieHeader,
                                        maxRetries = retries,
                                        registerCall = registerCall,
                                        unregisterCall = unregisterCall,
                                        onBytesDelta = onBytesDelta
                                    )
                                }
                                if (!tmpFile.renameTo(segFile)) {
                                    tmpFile.copyTo(segFile, overwrite = true)
                                    tmpFile.delete()
                                }
                                size
                            } catch (t: Throwable) {
                                runCatching { tmpFile.delete() }
                                throw t
                            }

                            val doneNow = completedCount.incrementAndGet()
                            val bytesNow = downloadedBytes.addAndGet(writtenSize)
                            val avgPerSeg = (bytesNow / doneNow).coerceAtLeast(1L)
                            val estTotal = if (doneNow >= totalSegments) bytesNow else avgPerSeg * totalSegments
                            onTrackProgress(bytesNow, estTotal)
                        }
                    }
                }
                workerJobs.awaitAll()
            }
        }

        val stagingDest = File(destFile.parentFile, "${destFile.name}.assembling")
        var totalWritten = 0L
        try {
            FileOutputStream(stagingDest).use { out ->
                val buf = ByteArray(256 * 1024)
                if (initFile != null && initFile.exists()) {
                    totalWritten += copyStream(initFile, out, buf)
                }
                for (i in 0 until totalSegments) {
                    coroutineContext.ensureActive()
                    val segFile = File(tempSubDir, "seg_${i.toString().padStart(6, '0')}.bin")
                    if (!segFile.exists()) throw IllegalStateException("Missing HLS segment #$i")
                    totalWritten += copyStream(segFile, out, buf)
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!stagingDest.renameTo(destFile)) {
                stagingDest.copyTo(destFile, overwrite = true)
                stagingDest.delete()
            }
        } catch (t: Throwable) {
            runCatching { stagingDest.delete() }
            throw t
        }
        tempSubDir.deleteRecursively()
        return totalWritten
    }

    private fun parseMasterPlaylist(baseUrl: String, text: String): ParsedMasterPlaylist {
        val audioTracks = mutableListOf<StreamAudioTrack>()
        val rawVideos = mutableListOf<StreamVideoVariant>()

        val lines = text.lines()
        var pendingStreamInf: Map<String, String>? = null
        var videoIdx = 0
        var audioIdx = 0

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val type = attrs["TYPE"]?.uppercase(Locale.US).orEmpty()
                    val uri = attrs["URI"].orEmpty()
                    if (type == "AUDIO" && uri.isNotBlank()) {
                        val resolvedUri = runCatching { resolveUri(baseUrl, uri) }.getOrNull() ?: continue
                        val groupId = attrs["GROUP-ID"].orEmpty()
                        val name = attrs["NAME"].orEmpty()
                        val lang = attrs["LANGUAGE"].orEmpty()
                        val channels = attrs["CHANNELS"].orEmpty()
                        val isDef = attrs["DEFAULT"].equals("YES", ignoreCase = true) ||
                            attrs["AUTOSELECT"].equals("YES", ignoreCase = true)
                        val rawChars = attrs["CHARACTERISTICS"].orEmpty().lowercase(Locale.US)
                        val rawCodecs = attrs["CODECS"].orEmpty().lowercase(Locale.US)
                        val audioBadge = when {
                            rawCodecs.contains("ec-3") || rawChars.contains("joc") -> "Dolby Digital+"
                            rawCodecs.contains("ac-3") -> "AC-3"
                            rawCodecs.contains("opus") -> "Opus"
                            rawCodecs.contains("flac") -> "FLAC"
                            else -> "AAC"
                        }
                        val estBw = when {
                            channels.startsWith("6") || audioBadge == "Dolby Digital+" -> 384_000L
                            audioBadge == "FLAC" -> 960_000L
                            else -> 128_000L
                        }
                        val chLabel = when {
                            channels.startsWith("6") -> "5.1"
                            channels.startsWith("8") -> "7.1"
                            channels.startsWith("2") -> "Stereo"
                            channels.isNotBlank() -> "${channels}ch"
                            else -> ""
                        }
                        val title = listOfNotNull(
                            name.takeIf { it.isNotBlank() } ?: lang.uppercase(Locale.US).takeIf { it.isNotBlank() } ?: "Audio Track ${audioIdx + 1}",
                            chLabel.takeIf { it.isNotBlank() }
                        ).joinToString(" • ")

                        audioTracks.add(
                            StreamAudioTrack(
                                id = "hls_a_$audioIdx",
                                label = title,
                                language = lang,
                                bandwidthBps = estBw,
                                codecs = rawCodecs,
                                codecBadge = audioBadge,
                                channels = channels,
                                mediaUrl = resolvedUri,
                                groupId = groupId,
                                isDefault = isDef,
                                mimeType = "audio/mp4"
                            )
                        )
                        audioIdx++
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    pendingStreamInf = parseAttributes(line.substringAfter(':'))
                }
                !line.startsWith("#") && pendingStreamInf != null -> {
                    val attrs = pendingStreamInf
                    pendingStreamInf = null
                    val resolvedUri = runCatching { resolveUri(baseUrl, line) }.getOrNull() ?: continue
                    val bw = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                        ?: attrs["BANDWIDTH"]?.toLongOrNull()
                        ?: 0L
                    val res = attrs["RESOLUTION"].orEmpty()
                    val width = res.substringBefore('x', "").toIntOrNull() ?: 0
                    val height = res.substringAfter('x', "").toIntOrNull() ?: 0
                    val fps = attrs["FRAME-RATE"]?.toFloatOrNull() ?: 0f
                    val codecs = attrs["CODECS"].orEmpty()
                    val audioGroup = attrs["AUDIO"].orEmpty()
                    val videoRange = attrs["VIDEO-RANGE"]?.uppercase(Locale.US).orEmpty()
                    val isHdr = videoRange == "PQ" || videoRange == "HLG"
                    val baseBadge = formatVideoCodecBadge(codecs)
                    val badge = if (isHdr && baseBadge.isNotBlank()) "$baseBadge HDR" else if (isHdr) "HDR" else baseBadge

                    val qualityLabel = buildString {
                        if (height > 0) append("${height}p") else if (bw > 0) append("${bw / 1000} kbps") else append("Stream ${videoIdx + 1}")
                        if (fps >= 48f) append(" ${fps.toInt()}fps")
                    }

                    rawVideos.add(
                        StreamVideoVariant(
                            id = "hls_v_$videoIdx",
                            label = qualityLabel,
                            width = width,
                            height = height,
                            fps = fps,
                            bandwidthBps = bw,
                            codecs = codecs,
                            codecBadge = badge,
                            mediaUrl = resolvedUri,
                            audioGroupId = audioGroup,
                            mimeType = "video/mp4",
                            hasEmbeddedAudio = audioGroup.isBlank()
                        )
                    )
                    videoIdx++
                }
            }
        }

        // Deduplicate by mediaUrl and sort highest resolution + highest bitrate first
        val sortedVideos = rawVideos
            .distinctBy { it.mediaUrl }
            .sortedWith(
                compareByDescending<StreamVideoVariant> { it.height }
                    .thenByDescending { it.width }
                    .thenByDescending { it.fps }
                    .thenByDescending { it.bandwidthBps }
            )

        val sortedAudios = audioTracks
            .distinctBy { it.mediaUrl }
            .sortedWith(compareByDescending<StreamAudioTrack> { it.isDefault }.thenBy { it.label })

        return ParsedMasterPlaylist(sortedVideos, sortedAudios)
    }

    private fun parseMediaPlaylist(baseUrl: String, playlistText: String): ParsedMediaPlaylist {
        val segments = mutableListOf<HlsSegmentSpec>()
        val pendingLlParts = mutableListOf<Pair<HlsSegmentSpec, Double>>()
        var initMapUrl: String? = null
        var initMapByteRange: ByteRangeSpec? = null
        var mediaSequence = 0L
        var currentKey: HlsKeySpec? = null
        var pendingByteRange: ByteRangeSpec? = null
        var lastByteRangeEnd = -1L
        var totalDuration = 0.0
        var hasEndList = false
        var isLowLatency = false
        var isDrmProtected = false
        var segIdx = 0

        for (rawLine in playlistText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXT-X-ENDLIST") -> hasEndList = true
                line.startsWith("#EXT-X-SERVER-CONTROL:") ||
                    line.startsWith("#EXT-X-PART-INF:") ||
                    line.startsWith("#EXT-X-PRELOAD-HINT:") -> {
                    isLowLatency = true
                }
                line.startsWith("#EXT-X-PART:") -> {
                    // Low-Latency HLS partial segment: only count duration if not superseded by full parent segment
                    isLowLatency = true
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val partRel = attrs["URI"]
                    val partDur = attrs["DURATION"]?.toDoubleOrNull() ?: 0.0
                    if (!partRel.isNullOrBlank()) {
                        val partBr = attrs["BYTERANGE"]?.let { br ->
                            val len = br.substringBefore('@').toLongOrNull()
                            val off = br.substringAfter('@', "0").toLongOrNull() ?: 0L
                            if (len != null && len > 0L) ByteRangeSpec(off, off + len - 1L) else null
                        }
                        runCatching { resolveUri(baseUrl, partRel) }.getOrNull()?.let { resolved ->
                            pendingLlParts.add(
                                HlsSegmentSpec(
                                    index = segIdx + pendingLlParts.size,
                                    sequenceNumber = mediaSequence + segIdx,
                                    url = resolved,
                                    keySpec = currentKey,
                                    byteRange = partBr
                                ) to partDur.coerceAtLeast(0.0)
                            )
                        }
                    }
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXTINF:") -> {
                    val dur = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                    if (dur != null && dur > 0.0) totalDuration += dur
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.substringAfter(':').trim()
                    val len = spec.substringBefore('@').toLongOrNull()
                    val explicitOffset = if (spec.contains('@')) spec.substringAfter('@').toLongOrNull() else null
                    if (len != null && len > 0L) {
                        val start = explicitOffset ?: (lastByteRangeEnd + 1L)
                        val end = start + len - 1L
                        pendingByteRange = ByteRangeSpec(start, end)
                        lastByteRangeEnd = end
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val mapRel = attrs["URI"]
                    if (!mapRel.isNullOrBlank()) {
                        initMapUrl = resolveUri(baseUrl, mapRel)
                        val br = attrs["BYTERANGE"]
                        if (!br.isNullOrBlank()) {
                            val len = br.substringBefore('@').toLongOrNull()
                            val off = br.substringAfter('@', "0").toLongOrNull() ?: 0L
                            if (len != null && len > 0L) {
                                initMapByteRange = ByteRangeSpec(off, off + len - 1L)
                            }
                        }
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val method = attrs["METHOD"]?.uppercase(Locale.US).orEmpty()
                    when {
                        method == "AES-128" -> {
                            val keyRel = attrs["URI"]
                            val ivHex = attrs["IV"]?.removePrefix("0x")?.removePrefix("0X")
                            if (!keyRel.isNullOrBlank()) {
                                currentKey = HlsKeySpec(
                                    keyUri = resolveUri(baseUrl, keyRel),
                                    explicitIv = ivHex?.let { parseHex16(it) }
                                )
                            }
                        }
                        method == "NONE" -> currentKey = null
                        method.contains("SAMPLE-AES") || method.contains("CENC") || method.contains("FAIRPLAY") -> {
                            isDrmProtected = true
                        }
                    }
                }
                !line.startsWith("#") -> {
                    // Full parent segment supersedes the partial segments preceding it
                    pendingLlParts.clear()
                    if (segments.size >= MAX_SEGMENTS) {
                        throw IllegalStateException("HLS playlist exceeds maximum segment limit ($MAX_SEGMENTS)")
                    }
                    segments.add(
                        HlsSegmentSpec(
                            index = segIdx,
                            sequenceNumber = mediaSequence + segIdx,
                            url = resolveUri(baseUrl, line),
                            keySpec = currentKey,
                            byteRange = pendingByteRange
                        )
                    )
                    pendingByteRange = null
                    segIdx++
                }
            }
        }

        // Append any trailing LL-HLS partial segments that don't yet have a parent full segment
        if (pendingLlParts.isNotEmpty()) {
            pendingLlParts.forEach { (part, partDur) ->
                if (segments.size < MAX_SEGMENTS) {
                    segments.add(part.copy(index = segIdx++))
                    totalDuration += partDur
                }
            }
        }

        return ParsedMediaPlaylist(
            initMapUrl = initMapUrl,
            initMapByteRange = initMapByteRange,
            segments = segments,
            totalDurationSeconds = totalDuration,
            hasEndList = hasEndList,
            isLowLatency = isLowLatency,
            isDrmProtected = isDrmProtected
        )
    }

    private fun parseAttributes(attrString: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val regex = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")
        for (match in regex.findAll(attrString)) {
            val key = match.groupValues[1].uppercase(Locale.US)
            val quoted = match.groupValues[3]
            val raw = match.groupValues[2]
            result[key] = if (raw.startsWith("\"")) quoted else raw.trim()
        }
        return result
    }

    private fun formatVideoCodecBadge(codecs: String): String {
        val lower = codecs.lowercase(Locale.US)
        return when {
            lower.contains("av01") -> "AV1"
            lower.contains("hvc1") || lower.contains("hev1") -> "HEVC"
            lower.contains("vp09") || lower.contains("vp9") -> "VP9"
            lower.contains("avc1") || lower.contains("avc3") -> "H.264"
            lower.contains("mp4v") -> "MPEG-4"
            else -> ""
        }
    }

    private fun estimateBytes(durationSec: Double, bandwidthBps: Long): Long {
        if (durationSec <= 0.0 || bandwidthBps <= 0L) return -1L
        return ((durationSec * bandwidthBps) / 8.0).roundToLong()
    }

    private fun copyStream(src: File, out: FileOutputStream, buf: ByteArray): Long {
        val len = src.length()
        if (len <= 0L) return 0L
        return runCatching {
            val outCh = out.channel
            var pos = 0L
            FileInputStream(src).channel.use { inCh ->
                while (pos < len) {
                    val transferred = inCh.transferTo(pos, len - pos, outCh)
                    if (transferred <= 0L) break
                    pos += transferred
                }
            }
            pos
        }.getOrElse {
            var total = 0L
            src.inputStream().use { inp ->
                while (true) {
                    val r = inp.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    total += r
                }
            }
            total
        }
    }

    private fun fetchText(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ): String {
        val call = manifestClient.newCall(buildRequest(url, null, userAgent, referer, cookieHeader))
        registerCall(call)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HLS HTTP ${resp.code}")
                val body = resp.body ?: throw IllegalStateException("Empty HLS playlist")
                val bytes = body.byteStream().use { it.readNBytes(MAX_PLAYLIST_BYTES) }
                return String(bytes, Charsets.UTF_8)
            }
        } finally {
            unregisterCall(call)
        }
    }

    private suspend fun streamToFileWithRetry(
        url: String,
        byteRange: ByteRangeSpec?,
        destFile: File,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        maxRetries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit
    ): Long {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            val call = turboClient.newCall(buildRequest(url, byteRange, userAgent, referer, cookieHeader))
            registerCall(call)
            try {
                call.execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        val retryAfterMs = resp.header("Retry-After")?.trim()?.toLongOrNull()
                            ?.coerceIn(1L, 12L)?.times(1000L)
                            ?: (900L * (attempt + 1))
                        throw RateLimitBackoffException(resp.code, retryAfterMs)
                    }
                    if (!resp.isSuccessful && resp.code != 206) throw IllegalStateException("Segment HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty segment")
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
                if (attempt >= maxRetries) throw IllegalStateException("HLS server throttled (HTTP ${rl.httpCode})")
                attempt++
                delay(rl.delayMs)
            } catch (t: Throwable) {
                if (attempt >= maxRetries) throw t
                attempt++
                delay(450L * attempt)
            } finally {
                unregisterCall(call)
            }
        }
    }

    private suspend fun fetchBytesWithRetry(
        url: String,
        byteRange: ByteRangeSpec?,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        maxRetries: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit,
        onBytesDelta: (Long) -> Unit
    ): ByteArray {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            val call = turboClient.newCall(buildRequest(url, byteRange, userAgent, referer, cookieHeader))
            registerCall(call)
            try {
                call.execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        val retryAfterMs = resp.header("Retry-After")?.trim()?.toLongOrNull()
                            ?.coerceIn(1L, 12L)?.times(1000L)
                            ?: (900L * (attempt + 1))
                        throw RateLimitBackoffException(resp.code, retryAfterMs)
                    }
                    if (!resp.isSuccessful && resp.code != 206) throw IllegalStateException("Segment HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty segment")
                    val input = body.byteStream()
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        limiter.acquire(read)
                        out.write(buf, 0, read)
                        onBytesDelta(read.toLong())
                    }
                    return out.toByteArray()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (rl: RateLimitBackoffException) {
                if (attempt >= maxRetries) throw IllegalStateException("HLS server throttled (HTTP ${rl.httpCode})")
                attempt++
                delay(rl.delayMs)
            } catch (t: Throwable) {
                if (attempt >= maxRetries) throw t
                attempt++
                delay(450L * attempt)
            } finally {
                unregisterCall(call)
            }
        }
    }

    private class RateLimitBackoffException(val httpCode: Int, val delayMs: Long) : RuntimeException()

    private fun buildRequest(
        url: String,
        byteRange: ByteRangeSpec?,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Request {
        return Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .apply {
                if (byteRange != null) header("Range", "bytes=${byteRange.start}-${byteRange.end}")
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
            .build()
    }

    private fun resolveUri(baseUrl: String, relative: String): String {
        val resolved = runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)
        val lower = resolved.lowercase(Locale.US)
        require(lower.startsWith("http://") || lower.startsWith("https://")) {
            "Unsupported HLS URI scheme"
        }
        return resolved
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, explicitIv: ByteArray?, sequenceNumber: Long): ByteArray {
        require(key.size == 16) {
            "Invalid AES-128 decryption key (${key.size} bytes; stream key may require login or expired)"
        }
        val iv = explicitIv ?: ByteArray(16).also { arr ->
            ByteBuffer.wrap(arr, 8, 8).putLong(sequenceNumber)
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun parseHex16(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i -> padded.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    companion object {
        private const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024
        private const val MAX_SEGMENTS = 10_000
    }
}
