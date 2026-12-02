package dev.velox.downloader.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import dev.velox.downloader.data.db.SegmentCheckpoint
import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.ArticleExportFormat
import dev.velox.downloader.data.model.ArticleExportOptions
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.ExtractedArticle
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SegmentState
import dev.velox.downloader.data.model.StreamManifestInfo
import dev.velox.downloader.data.model.StreamProtocol
import dev.velox.downloader.data.model.StreamSelectionSpec
import dev.velox.downloader.data.model.StreamVideoVariant
import dev.velox.downloader.data.prefs.VeloxPreferences
import dev.velox.downloader.data.prefs.VeloxSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Modular, battery-safe Multi-Segment Download Engine for Android 15+ arm64-v8a:
 * - Zero-idle demand-driven telemetry loop (0 CPU wakeups & 0 UI recompositions when idle)
 * - Live ConnectivityManager.NetworkCallback for Wi-Fi-only auto-pause & auto-resume
 * - Low-battery guard (<15% unplugged) + StatFs free-space pre-flight validation
 * - Instant OkHttp socket cancellation on Pause / Delete
 * - Expired URL refresh without losing downloaded segments
 */
class VeloxDownloadEngine(
    private val context: Context,
    private val dao: VeloxDao,
    private val preferences: VeloxPreferences,
    private val onCheckpointDatabase: () -> Unit = {}
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val schedulerMutex = Mutex()
    private val telemetryMutex = Mutex()

    private val storage = StorageHelper(context)
    private val limiter = TokenBucketLimiter()
    private val speedTracker = SpeedTracker(historyCapacity = 40)
    private val fastDns = FastDnsCache(ttlMs = 120_000L)
    private val socketFactory = HighThroughputSocketFactory(receiveBufferBytes = 4 * 1024 * 1024)
    private val muxer = MediaMuxerEngine()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val dnsHealthEventListenerFactory = EventListener.Factory {
        object : EventListener() {
            override fun connectFailed(
                call: Call,
                inetSocketAddress: InetSocketAddress,
                proxy: Proxy,
                protocol: Protocol?,
                ioe: IOException
            ) {
                fastDns.reportFailedAddress(call.request().url.host, inetSocketAddress.address)
            }
        }
    }

    /** Standard HTTP/2 + HTTP/1.1 client for probing, redirects, single-stream, and HLS. */
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 128
                maxRequestsPerHost = 32
            }
        )
        .dns(fastDns)
        .eventListenerFactory(dnsHealthEventListenerFactory)
        .socketFactory(socketFactory)
        .connectionPool(ConnectionPool(32, 4, TimeUnit.MINUTES))
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Dedicated Multi-TCP HTTP/1.1 client for parallel byte-range segments.
     * Prevents HTTP/2 single-socket multiplexing so every worker gets its own TCP socket,
     * independent kernel CWND, and rotated CDN edge IP for sustained peak throughput.
     */
    private val turboRangeClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 256
                maxRequestsPerHost = 64
            }
        )
        .dns(fastDns)
        .eventListenerFactory(dnsHealthEventListenerFactory)
        .socketFactory(socketFactory)
        .connectionPool(ConnectionPool(64, 5, TimeUnit.MINUTES))
        .connectTimeout(16, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val hlsDownloader = HlsDownloader(okHttpClient, turboRangeClient, limiter, muxer)
    private val dashDownloader = DashDownloader(okHttpClient, turboRangeClient, limiter, muxer)
    private val liveRecorder = LiveProtocolRecorder()
    private val articlePdfRenderer = ArticlePdfRenderer(okHttpClient)
    private val probeCache = ConcurrentHashMap<String, Pair<Long, ProbeResult>>()
    private val segmentDownloader = SegmentDownloader(
        dao = dao,
        turboRangeClient = turboRangeClient,
        singleStreamClient = okHttpClient,
        limiter = limiter,
        speedTracker = speedTracker,
        settingsProvider = { currentSettings },
        requestBuilder = ::buildRequest
    )

    private class ActiveTaskHandle(
        val taskId: Long,
        @Volatile var fileName: String,
        val job: Job,
        val totalBytes: AtomicLong,
        val downloadedBytes: AtomicLong,
        val segments: CopyOnWriteArrayList<MutableSegmentRuntime>,
        val nextSegmentIndex: AtomicInteger,
        val activeCalls: CopyOnWriteArrayList<Call> = CopyOnWriteArrayList(),
        val stopAndSaveRequested: AtomicBoolean = AtomicBoolean(false)
    ) {
        fun abortNow() {
            activeCalls.forEach { runCatching { it.cancel() } }
            activeCalls.clear()
            job.cancel()
        }
    }

    private val activeHandles = ConcurrentHashMap<Long, ActiveTaskHandle>()
    private val _telemetry = MutableStateFlow(EngineTelemetry())
    val telemetry: StateFlow<EngineTelemetry> = _telemetry.asStateFlow()

    private val _webpageCaptureRequests = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val webpageCaptureRequests: SharedFlow<String> = _webpageCaptureRequests.asSharedFlow()

    @Volatile
    private var currentSettings: VeloxSettings = VeloxSettings()
    private var telemetryJob: Job? = null
    private val appInForeground = AtomicBoolean(true)

    fun hasActiveTasks(): Boolean = activeHandles.isNotEmpty()

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground.set(inForeground)
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            engineScope.launch {
                val unmetered = isOnUnmeteredWifi()
                resumeNetworkWaitingTasks(allowWifiTasks = !currentSettings.wifiOnly || unmetered)
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val unmetered = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            engineScope.launch {
                if (currentSettings.wifiOnly && !unmetered && activeHandles.isNotEmpty()) {
                    pauseAllInternal(WIFI_WAIT_REASON)
                } else if (hasInternet) {
                    resumeNetworkWaitingTasks(allowWifiTasks = !currentSettings.wifiOnly || unmetered)
                }
            }
        }

        override fun onLost(network: Network) {
            if (!currentSettings.wifiOnly) return
            engineScope.launch {
                if (!isOnUnmeteredWifi() && activeHandles.isNotEmpty()) {
                    pauseAllInternal(WIFI_WAIT_REASON)
                }
            }
        }
    }

    init {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.registerDefaultNetworkCallback(networkCallback)
        }

        engineScope.launch {
            preferences.settingsFlow.collect { settings ->
                currentSettings = settings
                fastDns.rotateEdgeIps = settings.turboModeEnabled
                limiter.setLimitKbps(settings.globalSpeedLimitKbps)
                if (settings.wifiOnly && !isOnUnmeteredWifi() && activeHandles.isNotEmpty()) {
                    pauseAllInternal(WIFI_WAIT_REASON)
                } else {
                    scheduleQueuedTasks()
                }
            }
        }

        // Recover any tasks left mid-flight from a prior process exit
        engineScope.launch {
            val stale = dao.getRunningTasks()
            for (task in stale) {
                dao.updateTaskStatus(task.id, DownloadStatus.PAUSED, "")
            }
            scheduleQueuedTasks()
        }

        // Non-blocking startup storage hygiene: deduplicate legacy exported private copies,
        // reap orphaned temp files, and wipe ephemeral browser cache without slowing cold launch
        engineScope.launch {
            delay(1_200L)
            runCatching {
                val settings = preferences.settingsFlow.first()
                reclaimAppStorage(purgeBrowserData = settings.ephemeralBrowserMode)
            }
        }
    }

    private fun ensureTelemetryLoopRunning() {
        engineScope.launch {
            telemetryMutex.withLock {
                if (telemetryJob?.isActive == true) return@withLock
                telemetryJob = engineScope.launch {
                    runTelemetryLoop()
                }
            }
        }
    }

    /**
     * Runs strictly while active downloads exist; sleeps completely when queue is idle.
     * Adapts sampling cadence to 300ms in foreground (silky 120Hz UI) and 1200ms in background/screen-off
     * to slash CPU wakeups & battery usage, while batching Room writes into a single @Transaction every ~4s.
     */
    private suspend fun CoroutineScope.runTelemetryLoop() {
        var lastSampleMs = System.currentTimeMillis()
        var lastDbFlushMs = lastSampleMs
        var lastBatteryCheckMs = 0L

        while (isActive && activeHandles.isNotEmpty()) {
            val powerSave = isPowerSaveOrThermallyThrottled()
            val tickMs = when {
                !appInForeground.get() -> BACKGROUND_TELEMETRY_MS
                powerSave -> POWER_SAVE_TELEMETRY_MS
                else -> FOREGROUND_TELEMETRY_MS
            }
            delay(tickMs)
            if (activeHandles.isEmpty()) break

            val now = System.currentTimeMillis()
            val elapsed = (now - lastSampleMs).coerceAtLeast(100L)
            lastSampleMs = now

            // Check low battery calmly (~10s cadence) to avoid redundant BroadcastReceiver queries
            if (currentSettings.pauseOnLowBattery && now - lastBatteryCheckMs >= BATTERY_CHECK_INTERVAL_MS) {
                lastBatteryCheckMs = now
                if (isBatteryCriticallyLow()) {
                    pauseAllInternal(LOW_BATTERY_REASON)
                    break
                }
            }

            val activeIds = activeHandles.keys.toSet()
            val (globalSpeed, perTaskSpeeds) = speedTracker.sampleInterval(elapsed, activeIds)

            var totalActiveThreads = 0
            val metricsMap = HashMap<Long, TaskLiveMetrics>(activeHandles.size)
            val shouldFlushDb = (now - lastDbFlushMs) >= DB_CHECKPOINT_INTERVAL_MS
            if (shouldFlushDb) lastDbFlushMs = now

            for ((taskId, handle) in activeHandles) {
                val total = handle.totalBytes.get()
                val segments = handle.segments.toList()
                val downloaded = if (segments.isNotEmpty()) {
                    segments.sumOf { it.downloadedBytes() }
                } else {
                    handle.downloadedBytes.get()
                }
                handle.downloadedBytes.set(downloaded)

                val activeThreads = segments.count { it.active.get() }.coerceAtLeast(1)
                totalActiveThreads += activeThreads

                val (taskSpeed, history) = perTaskSpeeds[taskId] ?: (0L to emptyList())
                val etaSeconds = if (total > 0L && taskSpeed > 0L && downloaded < total) {
                    ((total - downloaded) / taskSpeed).coerceAtLeast(1L)
                } else {
                    -1L
                }

                val segSnapshots = segments
                    .sortedBy { it.startByte }
                    .map { seg ->
                        LiveSegmentSnapshot(
                            segmentId = seg.id,
                            segmentIndex = seg.index,
                            startByte = seg.startByte,
                            endByte = seg.endByte.get(),
                            currentByte = seg.currentByte.get(),
                            active = seg.active.get()
                        )
                    }

                metricsMap[taskId] = TaskLiveMetrics(
                    taskId = taskId,
                    fileName = handle.fileName,
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    speedBytesPerSec = taskSpeed,
                    etaSeconds = etaSeconds,
                    activeThreads = activeThreads,
                    speedHistory = history,
                    segments = segSnapshots
                )

                if (shouldFlushDb) {
                    val checkpoints = segments.map { seg ->
                        val state = when {
                            seg.done.get() -> SegmentState.DONE
                            seg.active.get() -> SegmentState.ACTIVE
                            else -> SegmentState.PENDING
                        }
                        SegmentCheckpoint(
                            segmentId = seg.id,
                            currentByte = seg.currentByte.get(),
                            endByte = seg.endByte.get(),
                            state = state
                        )
                    }
                    dao.checkpointTaskAndSegments(taskId, downloaded, taskSpeed, checkpoints)
                }
            }

            _telemetry.value = EngineTelemetry(
                aggregateSpeedBytesPerSec = globalSpeed,
                activeTaskCount = activeHandles.size,
                activeThreadCount = totalActiveThreads,
                aggregateSpeedHistory = speedTracker.globalHistorySnapshot(),
                taskMetrics = metricsMap
            )
        }

        // Clean idle reset -> evict idle TCP pools immediately so modem drops to low-power RRC IDLE
        speedTracker.resetGlobal()
        _telemetry.value = EngineTelemetry()
        syncForegroundService(0)
        runCatching {
            okHttpClient.connectionPool.evictAll()
            turboRangeClient.connectionPool.evictAll()
        }
    }

    suspend fun probeUrl(
        url: String,
        userAgent: String = currentSettings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = "",
        useCache: Boolean = true
    ): Result<ProbeResult> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        val cacheKey = "$cleanUrl|${cookieHeader.hashCode()}"
        val now = System.currentTimeMillis()
        if (useCache) {
            probeCache[cacheKey]?.let { (ts, cached) ->
                if (now - ts < PROBE_CACHE_TTL_MS) {
                    return@withContext Result.success(cached)
                }
            }
        }

        if (CategoryClassifier.isLiveStreamProtocolUrl(cleanUrl)) {
            val protoBadge = CategoryClassifier.protocolBadgeForUrl(cleanUrl)
            val baseName = UrlParser.extractFileName(cleanUrl, null, "video/mp4")
            val mp4Name = if (baseName.endsWith(".mp4", ignoreCase = true) || baseName.endsWith(".mkv", ignoreCase = true)) {
                baseName
            } else {
                baseName.substringBeforeLast('.') + ".mp4"
            }
            val liveProbe = ProbeResult(
                originalUrl = cleanUrl,
                finalUrl = cleanUrl,
                suggestedFileName = mp4Name,
                contentLength = -1L,
                supportsRanges = false,
                mimeType = "video/mp4",
                etag = "",
                category = DownloadCategory.VIDEO,
                isHtmlPage = false,
                isHlsStream = false,
                isDashStream = false,
                isLiveProtocol = true,
                fileTypeLabel = "$protoBadge Live Stream",
                protocolLabel = "$protoBadge • FFmpeg Capture"
            )
            return@withContext Result.success(liveProbe)
        }

        runCatching {
            val headRequest = buildRequest(cleanUrl, userAgent, referer, cookieHeader).head().build()
            var finalUrl = cleanUrl
            var contentLength = -1L
            var supportsRanges = false
            var contentDisposition: String? = null
            var contentType: String? = null
            var etag = ""
            var headSucceeded = false

            runCatching {
                okHttpClient.newCall(headRequest).execute().use { resp ->
                    if (resp.isSuccessful) {
                        headSucceeded = true
                        finalUrl = resp.request.url.toString()
                        contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        supportsRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                        contentDisposition = resp.header("Content-Disposition")
                        contentType = resp.header("Content-Type")
                        etag = resp.header("ETag").orEmpty()
                    }
                }
            }

            if (!headSucceeded || !supportsRanges || contentLength <= 0L) {
                val rangeReq = buildRequest(finalUrl, userAgent, referer, cookieHeader)
                    .get()
                    .header("Range", "bytes=0-0")
                    .build()
                var rangeSucceeded = false
                var hardHttpFailure: IllegalStateException? = null
                runCatching {
                    okHttpClient.newCall(rangeReq).execute().use { resp ->
                        if (resp.isSuccessful || resp.code == 206) {
                            rangeSucceeded = true
                            finalUrl = resp.request.url.toString()
                            if (contentDisposition.isNullOrBlank()) contentDisposition = resp.header("Content-Disposition")
                            if (contentType.isNullOrBlank()) contentType = resp.header("Content-Type")
                            if (etag.isBlank()) etag = resp.header("ETag").orEmpty()

                            val contentRange = resp.header("Content-Range")
                            if (resp.code == 206 && contentRange != null) {
                                supportsRanges = true
                                contentRange.substringAfter('/', "").trim().toLongOrNull()?.let { contentLength = it }
                            } else if (contentLength <= 0L) {
                                contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                            }
                        } else if (!headSucceeded && resp.code in listOf(401, 403, 404, 410, 451)) {
                            hardHttpFailure = IllegalStateException("HTTP ${resp.code} ${resp.message}")
                        }
                    }
                }
                hardHttpFailure?.let { throw it }

                // Fallback header-only GET peek for servers that reject both HEAD and Range headers
                if (!headSucceeded && !rangeSucceeded) {
                    val peekReq = buildRequest(finalUrl, userAgent, referer, cookieHeader).get().build()
                    val call = okHttpClient.newCall(peekReq)
                    call.execute().use { resp ->
                        if (resp.isSuccessful) {
                            finalUrl = resp.request.url.toString()
                            if (contentDisposition.isNullOrBlank()) contentDisposition = resp.header("Content-Disposition")
                            if (contentType.isNullOrBlank()) contentType = resp.header("Content-Type")
                            if (etag.isBlank()) etag = resp.header("ETag").orEmpty()
                            if (contentLength <= 0L) {
                                contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                            }
                            supportsRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                            call.cancel()
                        } else {
                            throw IllegalStateException("HTTP ${resp.code} ${resp.message}")
                        }
                    }
                }
            }

            val cleanMime = contentType?.substringBefore(';')?.trim().orEmpty().ifBlank { "application/octet-stream" }
            val isHls = CategoryClassifier.isHlsUrlOrMime(finalUrl, cleanMime)
            val isDash = CategoryClassifier.isDashUrlOrMime(finalUrl, cleanMime)
            val isHtml = (cleanMime.equals("text/html", ignoreCase = true) ||
                cleanMime.equals("application/xhtml+xml", ignoreCase = true)) &&
                contentDisposition.isNullOrBlank() && !isHls && !isDash

            var suggestedName = UrlParser.extractFileName(finalUrl, contentDisposition, cleanMime)
            if ((isHls || isDash) && !suggestedName.endsWith(".mp4", ignoreCase = true) && !suggestedName.endsWith(".ts", ignoreCase = true)) {
                suggestedName = suggestedName.substringBeforeLast('.') + ".mp4"
            }

            val (headerVCodec, headerACodec) = MediaInspector.parseCodecsFromContentType(contentType)
            var videoCodec = headerVCodec
            var audioCodec = headerACodec
            var resolutionLabel = ""
            var durationSec = -1.0
            var bitrateLabel = ""
            var qualityBadge = ""
            var containerFormat = suggestedName.substringAfterLast('.', "").uppercase()
            var isHdr = false

            if (!isHtml && !isHls && !isDash && MediaInspector.isProbeableMedia(suggestedName, cleanMime)) {
                val mediaInfo = MediaInspector.inspectRemoteMedia(
                    url = finalUrl,
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader,
                    timeoutMs = 4_000L
                )
                if (mediaInfo.videoCodec.isNotBlank()) videoCodec = mediaInfo.videoCodec
                if (mediaInfo.audioCodec.isNotBlank()) audioCodec = mediaInfo.audioCodec
                if (mediaInfo.resolutionLabel.isNotBlank()) resolutionLabel = mediaInfo.resolutionLabel
                if (mediaInfo.durationSeconds > 0.0) durationSec = mediaInfo.durationSeconds
                if (mediaInfo.bitrateLabel.isNotBlank()) bitrateLabel = mediaInfo.bitrateLabel
                if (mediaInfo.qualityBadge.isNotBlank()) qualityBadge = mediaInfo.qualityBadge
                if (mediaInfo.containerFormat.isNotBlank()) containerFormat = mediaInfo.containerFormat
                isHdr = mediaInfo.isHdr
            }

            if (bitrateLabel.isBlank() && contentLength > 0L && durationSec > 0.5) {
                val estBps = ((contentLength.toDouble() * 8.0) / durationSec).toLong()
                bitrateLabel = when {
                    estBps >= 1_000_000L -> String.format(java.util.Locale.US, "%.1f Mbps", estBps / 1_000_000.0)
                    estBps >= 1_000L -> "${estBps / 1_000L} kbps"
                    else -> ""
                }
            }

            val fileTypeLabel = when {
                isDash -> "MPEG-DASH Manifest"
                isHls -> "HLS Adaptive Stream"
                isHtml -> "HTML Webpage / Article"
                else -> CategoryClassifier.describeFileType(suggestedName, cleanMime)
            }
            val protocolLabel = when {
                isDash -> "DASH • FFmpeg Mux"
                isHls -> "HLS / LL-HLS • FFmpeg"
                supportsRanges && contentLength > 0L -> "Multi-TCP Range"
                else -> "HTTP Direct"
            }

            val result = ProbeResult(
                originalUrl = cleanUrl,
                finalUrl = finalUrl,
                suggestedFileName = suggestedName,
                contentLength = contentLength,
                supportsRanges = supportsRanges && contentLength > 0L,
                mimeType = cleanMime,
                etag = etag,
                category = CategoryClassifier.classify(suggestedName, cleanMime),
                isHtmlPage = isHtml,
                isHlsStream = isHls,
                isDashStream = isDash,
                isLiveProtocol = false,
                fileTypeLabel = fileTypeLabel,
                protocolLabel = protocolLabel,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                resolutionLabel = resolutionLabel,
                durationSeconds = durationSec,
                bitrateLabel = bitrateLabel,
                qualityBadge = qualityBadge,
                containerFormat = containerFormat,
                isHdr = isHdr
            )
            if (probeCache.size > 120) probeCache.clear()
            probeCache[cacheKey] = now to result
            result
        }
    }

    /**
     * Inspects an HLS / LL-HLS (.m3u8), MPEG-DASH (.mpd), RTMP/RTSP/SRT/UDP live stream, or direct media URL
     * and returns selectable video resolutions, codecs, audio tracks, duration, and estimated file sizes.
     */
    suspend fun inspectStreamManifest(
        url: String,
        userAgent: String = currentSettings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<StreamManifestInfo> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        val ua = userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value }

        when {
            CategoryClassifier.isLiveStreamProtocolUrl(cleanUrl) -> {
                val lower = cleanUrl.lowercase()
                val proto = when {
                    lower.startsWith("rtmp") -> StreamProtocol.RTMP
                    lower.startsWith("rtsp") -> StreamProtocol.RTSP
                    else -> StreamProtocol.LIVE_STREAM
                }
                val badge = CategoryClassifier.protocolBadgeForUrl(cleanUrl)
                val title = UrlParser.extractFileName(cleanUrl, null, "video/mp4").substringBeforeLast('.').ifBlank { "live_capture" }
                Result.success(
                    StreamManifestInfo(
                        sourceUrl = cleanUrl,
                        protocol = proto,
                        suggestedTitle = title,
                        isLive = true,
                        fileTypeLabel = "$badge Live Stream",
                        videoVariants = listOf(
                            StreamVideoVariant(
                                id = "live_0",
                                label = "Live Source Pass-Through",
                                codecBadge = badge,
                                estimatedBytes = -1L,
                                mediaUrl = cleanUrl,
                                mimeType = "video/mp4",
                                hasEmbeddedAudio = true
                            )
                        ),
                        audioTracks = emptyList(),
                        userAgent = ua,
                        referer = referer,
                        cookieHeader = cookieHeader
                    )
                )
            }
            CategoryClassifier.isDashUrlOrMime(cleanUrl) -> {
                dashDownloader.inspectManifest(cleanUrl, ua, referer, cookieHeader)
            }
            CategoryClassifier.isHlsUrlOrMime(cleanUrl) -> {
                hlsDownloader.inspectPlaylist(cleanUrl, ua, referer, cookieHeader)
            }
            else -> {
                val probeRes = probeUrl(cleanUrl, ua, referer, cookieHeader)
                probeRes.fold(
                    onSuccess = { probe ->
                        when {
                            probe.isDashStream -> dashDownloader.inspectManifest(probe.finalUrl, ua, referer, cookieHeader)
                            probe.isHlsStream -> hlsDownloader.inspectPlaylist(probe.finalUrl, ua, referer, cookieHeader)
                            else -> {
                                val title = probe.suggestedFileName.substringBeforeLast('.').ifBlank { "media_download" }
                                val codecBadge = probe.codecSummary.ifBlank {
                                    probe.suggestedFileName.substringAfterLast('.', "").uppercase().ifBlank { "MEDIA" }
                                }
                                val label = probe.resolutionLabel.ifBlank { "Original Source Quality" }
                                Result.success(
                                    StreamManifestInfo(
                                        sourceUrl = probe.finalUrl,
                                        protocol = StreamProtocol.DIRECT,
                                        suggestedTitle = title,
                                        durationSeconds = probe.durationSeconds,
                                        fileTypeLabel = probe.fileTypeLabel,
                                        videoVariants = listOf(
                                            StreamVideoVariant(
                                                id = "direct_0",
                                                label = label,
                                                codecBadge = codecBadge,
                                                estimatedBytes = probe.contentLength,
                                                mediaUrl = probe.finalUrl,
                                                mimeType = probe.mimeType,
                                                hasEmbeddedAudio = true
                                            )
                                        ),
                                        audioTracks = emptyList(),
                                        userAgent = ua,
                                        referer = referer,
                                        cookieHeader = cookieHeader
                                    )
                                )
                            }
                        }
                    },
                    onFailure = { Result.failure(it) }
                )
            }
        }
    }

    /**
     * Enqueues a quality/format-selected HLS, LL-HLS, DASH, Live Protocol, or direct media download task.
     */
    suspend fun enqueueStreamDownload(
        manifest: StreamManifestInfo,
        selection: StreamSelectionSpec,
        fileName: String,
        segmentCount: Int = currentSettings.defaultSegments
    ): Long {
        val ext = selection.outputContainer.lowercase().removePrefix(".").ifBlank {
            if (selection.audioOnly) "m4a" else "mp4"
        }
        val baseStem = fileName.trim().ifBlank { manifest.suggestedTitle }
            .replace(Regex("""\.(mp4|mkv|webm|ts|m4a|opus|mp3|aac|m3u8|mpd)$""", RegexOption.IGNORE_CASE), "")
            .ifBlank { "stream_download" }
        val normalizedName = UrlParser.sanitizeFileName("$baseStem.$ext")
        val uniqueName = storage.resolveUniqueFileName(normalizedName)
        val targetFile = storage.confinedTargetFile(uniqueName)

        val mime = when (ext) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "m4a", "aac" -> "audio/mp4"
            "opus" -> "audio/ogg"
            "mp3" -> "audio/mpeg"
            else -> if (selection.audioOnly) "audio/mp4" else "video/mp4"
        }

        val configJson = json.encodeToString(selection)
        val isHlsProto = manifest.protocol == StreamProtocol.HLS || manifest.protocol == StreamProtocol.LL_HLS
        val entity = DownloadTaskEntity(
            url = manifest.sourceUrl,
            finalUrl = manifest.sourceUrl,
            fileName = uniqueName,
            category = if (selection.audioOnly) DownloadCategory.AUDIO else DownloadCategory.VIDEO,
            status = DownloadStatus.QUEUED,
            totalBytes = selection.estimatedTotalBytes,
            downloadedBytes = 0L,
            segmentCount = segmentCount.coerceIn(4, 32),
            supportsRanges = manifest.protocol == StreamProtocol.DIRECT,
            mimeType = mime,
            savePath = targetFile.absolutePath,
            userAgent = manifest.userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value },
            referer = manifest.referer,
            cookieHeader = manifest.cookieHeader,
            isHlsStream = isHlsProto,
            isDashStream = manifest.protocol == StreamProtocol.DASH,
            streamConfigJson = configJson
        )

        val id = dao.insertTask(entity)
        scheduleQueuedTasks()
        return id
    }

    /**
     * Moves a queued or paused download to the very front of the queue so it starts immediately on the next slot.
     */
    suspend fun prioritizeTask(taskId: Long) {
        val task = dao.getTaskById(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.MUXING) {
            return
        }
        val priorityTs = (System.currentTimeMillis() - 365L * 86_400_000L).coerceAtLeast(1L)
        dao.prioritizeQueuedTask(taskId, priorityTs)
        if (task.status != DownloadStatus.QUEUED) {
            dao.updateTaskStatus(taskId, DownloadStatus.QUEUED, "")
        }
        scheduleQueuedTasks()
    }

    /**
     * Extracts high-quality audio (M4A / FLAC Lossless / Opus / WAV) from any completed video via FFmpeg.
     * Works seamlessly for both private and zero-duplication public MediaStore downloads.
     */
    suspend fun extractAudioFromTask(
        taskId: Long,
        format: String = "m4a"
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceTask = dao.getTaskById(taskId) ?: error("Download not found")
            val cleanExt = format.lowercase().removePrefix(".")
                .takeIf { it in setOf("m4a", "flac", "opus", "wav") } ?: "m4a"
            val stem = sourceTask.fileName.substringBeforeLast('.').ifBlank { "audio_track" }
            val uniqueName = storage.resolveUniqueFileName("${stem}_audio.$cleanExt")
            val targetFile = storage.confinedTargetFile(uniqueName)

            val outBytes = try {
                storage.withReadableLocalFile(sourceTask.savePath, sourceTask.mediaStoreUri, sourceTask.fileName) { srcFile ->
                    muxer.extractAudio(srcFile, targetFile, cleanExt)
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            val mime = when (cleanExt) {
                "flac" -> "audio/flac"
                "opus" -> "audio/ogg"
                "wav" -> "audio/wav"
                else -> "audio/mp4"
            }
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = mime,
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )

            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                url = sourceTask.url,
                finalUrl = sourceTask.finalUrl,
                fileName = uniqueName,
                category = DownloadCategory.AUDIO,
                status = DownloadStatus.COMPLETED,
                totalBytes = outBytes,
                downloadedBytes = outBytes,
                segmentCount = 1,
                supportsRanges = false,
                mimeType = mime,
                savePath = finalSavePath,
                mediaStoreUri = mediaUri,
                createdAt = now,
                completedAt = now
            )
            val id = dao.insertTask(entity)
            VeloxDownloadService.notifyCompleted(context, id, uniqueName, outBytes)
            entity.copy(id = id)
        }
    }

    /**
     * Losslessly remuxes a completed MKV / WebM / TS video into a fast-start MP4 container
     * for instant universal playback in Android Gallery & every player.
     */
    suspend fun remuxTaskToMp4(taskId: Long): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceTask = dao.getTaskById(taskId) ?: error("Download not found")
            val stem = sourceTask.fileName.substringBeforeLast('.').ifBlank { "remuxed_video" }
            val uniqueName = storage.resolveUniqueFileName("${stem}.mp4")
            val targetFile = storage.confinedTargetFile(uniqueName)

            val outBytes = try {
                storage.withReadableLocalFile(sourceTask.savePath, sourceTask.mediaStoreUri, sourceTask.fileName) { srcFile ->
                    muxer.remuxToContainer(srcFile, targetFile, "mp4")
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = "video/mp4",
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )

            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                url = sourceTask.url,
                finalUrl = sourceTask.finalUrl,
                fileName = uniqueName,
                category = DownloadCategory.VIDEO,
                status = DownloadStatus.COMPLETED,
                totalBytes = outBytes,
                downloadedBytes = outBytes,
                segmentCount = 1,
                supportsRanges = false,
                mimeType = "video/mp4",
                savePath = finalSavePath,
                mediaStoreUri = mediaUri,
                createdAt = now,
                completedAt = now
            )
            val id = dao.insertTask(entity)
            VeloxDownloadService.notifyCompleted(context, id, uniqueName, outBytes)
            entity.copy(id = id)
        }
    }

    /**
     * Losslessly strips the audio track from any completed video (-an -c:v copy -movflags +faststart).
     */
    suspend fun muteVideoTask(taskId: Long): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceTask = dao.getTaskById(taskId) ?: error("Download not found")
            val stem = sourceTask.fileName.substringBeforeLast('.').ifBlank { "muted_video" }
            val uniqueName = storage.resolveUniqueFileName("${stem}_muted.mp4")
            val targetFile = storage.confinedTargetFile(uniqueName)

            val outBytes = try {
                storage.withReadableLocalFile(sourceTask.savePath, sourceTask.mediaStoreUri, sourceTask.fileName) { srcFile ->
                    muxer.stripAudioFromVideo(srcFile, targetFile)
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = "video/mp4",
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )

            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                url = sourceTask.url,
                finalUrl = sourceTask.finalUrl,
                fileName = uniqueName,
                category = DownloadCategory.VIDEO,
                status = DownloadStatus.COMPLETED,
                totalBytes = outBytes,
                downloadedBytes = outBytes,
                segmentCount = 1,
                supportsRanges = false,
                mimeType = "video/mp4",
                savePath = finalSavePath,
                mediaStoreUri = mediaUri,
                createdAt = now,
                completedAt = now
            )
            val id = dao.insertTask(entity)
            VeloxDownloadService.notifyCompleted(context, id, uniqueName, outBytes)
            entity.copy(id = id)
        }
    }

    /**
     * Losslessly trims any completed video or audio file into a new clip with zero private duplication.
     */
    suspend fun trimMediaTask(
        taskId: Long,
        startSeconds: Double,
        endSeconds: Double
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceTask = dao.getTaskById(taskId) ?: error("Download not found")
            val ext = sourceTask.fileName.substringAfterLast('.', "").lowercase()
                .takeIf { it in setOf("mp4", "mkv", "webm", "mov", "m4a", "mp3", "opus", "flac", "wav") }
                ?: if (sourceTask.category == DownloadCategory.AUDIO) "m4a" else "mp4"
            val stem = sourceTask.fileName.substringBeforeLast('.').ifBlank { "media_clip" }
            val uniqueName = storage.resolveUniqueFileName("${stem}_clip.$ext")
            val targetFile = storage.confinedTargetFile(uniqueName)

            val outBytes = try {
                storage.withReadableLocalFile(sourceTask.savePath, sourceTask.mediaStoreUri, sourceTask.fileName) { srcFile ->
                    muxer.trimMediaLossless(srcFile, targetFile, startSeconds, endSeconds)
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            val mime = storage.resolveCleanMimeType(uniqueName, sourceTask.mimeType)
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = mime,
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )

            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                url = sourceTask.url,
                finalUrl = sourceTask.finalUrl,
                fileName = uniqueName,
                category = sourceTask.category,
                status = DownloadStatus.COMPLETED,
                totalBytes = outBytes,
                downloadedBytes = outBytes,
                segmentCount = 1,
                supportsRanges = false,
                mimeType = mime,
                savePath = finalSavePath,
                mediaStoreUri = mediaUri,
                createdAt = now,
                completedAt = now
            )
            val id = dao.insertTask(entity)
            VeloxDownloadService.notifyCompleted(context, id, uniqueName, outBytes)
            entity.copy(id = id)
        }
    }

    /**
     * Converts a clip (up to 15s) of any completed video into a smooth palette-optimized animated GIF.
     */
    suspend fun exportGifFromTask(
        taskId: Long,
        startSeconds: Double,
        durationSeconds: Double
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceTask = dao.getTaskById(taskId) ?: error("Download not found")
            val stem = sourceTask.fileName.substringBeforeLast('.').ifBlank { "animated_clip" }
            val uniqueName = storage.resolveUniqueFileName("${stem}.gif")
            val targetFile = storage.confinedTargetFile(uniqueName)

            val outBytes = try {
                storage.withReadableLocalFile(sourceTask.savePath, sourceTask.mediaStoreUri, sourceTask.fileName) { srcFile ->
                    muxer.exportAnimatedGif(srcFile, targetFile, startSeconds, durationSeconds)
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = "image/gif",
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )

            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                url = sourceTask.url,
                finalUrl = sourceTask.finalUrl,
                fileName = uniqueName,
                category = DownloadCategory.IMAGE,
                status = DownloadStatus.COMPLETED,
                totalBytes = outBytes,
                downloadedBytes = outBytes,
                segmentCount = 1,
                supportsRanges = false,
                mimeType = "image/gif",
                savePath = finalSavePath,
                mediaStoreUri = mediaUri,
                createdAt = now,
                completedAt = now
            )
            val id = dao.insertTask(entity)
            VeloxDownloadService.notifyCompleted(context, id, uniqueName, outBytes)
            entity.copy(id = id)
        }
    }

    suspend fun inspectArchiveTask(taskId: Long): ArchiveSummary = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext ArchiveSummary()
        runCatching {
            storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { file ->
                ArchiveEngine.inspectArchive(file, task.fileName)
            }
        }.getOrDefault(ArchiveSummary())
    }

    suspend fun extractArchiveTask(taskId: Long): Result<ArchiveExtractResult> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Archive download not found")
            storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { file ->
                ArchiveEngine.extractArchive(
                    archiveFile = file,
                    displayName = task.fileName,
                    storage = storage,
                    exportToPublicDownloads = currentSettings.exportToPublicDownloads
                )
            }
        }
    }

    /**
     * Signals an active live protocol recording (RTMP/RTSP/SRT/Live) to finish gracefully
     * and finalize its captured bytes into a playable completed video file.
     */
    fun stopAndSaveLiveTask(taskId: Long): Boolean {
        val handle = activeHandles[taskId] ?: return false
        handle.stopAndSaveRequested.set(true)
        return true
    }

    /**
     * Fetches an HTML webpage safely (max 6 MB, HTTP/HTTPS only) and runs the specialized
     * ArticleExtractor to isolate strictly the main article content.
     */
    suspend fun extractArticleFromUrl(
        url: String,
        userAgent: String = currentSettings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<ExtractedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = url.trim()
            require(ArticleExtractor.isSafeHttpUrl(cleanUrl)) { "Only HTTP and HTTPS webpage links are supported" }
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value })
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .apply {
                    if (referer.isNotBlank()) header("Referer", referer)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()

            val (finalUrl, html) = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} while loading article")
                val body = resp.body ?: error("Empty response from webpage")
                val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val bytes = body.byteStream().use { it.readNBytes(MAX_HTML_FETCH_BYTES) }
                resp.request.url.toString() to String(bytes, charset)
            }
            val extracted = ArticleExtractor.extract(html, finalUrl)
            if (extracted.wordCount < 15 && extracted.blocks.isEmpty()) {
                error("Could not find readable article text on this page — try opening it in Browser")
            }
            extracted
        }
    }

    /**
     * Runs the specialized ArticleExtractor on raw HTML already captured from the Browser WebView
     * or imported from a local .html/.htm file.
     */
    suspend fun extractArticleFromHtml(
        html: String,
        sourceUrl: String
    ): Result<ExtractedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            require(html.isNotBlank()) { "HTML content is empty" }
            val extracted = ArticleExtractor.extract(html.take(MAX_HTML_FETCH_BYTES), sourceUrl)
            if (extracted.wordCount < 10 && extracted.blocks.isEmpty()) {
                error("No readable article section detected on this page")
            }
            extracted
        }
    }

    /**
     * Converts an isolated ExtractedArticle into a clean PDF, Reader HTML, Markdown, or Plain Text file,
     * exports to Downloads/DownloaderX via MediaStore, and records it in the Downloads library.
     */
    suspend fun exportArticle(
        article: ExtractedArticle,
        options: ArticleExportOptions
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val baseStem = options.fileName.trim().ifBlank { article.title }
                .removeSuffix(".pdf")
                .removeSuffix(".html")
                .removeSuffix(".htm")
                .removeSuffix(".md")
                .removeSuffix(".txt")
            val desiredName = UrlParser.sanitizeFileName("${baseStem.take(120)}.${options.format.extension}")
            val uniqueName = storage.resolveUniqueFileName(desiredName)
            val targetFile = storage.confinedTargetFile(uniqueName)

            val finalBytes = when (options.format) {
                ArticleExportFormat.PDF -> {
                    articlePdfRenderer.renderToPdf(
                        article = article,
                        options = options,
                        outputFile = targetFile,
                        userAgent = currentSettings.defaultUserAgentPreset.value
                    )
                }
                ArticleExportFormat.READER_HTML -> {
                    val content = ArticleExtractor.toCleanReaderHtml(article, options.pdfTheme, options.includeImages)
                    targetFile.writeText(content, Charsets.UTF_8)
                    targetFile.length()
                }
                ArticleExportFormat.MARKDOWN -> {
                    val content = ArticleExtractor.toMarkdown(article, options.includeImages)
                    targetFile.writeText(content, Charsets.UTF_8)
                    targetFile.length()
                }
                ArticleExportFormat.PLAIN_TEXT -> {
                    val content = ArticleExtractor.toPlainText(article)
                    targetFile.writeText(content, Charsets.UTF_8)
                    targetFile.length()
                }
            }

            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = options.format.mimeType,
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )

            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                url = article.sourceUrl.ifBlank { "article://local" },
                finalUrl = article.sourceUrl.ifBlank { "article://local" },
                fileName = uniqueName,
                category = DownloadCategory.DOCUMENT,
                status = DownloadStatus.COMPLETED,
                totalBytes = finalBytes,
                downloadedBytes = finalBytes,
                segmentCount = 1,
                supportsRanges = false,
                mimeType = options.format.mimeType,
                savePath = finalSavePath,
                mediaStoreUri = mediaUri,
                createdAt = now,
                completedAt = now
            )
            val id = dao.insertTask(entity)
            VeloxDownloadService.notifyCompleted(context, id, uniqueName, finalBytes)
            entity.copy(id = id)
        }
    }

    suspend fun enqueueDownload(
        url: String,
        explicitFileName: String = "",
        segmentCount: Int = currentSettings.defaultSegments,
        userAgent: String = currentSettings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = "",
        expectedChecksum: String = "",
        preProbed: ProbeResult? = null
    ): Long {
        val isLiveProto = preProbed?.isLiveProtocol ?: CategoryClassifier.isLiveStreamProtocolUrl(url)
        val isHls = preProbed?.isHlsStream ?: CategoryClassifier.isHlsUrlOrMime(url, preProbed?.mimeType)
        val isDash = preProbed?.isDashStream ?: CategoryClassifier.isDashUrlOrMime(url, preProbed?.mimeType)
        val rawName = explicitFileName.trim().ifBlank {
            preProbed?.suggestedFileName ?: UrlParser.extractFileName(url, null, preProbed?.mimeType)
        }
        val normalizedName = if ((isHls || isDash || isLiveProto) && !rawName.endsWith(".mp4", ignoreCase = true) &&
            !rawName.endsWith(".ts", ignoreCase = true) && !rawName.endsWith(".mkv", ignoreCase = true) &&
            !rawName.endsWith(".webm", ignoreCase = true)
        ) {
            UrlParser.sanitizeFileName(rawName.substringBeforeLast('.') + ".mp4")
        } else {
            UrlParser.sanitizeFileName(rawName)
        }

        val uniqueName = storage.resolveUniqueFileName(normalizedName)
        val targetFile = storage.confinedTargetFile(uniqueName)

        val entity = DownloadTaskEntity(
            url = url.trim(),
            finalUrl = preProbed?.finalUrl ?: url.trim(),
            fileName = uniqueName,
            category = preProbed?.category ?: CategoryClassifier.classify(uniqueName, preProbed?.mimeType),
            status = DownloadStatus.QUEUED,
            totalBytes = preProbed?.contentLength ?: -1L,
            downloadedBytes = 0L,
            segmentCount = segmentCount.coerceIn(1, 32),
            supportsRanges = preProbed?.supportsRanges ?: false,
            etag = preProbed?.etag.orEmpty(),
            mimeType = preProbed?.mimeType ?: if (isLiveProto) "video/mp4" else "application/octet-stream",
            savePath = targetFile.absolutePath,
            userAgent = userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value },
            referer = referer.trim(),
            cookieHeader = cookieHeader.trim(),
            isHlsStream = isHls,
            isDashStream = isDash,
            expectedChecksum = expectedChecksum.trim().lowercase()
        )

        val id = dao.insertTask(entity)
        scheduleQueuedTasks()
        return id
    }

    suspend fun importBlobBytes(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        bytes: ByteArray
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = storage.resolveUniqueFileName(UrlParser.sanitizeFileName(fileName))
            val targetFile = storage.confinedTargetFile(safeName)
            targetFile.writeBytes(bytes)
            val cleanMime = storage.resolveCleanMimeType(safeName, mimeType)
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = safeName,
                mimeType = cleanMime,
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )
            val now = System.currentTimeMillis()
            val id = dao.insertTask(
                DownloadTaskEntity(
                    url = sourceUrl,
                    finalUrl = sourceUrl,
                    fileName = safeName,
                    category = CategoryClassifier.classify(safeName, cleanMime),
                    status = DownloadStatus.COMPLETED,
                    totalBytes = bytes.size.toLong(),
                    downloadedBytes = bytes.size.toLong(),
                    segmentCount = 1,
                    supportsRanges = false,
                    mimeType = cleanMime,
                    savePath = finalSavePath,
                    mediaStoreUri = mediaUri,
                    createdAt = now,
                    completedAt = now
                )
            )
            VeloxDownloadService.notifyCompleted(context, id, safeName, bytes.size.toLong())
            id
        }
    }

    /**
     * Imports a chunked Blob / MediaRecorder capture staged in a temporary cache file (up to 128 MB)
     * without holding the payload in RAM or duplicating it inside App Data.
     */
    suspend fun importBlobFile(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        tempFile: File
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            require(tempFile.exists() && tempFile.length() > 0L) { "Captured file is empty" }
            val safeName = storage.resolveUniqueFileName(UrlParser.sanitizeFileName(fileName))
            val targetFile = storage.confinedTargetFile(safeName)
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            val finalBytes = targetFile.length()
            val cleanMime = storage.resolveCleanMimeType(safeName, mimeType)
            val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = safeName,
                mimeType = cleanMime,
                exportToPublicDownloads = currentSettings.exportToPublicDownloads
            )
            val now = System.currentTimeMillis()
            val id = dao.insertTask(
                DownloadTaskEntity(
                    url = sourceUrl,
                    finalUrl = sourceUrl,
                    fileName = safeName,
                    category = CategoryClassifier.classify(safeName, cleanMime),
                    status = DownloadStatus.COMPLETED,
                    totalBytes = finalBytes,
                    downloadedBytes = finalBytes,
                    segmentCount = 1,
                    supportsRanges = false,
                    mimeType = cleanMime,
                    savePath = finalSavePath,
                    mediaStoreUri = mediaUri,
                    createdAt = now,
                    completedAt = now
                )
            )
            VeloxDownloadService.notifyCompleted(context, id, safeName, finalBytes)
            id
        }.also {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }

    suspend fun inspectLocalMedia(taskId: Long): MediaCodecDetails = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext MediaCodecDetails()
        if (task.savePath.isNotBlank()) {
            val file = File(task.savePath)
            if (file.exists() && storage.isInsideDownloadsDir(file)) {
                return@withContext MediaInspector.inspectLocalFile(file)
            }
        }
        if (task.mediaStoreUri.isNotBlank()) {
            return@withContext MediaInspector.inspectContentUri(context, task.mediaStoreUri)
        }
        MediaCodecDetails()
    }

    suspend fun pauseTask(taskId: Long) {
        val currentStatus = dao.getTaskById(taskId)?.status
        val handle = activeHandles.remove(taskId)
        handle?.abortNow()
        if (currentStatus == DownloadStatus.MUXING) muxer.cancelTask(taskId)
        speedTracker.clearTask(taskId)
        dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, "")
        scheduleQueuedTasks()
    }

    suspend fun resumeTask(taskId: Long) {
        val task = dao.getTaskById(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED) return
        if (currentSettings.wifiOnly && !isOnUnmeteredWifi()) {
            dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, WIFI_WAIT_REASON)
            return
        }
        if (currentSettings.pauseOnLowBattery && isBatteryCriticallyLow()) {
            dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, LOW_BATTERY_REASON)
            return
        }
        dao.updateTaskStatus(taskId, DownloadStatus.QUEUED, "")
        scheduleQueuedTasks()
    }

    suspend fun retryTask(taskId: Long) {
        val task = dao.getTaskById(taskId) ?: return
        pauseTask(taskId)
        probeCache.keys.removeIf { it.startsWith("${task.url}|") || it.startsWith("${task.finalUrl}|") }
        storage.partFileFor(task.savePath).delete()
        storage.deleteStreamCachesForTask(taskId)
        dao.deleteSegmentsForTask(taskId)
        dao.updateTask(
            task.copy(
                status = DownloadStatus.QUEUED,
                downloadedBytes = 0L,
                errorMessage = "",
                computedSha256 = ""
            )
        )
        scheduleQueuedTasks()
    }

    /**
     * Replaces an expired CDN/temporary download URL while preserving existing .part data and segments.
     */
    suspend fun updateTaskUrl(taskId: Long, newUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = UrlParser.extractFirstUrl(newUrl)
                ?: throw IllegalArgumentException("Enter a valid HTTP or HTTPS link")
            val oldTask = dao.getTaskById(taskId)
            pauseTask(taskId)
            if (oldTask != null) {
                probeCache.keys.removeIf { it.startsWith("${oldTask.url}|") || it.startsWith("${oldTask.finalUrl}|") }
            }
            probeCache.keys.removeIf { it.startsWith("$clean|") }
            dao.updateTaskUrl(taskId, clean)
            resumeTask(taskId)
        }
    }

    /**
     * Renames a download task and its backing file cleanly on disk.
     */
    suspend fun renameTask(taskId: Long, newFileName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Download not found")
            if (task.status.isActive) error("Pause the download before renaming")

            val sanitized = UrlParser.sanitizeFileName(newFileName)
            if (sanitized == task.fileName) return@runCatching
            val unique = storage.resolveUniqueFileName(sanitized)
            val newTarget = storage.confinedTargetFile(unique)

            val updatedSavePath = if (task.savePath.isNotBlank()) {
                val oldFile = File(task.savePath)
                if (oldFile.exists() && storage.isInsideDownloadsDir(oldFile)) {
                    if (!oldFile.renameTo(newTarget)) {
                        oldFile.copyTo(newTarget, overwrite = true)
                        oldFile.delete()
                    }
                }
                val oldPart = storage.partFileFor(task.savePath)
                if (oldPart.exists() && storage.isInsideDownloadsDir(oldPart)) {
                    val newPart = storage.partFileFor(newTarget.absolutePath)
                    oldPart.renameTo(newPart)
                }
                newTarget.absolutePath
            } else {
                ""
            }

            dao.updateTaskFileName(
                taskId = taskId,
                fileName = unique,
                savePath = updatedSavePath,
                category = CategoryClassifier.classify(unique, task.mimeType)
            )
            storage.renameMediaStoreEntry(task.mediaStoreUri, unique)
        }
    }

    suspend fun deleteTask(taskId: Long, deleteFileFromDisk: Boolean) {
        val task = dao.getTaskById(taskId)
        val handle = activeHandles.remove(taskId)
        handle?.abortNow()
        if (task?.status == DownloadStatus.MUXING) muxer.cancelTask(taskId)
        speedTracker.clearTask(taskId)
        storage.deleteStreamCachesForTask(taskId)
        if (task != null) {
            if (task.savePath.isNotBlank()) {
                storage.partFileFor(task.savePath).delete()
                val f = File(task.savePath)
                // Always remove private duplicate if already exported, or when deleteFileFromDisk is requested
                val hasPublicCopy = task.mediaStoreUri.isNotBlank() && storage.isMediaStoreUriReadable(task.mediaStoreUri)
                if ((deleteFileFromDisk || hasPublicCopy) && storage.isInsideDownloadsDir(f)) {
                    runCatching { f.delete() }
                }
            }
            if (deleteFileFromDisk && task.mediaStoreUri.isNotBlank()) {
                storage.deleteMediaStoreEntry(task.mediaStoreUri)
            }
        }
        dao.deleteTaskById(taskId)
        scheduleQueuedTasks()
    }

    suspend fun deleteTasks(taskIds: Collection<Long>, deleteFilesFromDisk: Boolean) {
        for (id in taskIds) {
            val handle = activeHandles.remove(id)
            handle?.abortNow()
            muxer.cancelTask(id)
            speedTracker.clearTask(id)
            storage.deleteStreamCachesForTask(id)
            val task = dao.getTaskById(id)
            if (task != null) {
                if (task.savePath.isNotBlank()) {
                    storage.partFileFor(task.savePath).delete()
                    val f = File(task.savePath)
                    val hasPublicCopy = task.mediaStoreUri.isNotBlank() && storage.isMediaStoreUriReadable(task.mediaStoreUri)
                    if ((deleteFilesFromDisk || hasPublicCopy) && storage.isInsideDownloadsDir(f)) {
                        runCatching { f.delete() }
                    }
                }
                if (deleteFilesFromDisk && task.mediaStoreUri.isNotBlank()) {
                    storage.deleteMediaStoreEntry(task.mediaStoreUri)
                }
            }
            dao.deleteTaskById(id)
        }
        scheduleQueuedTasks()
    }

    suspend fun pauseAll(reason: String = "") = pauseAllInternal(reason)

    suspend fun resumeAll() {
        val paused = dao.getTasksByStatus(DownloadStatus.PAUSED) + dao.getTasksByStatus(DownloadStatus.FAILED)
        for (task in paused) {
            dao.updateTaskStatus(task.id, DownloadStatus.QUEUED, "")
        }
        scheduleQueuedTasks()
    }

    suspend fun clearCompleted() = withContext(Dispatchers.IO) {
        val completed = dao.getTasksByStatus(DownloadStatus.COMPLETED)
        for (task in completed) {
            if (task.savePath.isNotBlank()) {
                val f = File(task.savePath)
                if (storage.isInsideDownloadsDir(f) && f.exists()) {
                    // If exported to public Downloads, always remove private duplicate;
                    // if private-only, remove orphaned private file when clearing completed history
                    val hasPublicCopy = task.mediaStoreUri.isNotBlank() && storage.isMediaStoreUriReadable(task.mediaStoreUri)
                    if (hasPublicCopy) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
        dao.deleteCompletedTasks()
        onCheckpointDatabase()
    }

    suspend fun clearTempPartFiles(): Int = withContext(Dispatchers.IO) {
        val report = reclaimAppStorage(purgeBrowserData = currentSettings.ephemeralBrowserMode)
        report.deletedFilesCount + report.deduplicatedTasksCount
    }

    /**
     * Deep Storage & Cache Reclamation:
     * 1) Deduplicates any completed tasks that still have an old private copy alongside a valid MediaStore file
     * 2) Deletes all orphaned private files, leftover .veloxpart, .hls_*, .dash_*, .audio_* temp artifacts
     * 3) Purges internal & external caches (plus WebView app_webview Data/Cache when requested)
     * 4) Truncates SQLite WAL so database footprint shrinks immediately
     */
    suspend fun reclaimAppStorage(purgeBrowserData: Boolean = true): StorageCleanupReport = withContext(Dispatchers.IO) {
        var totalReclaimed = 0L
        var totalDeletedFiles = 0
        var deduplicatedTasks = 0

        val allTasks = dao.getAllTasksSnapshot()
        val retainedPaths = HashSet<String>()
        val activePartPaths = HashSet<String>()
        val retainedStreamCaches = HashSet<String>()

        for (task in allTasks) {
            val isActiveOrIncomplete = task.status != DownloadStatus.COMPLETED
            if (isActiveOrIncomplete) {
                storage.streamCacheDirsForTask(task.id).forEach { dir ->
                    runCatching { dir.canonicalPath }.getOrNull()?.let { retainedStreamCaches.add(it) }
                }
            }
            if (isActiveOrIncomplete && task.savePath.isNotBlank()) {
                runCatching { File(task.savePath).canonicalPath }.getOrNull()?.let { retainedPaths.add(it) }
                runCatching { storage.partFileFor(task.savePath).canonicalPath }.getOrNull()?.let { activePartPaths.add(it) }
            } else if (task.status == DownloadStatus.COMPLETED && task.savePath.isNotBlank()) {
                val localFile = File(task.savePath)
                val hasValidPublicCopy = task.mediaStoreUri.isNotBlank() && storage.isMediaStoreUriReadable(task.mediaStoreUri)
                if (hasValidPublicCopy) {
                    if (localFile.exists() && storage.isInsideDownloadsDir(localFile)) {
                        val size = localFile.length()
                        if (localFile.delete()) {
                            totalReclaimed += size
                            totalDeletedFiles++
                        }
                    }
                    dao.clearTaskSavePath(task.id)
                    deduplicatedTasks++
                } else if (localFile.exists()) {
                    runCatching { localFile.canonicalPath }.getOrNull()?.let { retainedPaths.add(it) }
                }
            }
        }

        val (orphanCount, orphanBytes) = storage.purgeOrphanedPrivateFiles(
            retainedCanonicalPaths = retainedPaths,
            activePartCanonicalPaths = activePartPaths,
            hasActiveDownloads = activeHandles.isNotEmpty(),
            retainedStreamCacheCanonicalPaths = retainedStreamCaches
        )
        totalDeletedFiles += orphanCount
        totalReclaimed += orphanBytes

        if (purgeBrowserData) {
            val (webCount, webBytes) = storage.purgeWebViewStorageAndCache(clearCookiesAndSiteData = true)
            totalDeletedFiles += webCount
            totalReclaimed += webBytes
        }

        if (activeHandles.isEmpty()) {
            val (cacheCount, cacheBytes) = storage.purgeAppCaches()
            totalDeletedFiles += cacheCount
            totalReclaimed += cacheBytes
        }

        onCheckpointDatabase()

        StorageCleanupReport(
            reclaimedBytes = totalReclaimed,
            deletedFilesCount = totalDeletedFiles,
            deduplicatedTasksCount = deduplicatedTasks
        )
    }

    suspend fun purgeBrowserStorage(clearCookies: Boolean = true): Long = withContext(Dispatchers.IO) {
        val (_, bytes) = storage.purgeWebViewStorageAndCache(clearCookiesAndSiteData = clearCookies)
        bytes
    }

    suspend fun computeFileSha256(taskId: Long): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Download not found")
            val hex = storage.computeSha256(task.savePath, task.mediaStoreUri)
            dao.updateComputedSha256(taskId, hex)
            hex
        }
    }

    fun inspectStorageBreakdown(): StorageBreakdown = storage.inspectStorageBreakdown()
    fun calculateLocalStorageBytes(): Long = storage.calculateLocalStorageBytes()
    fun calculateAvailableStorageBytes(): Long = storage.calculateAvailableStorageBytes()

    private suspend fun pauseAllInternal(reason: String = "") {
        val handles = activeHandles.values.toList()
        activeHandles.clear()
        handles.forEach {
            it.abortNow()
            speedTracker.clearTask(it.taskId)
        }
        muxer.cancelAllActive()
        dao.pauseAllActiveTasksInDb(reason)
        syncForegroundService(0)
    }

    private suspend fun resumeNetworkWaitingTasks(allowWifiTasks: Boolean) {
        val paused = dao.getTasksByStatus(DownloadStatus.PAUSED)
        var resumedAny = false
        for (task in paused) {
            val shouldResume = (allowWifiTasks && task.errorMessage == WIFI_WAIT_REASON) ||
                (currentSettings.autoRetry && task.errorMessage == NETWORK_WAIT_REASON && allowWifiTasks)
            if (shouldResume) {
                dao.updateTaskStatus(task.id, DownloadStatus.QUEUED, "")
                resumedAny = true
            }
        }
        if (resumedAny) scheduleQueuedTasks()
    }

    private suspend fun scheduleQueuedTasks() {
        schedulerMutex.withLock {
            val settings = preferences.settingsFlow.first()
            currentSettings = settings
            if (settings.wifiOnly && !isOnUnmeteredWifi()) return
            if (settings.pauseOnLowBattery && isBatteryCriticallyLow()) return

            val slotsAvailable = settings.maxConcurrentTasks - activeHandles.size
            if (slotsAvailable <= 0) return

            val queued = dao.getTasksByStatus(DownloadStatus.QUEUED)
            for (task in queued.take(slotsAvailable)) {
                if (activeHandles.containsKey(task.id)) continue
                launchTaskWorker(task.id, task.fileName)
            }
            if (activeHandles.isNotEmpty()) {
                ensureTelemetryLoopRunning()
                syncForegroundService(activeHandles.size)
            }
        }
    }

    private fun launchTaskWorker(taskId: Long, initialFileName: String) {
        val segmentsList = CopyOnWriteArrayList<MutableSegmentRuntime>()
        val totalBytesAtomic = AtomicLong(-1L)
        val downloadedAtomic = AtomicLong(0L)
        val nextSegIdx = AtomicInteger(0)
        val activeCalls = CopyOnWriteArrayList<Call>()
        val stopAndSaveFlag = AtomicBoolean(false)

        lateinit var handle: ActiveTaskHandle
        // CoroutineStart.LAZY guarantees activeHandles[taskId] is registered BEFORE worker execution or finally() can ever run
        val job = engineScope.launch(start = CoroutineStart.LAZY) {
            try {
                executeTask(
                    taskId = taskId,
                    totalBytesAtomic = totalBytesAtomic,
                    downloadedAtomic = downloadedAtomic,
                    segmentsList = segmentsList,
                    nextSegIdx = nextSegIdx,
                    stopAndSaveFlag = stopAndSaveFlag,
                    onFileNameResolved = { handle.fileName = it },
                    registerCall = { activeCalls.add(it) },
                    unregisterCall = { activeCalls.remove(it) }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val isNetworkDrop = (t is IOException || t.cause is IOException) && !hasActiveInternet()
                if (isNetworkDrop && currentSettings.autoRetry) {
                    dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, NETWORK_WAIT_REASON)
                } else {
                    val msg = t.message?.take(220) ?: "Transfer interrupted"
                    dao.updateTaskStatus(taskId, DownloadStatus.FAILED, msg)
                }
            } finally {
                activeHandles.remove(taskId)
                speedTracker.clearTask(taskId)
                scheduleQueuedTasks()
            }
        }

        handle = ActiveTaskHandle(
            taskId = taskId,
            fileName = initialFileName,
            job = job,
            totalBytes = totalBytesAtomic,
            downloadedBytes = downloadedAtomic,
            segments = segmentsList,
            nextSegmentIndex = nextSegIdx,
            activeCalls = activeCalls,
            stopAndSaveRequested = stopAndSaveFlag
        )
        activeHandles[taskId] = handle
        job.start()
    }

    private suspend fun executeTask(
        taskId: Long,
        totalBytesAtomic: AtomicLong,
        downloadedAtomic: AtomicLong,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger,
        stopAndSaveFlag: AtomicBoolean,
        onFileNameResolved: (String) -> Unit,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ) {
        var task = dao.getTaskById(taskId) ?: return
        val settings = currentSettings

        val isLiveProtoUrl = CategoryClassifier.isLiveStreamProtocolUrl(task.finalUrl)
        if (!isLiveProtoUrl && !task.isHlsStream && !task.isDashStream && (task.totalBytes <= 0L || !task.supportsRanges)) {
            dao.updateTaskStatus(taskId, DownloadStatus.PROBING, "")
            val probe = probeUrl(task.url, task.userAgent, task.referer, task.cookieHeader).getOrNull()
            if (probe != null) {
                if (probe.isHtmlPage && !task.fileName.endsWith(".html", ignoreCase = true) && !task.fileName.endsWith(".htm", ignoreCase = true)) {
                    dao.deleteTaskById(taskId)
                    _webpageCaptureRequests.tryEmit(probe.finalUrl)
                    return
                }
                val shouldAdoptProbeName = task.fileName.startsWith("download_") ||
                    task.fileName.endsWith(".bin") ||
                    (probe.isAdaptiveStream && !task.fileName.endsWith(".mp4", ignoreCase = true) &&
                        !task.fileName.endsWith(".mkv", ignoreCase = true) && !task.fileName.endsWith(".webm", ignoreCase = true))
                val updatedName = if (shouldAdoptProbeName) {
                    storage.resolveUniqueFileName(probe.suggestedFileName)
                } else {
                    task.fileName
                }
                val updatedPath = if (updatedName != task.fileName || task.savePath.isBlank()) {
                    storage.confinedTargetFile(updatedName).absolutePath
                } else {
                    task.savePath
                }
                task = task.copy(
                    finalUrl = probe.finalUrl,
                    fileName = updatedName,
                    category = CategoryClassifier.classify(updatedName, probe.mimeType),
                    totalBytes = probe.contentLength,
                    supportsRanges = probe.supportsRanges,
                    mimeType = probe.mimeType,
                    etag = probe.etag,
                    savePath = updatedPath,
                    isHlsStream = probe.isHlsStream,
                    isDashStream = probe.isDashStream
                )
                onFileNameResolved(updatedName)
                dao.updateTask(task)
            }
        }

        if (task.totalBytes > 0L && !storage.hasSufficientSpace(task.totalBytes)) {
            throw IllegalStateException("Not enough free device storage for this file")
        }

        totalBytesAtomic.set(task.totalBytes)
        dao.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, "")

        val finalFile = if (task.savePath.isNotBlank()) File(task.savePath) else storage.confinedTargetFile(task.fileName)
        finalFile.parentFile?.mkdirs()
        val partFile = storage.partFileFor(finalFile.absolutePath)
        val bufferSizeBytes = settings.bufferSizeKb * 1024
        val selection = if (task.streamConfigJson.isNotBlank()) {
            runCatching { json.decodeFromString<StreamSelectionSpec>(task.streamConfigJson) }.getOrNull()
        } else null

        if (CategoryClassifier.isLiveStreamProtocolUrl(task.finalUrl) ||
            selection?.protocol == StreamProtocol.RTMP ||
            selection?.protocol == StreamProtocol.RTSP ||
            selection?.protocol == StreamProtocol.LIVE_STREAM
        ) {
            val container = selection?.outputContainer?.ifBlank { "mp4" }
                ?: finalFile.extension.lowercase().ifBlank { "mp4" }
            liveRecorder.recordStream(
                streamUrl = task.finalUrl,
                outputFile = partFile,
                outputContainer = container,
                audioOnly = selection?.audioOnly == true,
                userAgent = task.userAgent,
                referer = task.referer,
                cookieHeader = task.cookieHeader,
                stopAndSaveRequested = stopAndSaveFlag,
                onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                onProgressBytes = { doneBytes -> downloadedAtomic.set(doneBytes) }
            )
        } else if (task.isDashStream || CategoryClassifier.isDashUrlOrMime(task.finalUrl, task.mimeType)) {
            dashDownloader.downloadDashStream(
                taskId = taskId,
                mpdUrl = task.finalUrl,
                outputFile = partFile,
                selection = selection,
                userAgent = task.userAgent,
                referer = task.referer,
                cookieHeader = task.cookieHeader,
                maxParallelWorkers = effectiveWorkerCap(task.segmentCount.coerceIn(6, 24)),
                autoRetry = settings.autoRetry,
                registerCall = registerCall,
                unregisterCall = unregisterCall,
                onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                onProgressEstimate = { doneBytes, estTotal ->
                    downloadedAtomic.set(doneBytes)
                    totalBytesAtomic.set(estTotal)
                },
                onMuxingStarted = {
                    engineScope.launch { dao.updateTaskStatus(taskId, DownloadStatus.MUXING, "") }
                }
            )
        } else if (task.isHlsStream || CategoryClassifier.isHlsUrlOrMime(task.finalUrl, task.mimeType)) {
            hlsDownloader.downloadHlsStream(
                taskId = taskId,
                playlistUrl = task.finalUrl,
                outputFile = partFile,
                selection = selection,
                userAgent = task.userAgent,
                referer = task.referer,
                cookieHeader = task.cookieHeader,
                maxParallelWorkers = effectiveWorkerCap(task.segmentCount.coerceIn(6, 24)),
                autoRetry = settings.autoRetry,
                registerCall = registerCall,
                unregisterCall = unregisterCall,
                onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                onProgressEstimate = { doneBytes, estTotal ->
                    downloadedAtomic.set(doneBytes)
                    totalBytesAtomic.set(estTotal)
                },
                onMuxingStarted = {
                    engineScope.launch { dao.updateTaskStatus(taskId, DownloadStatus.MUXING, "") }
                }
            )
        } else {
            val optimalSegments = effectiveWorkerCap(
                segmentDownloader.computeOptimalSegments(
                    totalBytes = task.totalBytes,
                    requestedMax = task.segmentCount,
                    turboEnabled = settings.turboModeEnabled
                )
            )
            val canMultiSegment = task.supportsRanges &&
                task.totalBytes >= SegmentDownloader.MIN_MULTI_SEGMENT_BYTES &&
                optimalSegments > 1

            if (canMultiSegment) {
                segmentDownloader.downloadMultiSegmentOrFallback(
                    task = task,
                    workerCount = optimalSegments,
                    partFile = partFile,
                    totalBytesAtomic = totalBytesAtomic,
                    downloadedAtomic = downloadedAtomic,
                    segmentsList = segmentsList,
                    nextSegIdx = nextSegIdx,
                    bufferSizeBytes = bufferSizeBytes,
                    registerCall = registerCall,
                    unregisterCall = unregisterCall
                )
            } else {
                segmentDownloader.runSingleStreamDownload(
                    task = task,
                    partFile = partFile,
                    totalBytesAtomic = totalBytesAtomic,
                    downloadedAtomic = downloadedAtomic,
                    bufferSizeBytes = bufferSizeBytes,
                    registerCall = registerCall,
                    unregisterCall = unregisterCall
                )
            }

            if (selection?.audioOnly == true) {
                dao.updateTaskStatus(taskId, DownloadStatus.MUXING, "")
                val extractedTemp = File(finalFile.parentFile, ".audio_${System.currentTimeMillis()}.${selection.outputContainer.ifBlank { "m4a" }}")
                try {
                    muxer.extractAudio(partFile, extractedTemp, selection.outputContainer.ifBlank { "m4a" }, taskId = taskId)
                    partFile.delete()
                    if (!extractedTemp.renameTo(partFile)) {
                        extractedTemp.copyTo(partFile, overwrite = true)
                        extractedTemp.delete()
                    }
                } catch (t: Throwable) {
                    extractedTemp.delete()
                    throw t
                }
            }
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }

        val finalSize = finalFile.length()
        if (finalSize <= 0L && task.totalBytes != 0L) {
            runCatching { finalFile.delete() }
            throw IllegalStateException("Server returned an empty file (0 B)")
        }

        // Automatic SHA-256 verification when an expected checksum was supplied
        if (task.expectedChecksum.isNotBlank()) {
            val expectedClean = task.expectedChecksum.trim().lowercase()
            val computed = storage.computeSha256(finalFile.absolutePath, "")
            dao.updateComputedSha256(taskId, computed)
            if (computed != expectedClean) {
                runCatching { finalFile.delete() }
                throw IllegalStateException("SHA-256 checksum mismatch (got ${computed.take(12)}…)")
            }
        }

        val resolvedMime = storage.resolveCleanMimeType(task.fileName, task.mimeType)
        val (finalSavePath, mediaUri) = storage.finalizeCompletedFile(
            privateFile = finalFile,
            displayName = task.fileName,
            mimeType = resolvedMime,
            exportToPublicDownloads = currentSettings.exportToPublicDownloads
        )

        dao.markTaskCompleted(
            taskId = taskId,
            finalBytes = finalSize,
            savePath = finalSavePath,
            mediaStoreUri = mediaUri,
            completedAt = System.currentTimeMillis()
        )
        VeloxDownloadService.notifyCompleted(context, taskId, task.fileName, finalSize)
    }

    private fun buildRequest(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Request.Builder {
        return Request.Builder()
            .url(url)
            .header("User-Agent", userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value })
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("Connection", "keep-alive")
            .apply {
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
    }

    private fun hasActiveInternet(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isOnUnmeteredWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun isBatteryCriticallyLow(): Boolean {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (isCharging) return false
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return false
        val pct = (level * 100) / scale
        return pct < 15
    }

    private fun isPowerSaveOrThermallyThrottled(): Boolean {
        return runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return false
            pm.isPowerSaveMode || pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        }.getOrDefault(false)
    }

    /**
     * Gentle thermal & battery-saver governor: scales back parallel worker count smoothly
     * if Android Battery Saver is active or thermal pressure reaches MODERATE+, preventing
     * overheating and excessive battery drain without stopping transfers.
     */
    private fun effectiveWorkerCap(requested: Int): Int {
        return if (isPowerSaveOrThermallyThrottled()) {
            requested.coerceAtMost(6)
        } else {
            requested
        }
    }

    private fun syncForegroundService(activeCount: Int) {
        if (activeCount > 0) {
            VeloxDownloadService.start(context)
        } else {
            VeloxDownloadService.stop(context)
        }
    }

    companion object {
        private const val WIFI_WAIT_REASON = "Waiting for Wi-Fi connection"
        private const val NETWORK_WAIT_REASON = "Waiting for network to return"
        private const val LOW_BATTERY_REASON = "Paused — low battery (<15%)"
        private const val FOREGROUND_TELEMETRY_MS = 300L
        private const val POWER_SAVE_TELEMETRY_MS = 750L
        private const val BACKGROUND_TELEMETRY_MS = 2_000L
        private const val DB_CHECKPOINT_INTERVAL_MS = 4_000L
        private const val BATTERY_CHECK_INTERVAL_MS = 10_000L
        private const val PROBE_CACHE_TTL_MS = 90_000L
        private const val MAX_HTML_FETCH_BYTES = 6 * 1024 * 1024
    }
}
