package dev.velox.downloader.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.ArticleExportFormat
import dev.velox.downloader.data.model.ArticleExportOptions
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.DocumentCaptureBundle
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.ExtractedArticle
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.HashAlgorithm
import dev.velox.downloader.data.model.ModelAnalysisResult
import dev.velox.downloader.data.model.ModelConnectionTestResult
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.PdfCompileOptions
import dev.velox.downloader.data.model.PdfInspectionInfo
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.StreamManifestInfo
import dev.velox.downloader.data.model.StreamProtocol
import dev.velox.downloader.data.model.StreamSelectionSpec
import dev.velox.downloader.data.model.StreamVideoVariant
import dev.velox.downloader.data.model.TaskPriority
import dev.velox.downloader.data.model.VideoCompressPreset
import dev.velox.downloader.data.prefs.VeloxPreferences
import dev.velox.downloader.data.prefs.VeloxSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class BatchEnqueueItem(
    val url: String,
    val explicitFileName: String = "",
    val segmentCount: Int = 12,
    val userAgent: String,
    val referer: String = "",
    val cookieHeader: String = "",
    val expectedChecksum: String = "",
    val preProbed: ProbeResult? = null,
    val priority: Int = 0,
    val mirrorUrls: List<String> = emptyList(),
    val allowRawHtml: Boolean = false
)

/**
 * DownloaderX v5 Modular Multi-Engine Orchestrator for Android 15+ arm64-v8a:
 * - Delegates probing -> DownloadProber, segmented transfers -> SegmentDownloader,
 *   HLS -> HlsDownloader, MPEG-DASH -> DashDownloader, Live/RTMP/RTSP -> LiveProtocolRecorder,
 *   Post-download FFmpeg -> MediaStudioEngine, Storage hygiene -> StorageMaintenanceEngine
 * - Zero-idle demand-driven telemetry loop (0 CPU wakeups when idle)
 * - AIMD congestion control, thermal/battery-saver governor, live ConnectivityManager callbacks
 * - Guaranteed NonCancellable queue refill & synchronous MUXING status transitions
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
    private val speedTracker = SpeedTracker(historyCapacity = 44)
    private val fastDns = FastDnsCache(ttlMs = 120_000L)
    private val socketFactory = HighThroughputSocketFactory(receiveBufferBytes = 4 * 1024 * 1024)
    private val muxer = MediaMuxerEngine()
    private val mediaInspector = MediaInspector
    private val liveRecorder = LiveProtocolRecorder()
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

    /** Standard HTTP/2 + HTTP/1.1 client for probing, redirects, articles, and manifests. */
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = 128; maxRequestsPerHost = 32 })
        .dns(fastDns)
        .eventListenerFactory(dnsHealthEventListenerFactory)
        .socketFactory(socketFactory)
        .connectionPool(ConnectionPool(32, 4, TimeUnit.MINUTES))
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /** Dedicated HTTP/1.1 multi-TCP pool for peak aggregate segmented & streaming bandwidth. */
    private val turboOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = 160; maxRequestsPerHost = 48 })
        .dns(fastDns)
        .eventListenerFactory(dnsHealthEventListenerFactory)
        .socketFactory(socketFactory)
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(64, 4, TimeUnit.MINUTES))
        .connectTimeout(16, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val prober = DownloadProber(okHttpClient, mediaInspector)
    private val siteResolver = SiteResolverEngine(okHttpClient)
    private val mirrorEngine = MirrorFailoverEngine(okHttpClient)
    private val mediaStudio = MediaStudioEngine(dao, storage, muxer, mediaInspector)
    private val maintenance = StorageMaintenanceEngine(dao, storage)
    private val segmentDownloader = SegmentDownloader(okHttpClient, turboOkHttpClient, dao, limiter, fastDns)
    private val hlsDownloader = HlsDownloader(okHttpClient, turboOkHttpClient, limiter, muxer)
    private val dashDownloader = DashDownloader(okHttpClient, turboOkHttpClient, limiter, muxer)
    private val pdfRenderer = ArticlePdfRenderer(okHttpClient)
    private val pdfBoxStudio = PdfBoxStudioEngine(okHttpClient)
    private val customModelEngine = CustomModelEngine(okHttpClient)
    private val networkDiagnostics = NetworkDiagnosticsEngine(turboOkHttpClient)

    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val activeStates = ConcurrentHashMap<Long, ActiveTaskRuntime>()
    private val activeCalls = ConcurrentHashMap<Long, MutableSet<Call>>()
    private val liveStopSignals = ConcurrentHashMap<Long, AtomicBoolean>()

    private data class CachedProbe(val result: ProbeResult, val cachedAtMs: Long)
    private val probeCache = ConcurrentHashMap<String, CachedProbe>()

    @Volatile
    private var currentSettings: VeloxSettings = VeloxSettings()

    @Volatile
    private var isAppInForeground: Boolean = true

    private var telemetryLoopJob: Job? = null

    private val _telemetry = MutableStateFlow(EngineTelemetry())
    val telemetry: StateFlow<EngineTelemetry> = _telemetry.asStateFlow()

    private val _webpageCaptureRequests = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val webpageCaptureRequests: SharedFlow<String> = _webpageCaptureRequests.asSharedFlow()

    private class ActiveTaskRuntime(
        val taskId: Long,
        @Volatile var fileName: String,
        val totalBytes: AtomicLong,
        val downloadedBytes: AtomicLong,
        val activeThreads: AtomicInteger = AtomicInteger(0),
        @Volatile var segments: List<ActiveSegmentRuntime> = emptyList(),
        @Volatile var lastDbCheckpointMs: Long = 0L
    )

    init {
        engineScope.launch {
            preferences.settingsFlow.collect { settings ->
                val prevLimit = currentSettings.globalSpeedLimitKbps
                val prevConcurrent = currentSettings.maxConcurrentTasks
                val prevWifiOnly = currentSettings.wifiOnly
                val prevDoh = currentSettings.dohEnabled
                currentSettings = settings
                if (prevDoh != settings.dohEnabled) {
                    fastDns.dohEnabled = settings.dohEnabled
                    fastDns.clearCache()
                }
                if (prevLimit != settings.globalSpeedLimitKbps) {
                    limiter.setLimitKbps(settings.globalSpeedLimitKbps)
                }
                if (settings.maxConcurrentTasks > prevConcurrent) {
                    scheduleQueuedTasks()
                }
                if (prevWifiOnly && !settings.wifiOnly) {
                    resumeAutoPausedTasks(WIFI_WAIT_REASON)
                }
            }
        }

        engineScope.launch {
            recoverInterruptedTasksOnStartup()
            seedDefaultModelsIfNeeded()
            val cleaned = maintenance.reclaimAppStorage(hasActiveDownloads = hasActiveTasks())
            if (cleaned.reclaimedBytes > 0L || cleaned.deletedFilesCount > 0) {
                onCheckpointDatabase()
            }
        }

        registerNetworkCallback()
    }

    fun setAppInForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
    }

    fun hasActiveTasks(): Boolean = activeJobs.isNotEmpty() || activeStates.isNotEmpty()

    // ───────────────────────── Probing & Stream Inspection ─────────────────────────

    suspend fun probeUrl(
        rawUrl: String,
        userAgent: String,
        referer: String,
        cookieHeader: String = ""
    ): Result<ProbeResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = if (currentSettings.autoSiteResolver) {
                siteResolver.normalizeDirectUrl(rawUrl.trim()).first
            } else {
                rawUrl.trim()
            }
            val cacheKey = "$cleanUrl|$userAgent|$referer|${cookieHeader.hashCode()}"
            val now = System.currentTimeMillis()
            probeCache[cacheKey]?.takeIf { now - it.cachedAtMs <= PROBE_CACHE_TTL_MS }?.let {
                return@runCatching it.result
            }
            val result = prober.probeUrl(cleanUrl, userAgent, referer, cookieHeader)
            if (probeCache.size > 64) probeCache.clear()
            probeCache[cacheKey] = CachedProbe(result, now)
            result
        }
    }

    suspend fun probeBatchUrls(
        urls: List<String>,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Map<String, ProbeResult> = prober.probeBatchUrls(
        urls = urls.map { u -> if (currentSettings.autoSiteResolver) siteResolver.normalizeDirectUrl(u).first else u },
        userAgent = userAgent,
        referer = referer,
        cookieHeader = cookieHeader
    )

    suspend fun resolveSmartSource(
        rawUrl: String,
        userAgent: String = currentSettings.defaultUserAgentPreset.value
    ): Result<SiteResolutionResult> = siteResolver.resolveSmartSource(rawUrl, userAgent)

    suspend fun inspectStreamManifest(
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<StreamManifestInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = url.trim()
            if (CategoryClassifier.isLiveStreamProtocolUrl(clean)) {
                val badge = CategoryClassifier.protocolBadgeForUrl(clean)
                val proto = when {
                    badge.startsWith("RTMP") -> StreamProtocol.RTMP
                    badge.startsWith("RTSP") -> StreamProtocol.RTSP
                    else -> StreamProtocol.LIVE_STREAM
                }
                val title = UrlParser.extractFileName(clean, null, "video/mp4")
                    .substringBeforeLast('.')
                    .ifBlank { "${badge.lowercase(Locale.US)}_recording" }
                return@runCatching StreamManifestInfo(
                    sourceUrl = clean,
                    protocol = proto,
                    suggestedTitle = title,
                    videoVariants = listOf(
                        StreamVideoVariant(
                            id = "live_original",
                            label = "$badge Original Stream",
                            codecBadge = badge,
                            mediaUrl = clean,
                            mimeType = "video/mp4",
                            hasEmbeddedAudio = true
                        )
                    ),
                    isLive = true,
                    fileTypeLabel = "$badge Live Stream",
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader
                )
            }

            if (CategoryClassifier.isDashUrlOrMime(clean)) {
                return@runCatching dashDownloader.inspectManifest(clean, userAgent, referer, cookieHeader).getOrThrow()
            }
            if (CategoryClassifier.isHlsUrlOrMime(clean)) {
                return@runCatching hlsDownloader.inspectPlaylist(clean, userAgent, referer, cookieHeader).getOrThrow()
            }

            val probed = probeUrl(clean, userAgent, referer, cookieHeader).getOrThrow()
            when {
                probed.isDashStream -> dashDownloader.inspectManifest(probed.finalUrl, userAgent, referer, cookieHeader).getOrThrow()
                probed.isHlsStream -> hlsDownloader.inspectPlaylist(probed.finalUrl, userAgent, referer, cookieHeader).getOrThrow()
                else -> {
                    val title = probed.suggestedFileName.substringBeforeLast('.').ifBlank { "media_video" }
                    val label = listOfNotNull(
                        probed.resolutionLabel.takeIf { it.isNotBlank() },
                        probed.qualityBadge.takeIf { it.isNotBlank() && it != probed.resolutionLabel }
                    ).joinToString(" ").ifBlank { probed.fileTypeLabel.ifBlank { "Original Direct Media" } }

                    StreamManifestInfo(
                        sourceUrl = probed.finalUrl,
                        protocol = StreamProtocol.DIRECT,
                        suggestedTitle = title,
                        durationSeconds = probed.durationSeconds,
                        videoVariants = listOf(
                            StreamVideoVariant(
                                id = "direct_0",
                                label = label,
                                codecBadge = probed.codecSummary.ifBlank { probed.containerFormat },
                                estimatedBytes = probed.contentLength,
                                mediaUrl = probed.finalUrl,
                                mimeType = probed.mimeType,
                                hasEmbeddedAudio = true
                            )
                        ),
                        fileTypeLabel = probed.fileTypeLabel,
                        userAgent = userAgent,
                        referer = referer,
                        cookieHeader = cookieHeader
                    )
                }
            }
        }
    }

    // ───────────────────────── Article Extraction & Export ─────────────────────────

    suspend fun extractArticleFromUrl(
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<ExtractedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = url.trim()
            require(ArticleExtractor.isSafeHttpUrl(cleanUrl)) { "Enter a valid HTTP or HTTPS webpage URL" }
            val req = Request.Builder()
                .url(cleanUrl)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .apply {
                    if (referer.isNotBlank()) header("Referer", referer)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()

            val html = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Could not load article (HTTP ${resp.code})")
                val body = resp.body ?: error("Empty webpage body")
                val bytes = body.byteStream().use { it.readNBytes(MAX_HTML_FETCH_BYTES) }
                String(bytes, Charsets.UTF_8)
            }
            ArticleExtractor.extract(html, cleanUrl)
        }
    }

    suspend fun extractArticleFromHtml(
        html: String,
        sourceUrl: String
    ): Result<ExtractedArticle> = withContext(Dispatchers.IO) {
        runCatching { ArticleExtractor.extract(html, sourceUrl) }
    }

    suspend fun exportArticle(
        article: ExtractedArticle,
        options: ArticleExportOptions
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = preferences.settingsFlow.first()
            val cleanBase = UrlParser.sanitizeFileName(
                options.fileName.trim().substringBeforeLast('.').ifBlank { article.title.ifBlank { "article" } }
            )
            val desiredName = "$cleanBase.${options.format.extension}"
            val uniqueName = storage.resolveUniqueFileName(desiredName)
            val targetFile = storage.confinedTargetFile(uniqueName)

            val writtenBytes = when (options.format) {
                ArticleExportFormat.PDF -> pdfRenderer.renderToPdf(
                    article = article,
                    options = options,
                    outputFile = targetFile,
                    userAgent = settings.defaultUserAgentPreset.value
                )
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

            val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = options.format.mimeType,
                exportToPublicDownloads = settings.exportToPublicDownloads
            )

            val entity = DownloadTaskEntity(
                url = article.sourceUrl.ifBlank { "local://article/$uniqueName" },
                finalUrl = article.sourceUrl.ifBlank { "local://article/$uniqueName" },
                fileName = uniqueName,
                category = DownloadCategory.DOCUMENT,
                status = DownloadStatus.COMPLETED,
                totalBytes = writtenBytes,
                downloadedBytes = writtenBytes,
                segmentCount = 1,
                mimeType = options.format.mimeType,
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    // ───────────────────────── Enqueue & Blob Import ─────────────────────────

    suspend fun enqueueStreamDownload(
        manifest: StreamManifestInfo,
        selection: StreamSelectionSpec,
        fileName: String,
        segmentCount: Int
    ): Long = withContext(Dispatchers.IO) {
        val ext = selection.outputContainer.lowercase(Locale.US).removePrefix(".")
            .ifBlank { if (selection.audioOnly) "m4a" else "mp4" }
        val base = UrlParser.sanitizeFileName(fileName.trim().substringBeforeLast('.').ifBlank { manifest.suggestedTitle })
        val resolvedName = storage.resolveUniqueFileName("$base.$ext")
        val targetFile = storage.confinedTargetFile(resolvedName)
        val isHls = manifest.protocol == StreamProtocol.HLS || manifest.protocol == StreamProtocol.LL_HLS
        val isDash = manifest.protocol == StreamProtocol.DASH
        val mime = storage.resolveCleanMimeType(resolvedName, if (selection.audioOnly) "audio/$ext" else "video/$ext")
        val category = if (selection.audioOnly) DownloadCategory.AUDIO else DownloadCategory.VIDEO

        val taskId = dao.insertTask(
            DownloadTaskEntity(
                url = manifest.sourceUrl,
                finalUrl = manifest.sourceUrl,
                fileName = resolvedName,
                category = category,
                status = DownloadStatus.QUEUED,
                totalBytes = selection.estimatedTotalBytes,
                downloadedBytes = 0L,
                segmentCount = segmentCount.coerceIn(1, 32),
                supportsRanges = manifest.protocol == StreamProtocol.DIRECT,
                mimeType = mime,
                savePath = targetFile.absolutePath,
                userAgent = manifest.userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value },
                referer = manifest.referer,
                cookieHeader = manifest.cookieHeader,
                isHlsStream = isHls,
                isDashStream = isDash,
                streamConfigJson = json.encodeToString(selection),
                createdAt = System.currentTimeMillis()
            )
        )
        scheduleQueuedTasks()
        taskId
    }

    suspend fun enqueueDownload(
        url: String,
        explicitFileName: String,
        segmentCount: Int,
        userAgent: String,
        referer: String,
        cookieHeader: String = "",
        expectedChecksum: String = "",
        preProbed: ProbeResult? = null,
        priority: Int = 0,
        mirrorUrls: List<String> = emptyList()
    ): Long = withContext(Dispatchers.IO) {
        val id = insertSingleDownload(
            BatchEnqueueItem(
                url = url,
                explicitFileName = explicitFileName,
                segmentCount = segmentCount,
                userAgent = userAgent,
                referer = referer,
                cookieHeader = cookieHeader,
                expectedChecksum = expectedChecksum,
                preProbed = preProbed,
                priority = priority,
                mirrorUrls = mirrorUrls
            )
        )
        scheduleQueuedTasks()
        id
    }

    suspend fun enqueueBatchDownloads(items: List<BatchEnqueueItem>): List<Long> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyList()
        val ids = items.map { insertSingleDownload(it) }
        scheduleQueuedTasks()
        ids
    }

    private suspend fun insertSingleDownload(item: BatchEnqueueItem): Long {
        val rawTrimmed = item.url.trim()
        val cleanUrl = if (!item.allowRawHtml && currentSettings.autoSiteResolver) {
            siteResolver.normalizeDirectUrl(rawTrimmed).first
        } else {
            rawTrimmed
        }
        val probed = item.preProbed
        val isHls = !item.allowRawHtml && (probed?.isHlsStream ?: CategoryClassifier.isHlsUrlOrMime(cleanUrl))
        val isDash = !item.allowRawHtml && !isHls && (probed?.isDashStream ?: CategoryClassifier.isDashUrlOrMime(cleanUrl))
        val isLive = !item.allowRawHtml && (probed?.isLiveProtocol ?: CategoryClassifier.isLiveStreamProtocolUrl(cleanUrl))

        val rawFileName = when {
            item.explicitFileName.isNotBlank() -> UrlParser.sanitizeFileName(item.explicitFileName)
            probed != null && probed.suggestedFileName.isNotBlank() -> UrlParser.sanitizeFileName(probed.suggestedFileName)
            else -> UrlParser.extractFileName(cleanUrl)
        }.let { name ->
            when {
                item.allowRawHtml -> {
                    val trimmedBase = name.substringBeforeLast('.').trim().trim('.')
                    if (trimmedBase.isBlank()) "webpage_${System.currentTimeMillis() % 100000}.html"
                    else if (name.endsWith(".html", true) || name.endsWith(".htm", true)) name
                    else "$trimmedBase.html"
                }
                (isHls || isDash || isLive) && !name.substringAfterLast('.', "").lowercase(Locale.US)
                    .let { it in setOf("mp4", "mkv", "webm", "ts", "m4a") } -> {
                    "${name.substringBeforeLast('.')}.mp4"
                }
                else -> name
            }
        }

        val uniqueName = storage.resolveUniqueFileName(rawFileName)
        val targetFile = storage.confinedTargetFile(uniqueName)
        val mime = if (item.allowRawHtml) {
            "text/html"
        } else {
            storage.resolveCleanMimeType(uniqueName, probed?.mimeType)
        }
        val category = when {
            item.allowRawHtml -> DownloadCategory.DOCUMENT
            isHls || isDash || isLive -> DownloadCategory.VIDEO
            probed != null -> probed.category
            else -> CategoryClassifier.classify(uniqueName, mime)
        }
        val cleanedMirrors = item.mirrorUrls
            .map { it.trim() }
            .filter { UrlParser.isSupportedHttpUrl(it) && it != cleanUrl }
            .distinct()
            .joinToString("\n")

        return dao.insertTask(
            DownloadTaskEntity(
                url = cleanUrl,
                finalUrl = probed?.finalUrl?.ifBlank { cleanUrl } ?: cleanUrl,
                fileName = uniqueName,
                category = category,
                status = DownloadStatus.QUEUED,
                totalBytes = probed?.contentLength ?: -1L,
                downloadedBytes = 0L,
                segmentCount = if (item.allowRawHtml) 1 else item.segmentCount.coerceIn(1, 32),
                supportsRanges = if (item.allowRawHtml) false else (probed?.supportsRanges ?: false),
                etag = probed?.etag.orEmpty(),
                mimeType = mime,
                savePath = targetFile.absolutePath,
                userAgent = item.userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value },
                referer = item.referer,
                cookieHeader = item.cookieHeader,
                isHlsStream = isHls,
                isDashStream = isDash,
                expectedChecksum = item.expectedChecksum.trim(),
                createdAt = System.currentTimeMillis(),
                priority = item.priority.coerceIn(-1, 1),
                mirrorUrlsJson = cleanedMirrors
            )
        )
    }

    suspend fun importBlobBytes(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        bytes: ByteArray
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            require(bytes.isNotEmpty()) { "Captured file is empty" }
            val settings = preferences.settingsFlow.first()
            val cleanName = storage.resolveUniqueFileName(UrlParser.sanitizeFileName(fileName))
            val targetFile = storage.confinedTargetFile(cleanName)
            targetFile.writeBytes(bytes)
            val resolvedMime = storage.resolveCleanMimeType(cleanName, mimeType)
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                targetFile, cleanName, resolvedMime, settings.exportToPublicDownloads
            )
            dao.insertTask(
                DownloadTaskEntity(
                    url = sourceUrl.ifBlank { "blob://$cleanName" },
                    finalUrl = sourceUrl.ifBlank { "blob://$cleanName" },
                    fileName = cleanName,
                    category = CategoryClassifier.classify(cleanName, resolvedMime),
                    status = DownloadStatus.COMPLETED,
                    totalBytes = bytes.size.toLong(),
                    downloadedBytes = bytes.size.toLong(),
                    segmentCount = 1,
                    mimeType = resolvedMime,
                    savePath = finalPath,
                    mediaStoreUri = mediaUri,
                    completedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun importBlobFile(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        tempFile: File
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            require(tempFile.exists() && tempFile.length() > 0L) { "Captured stream file is empty" }
            val settings = preferences.settingsFlow.first()
            val cleanName = storage.resolveUniqueFileName(UrlParser.sanitizeFileName(fileName))
            val targetFile = storage.confinedTargetFile(cleanName)
            val size = tempFile.length()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            val resolvedMime = storage.resolveCleanMimeType(cleanName, mimeType)
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                targetFile, cleanName, resolvedMime, settings.exportToPublicDownloads
            )
            dao.insertTask(
                DownloadTaskEntity(
                    url = sourceUrl.ifBlank { "blob://$cleanName" },
                    finalUrl = sourceUrl.ifBlank { "blob://$cleanName" },
                    fileName = cleanName,
                    category = CategoryClassifier.classify(cleanName, resolvedMime),
                    status = DownloadStatus.COMPLETED,
                    totalBytes = size,
                    downloadedBytes = size,
                    segmentCount = 1,
                    mimeType = resolvedMime,
                    savePath = finalPath,
                    mediaStoreUri = mediaUri,
                    completedAt = System.currentTimeMillis()
                )
            )
        }.onFailure {
            runCatching { tempFile.delete() }
        }
    }

    // ───────────────────────── Queue Scheduler & Task Execution ─────────────────────────

    private suspend fun scheduleQueuedTasks() {
        schedulerMutex.withLock {
            val settings = currentSettings
            val maxConcurrent = settings.maxConcurrentTasks.coerceIn(1, 8)
            val queued = dao.getTasksByStatus(DownloadStatus.QUEUED)
            if (queued.isEmpty()) return

            for (task in queued) {
                if (activeJobs.size >= maxConcurrent) break
                if (activeJobs.containsKey(task.id)) continue
                launchTaskWorker(task)
            }
        }
    }

    private fun launchTaskWorker(initialTask: DownloadTaskEntity) {
        val taskId = initialTask.id
        val job = engineScope.launch(start = CoroutineStart.LAZY) {
            val runtime = ActiveTaskRuntime(
                taskId = taskId,
                fileName = initialTask.fileName,
                totalBytes = AtomicLong(initialTask.totalBytes),
                downloadedBytes = AtomicLong(initialTask.downloadedBytes)
            )
            activeStates[taskId] = runtime
            activeCalls[taskId] = ConcurrentHashMap.newKeySet()
            ensureTelemetryLoopRunning()
            syncForegroundService(activeStates.size)

            try {
                executeTask(initialTask, runtime)
            } catch (_: CancellationException) {
                // Status already set by pause/delete/wifi handler
            } catch (t: Throwable) {
                val msg = t.message?.take(220) ?: "Download failed"
                dao.updateTaskStatus(taskId, DownloadStatus.FAILED, msg)
            } finally {
                cancelAllCallsForTask(taskId)
                liveStopSignals.remove(taskId)
                activeStates.remove(taskId)
                activeJobs.remove(taskId)
                speedTracker.clearTask(taskId)
                syncForegroundService(activeStates.size)
                // Always refill the queue even when this coroutine was cancelled by Pause or Delete!
                withContext(NonCancellable) {
                    scheduleQueuedTasks()
                }
            }
        }

        if (activeJobs.putIfAbsent(taskId, job) == null) {
            job.start()
        } else {
            job.cancel()
        }
    }

    private suspend fun executeTask(initialTask: DownloadTaskEntity, runtime: ActiveTaskRuntime) {
        var task = dao.getTaskById(initialTask.id) ?: return
        val settings = currentSettings

        if (settings.wifiOnly && !isOnUnmeteredOrWifi()) {
            dao.updateTaskStatus(task.id, DownloadStatus.PAUSED, WIFI_WAIT_REASON)
            return
        }
        if (settings.pauseOnLowBattery && isBatteryCriticallyLow()) {
            dao.updateTaskStatus(task.id, DownloadStatus.PAUSED, LOW_BATTERY_REASON)
            return
        }

        val selection = task.streamConfigJson.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString<StreamSelectionSpec>(it) }.getOrNull()
        }

        // Probe fresh tasks that lack metadata (not yet probed or live/stream)
        val isLiveProtocol = CategoryClassifier.isLiveStreamProtocolUrl(task.finalUrl.ifBlank { task.url })
        val isExplicitRawHtml = task.fileName.endsWith(".html", ignoreCase = true) ||
            task.fileName.endsWith(".htm", ignoreCase = true) ||
            task.mimeType.equals("text/html", ignoreCase = true)
        if (!isLiveProtocol && !isExplicitRawHtml && !task.isHlsStream && !task.isDashStream && task.downloadedBytes == 0L && task.totalBytes <= 0L) {
            dao.updateTaskStatus(task.id, DownloadStatus.PROBING, "")
            val probed = probeUrl(
                rawUrl = task.finalUrl.ifBlank { task.url },
                userAgent = task.userAgent,
                referer = task.referer,
                cookieHeader = task.cookieHeader
            ).getOrNull()

            if (probed != null) {
                if (probed.isHtmlPage) {
                    _webpageCaptureRequests.tryEmit(probed.finalUrl)
                    dao.updateTaskStatus(task.id, DownloadStatus.FAILED, "Webpage detected — opened in Browser to capture file")
                    return
                }
                val newName = if (task.fileName.endsWith(".bin") || task.fileName.startsWith("download_")) {
                    storage.resolveUniqueFileName(probed.suggestedFileName)
                } else task.fileName
                val newPath = storage.confinedTargetFile(newName).absolutePath
                task = task.copy(
                    finalUrl = probed.finalUrl,
                    fileName = newName,
                    totalBytes = probed.contentLength,
                    supportsRanges = probed.supportsRanges,
                    etag = probed.etag,
                    mimeType = storage.resolveCleanMimeType(newName, probed.mimeType),
                    category = probed.category,
                    savePath = newPath,
                    isHlsStream = probed.isHlsStream,
                    isDashStream = probed.isDashStream
                )
                dao.updateTask(task)
                runtime.fileName = task.fileName
                runtime.totalBytes.set(task.totalBytes)
            }
        }

        if (task.totalBytes > 0L && !storage.hasSufficientSpace(task.totalBytes - task.downloadedBytes)) {
            dao.updateTaskStatus(task.id, DownloadStatus.FAILED, "Not enough free device storage for this file")
            return
        }

        val targetFile = if (task.savePath.isNotBlank()) File(task.savePath) else storage.confinedTargetFile(task.fileName)
        targetFile.parentFile?.mkdirs()
        val partFile = storage.partFileFor(targetFile.absolutePath)

        dao.updateTaskStatus(task.id, DownloadStatus.DOWNLOADING, "")
        val effectiveWorkers = effectiveWorkerCap(
            if (settings.turboModeEnabled) task.segmentCount.coerceIn(1, 32)
            else task.segmentCount.coerceIn(1, 8)
        )

        val finalBytes: Long = when {
            isLiveProtocol || selection?.protocol in setOf(StreamProtocol.RTMP, StreamProtocol.RTSP, StreamProtocol.LIVE_STREAM) -> {
                val stopSignal = AtomicBoolean(false)
                liveStopSignals[task.id] = stopSignal
                runtime.activeThreads.set(1)
                liveRecorder.recordStream(
                    streamUrl = task.finalUrl.ifBlank { task.url },
                    outputFile = partFile,
                    outputContainer = selection?.outputContainer ?: targetFile.extension.ifBlank { "mp4" },
                    audioOnly = selection?.audioOnly == true,
                    userAgent = task.userAgent,
                    referer = task.referer,
                    cookieHeader = task.cookieHeader,
                    stopAndSaveRequested = stopSignal,
                    onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                    onProgressBytes = { bytes -> runtime.downloadedBytes.set(bytes) }
                )
            }
            task.isDashStream -> {
                runtime.activeThreads.set(effectiveWorkers.coerceIn(4, 24))
                dashDownloader.downloadDashStream(
                    taskId = task.id,
                    mpdUrl = task.finalUrl.ifBlank { task.url },
                    outputFile = partFile,
                    selection = selection,
                    userAgent = task.userAgent,
                    referer = task.referer,
                    cookieHeader = task.cookieHeader,
                    maxParallelWorkers = effectiveWorkers,
                    autoRetry = settings.autoRetry,
                    registerCall = { registerCall(task.id, it) },
                    unregisterCall = { unregisterCall(task.id, it) },
                    onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                    onProgressEstimate = { done, est ->
                        runtime.downloadedBytes.set(done)
                        if (est > 0L) runtime.totalBytes.set(est)
                    },
                    onMuxingStarted = {
                        dao.updateTaskStatus(task.id, DownloadStatus.MUXING, "")
                    }
                )
            }
            task.isHlsStream -> {
                runtime.activeThreads.set(effectiveWorkers.coerceIn(4, 24))
                try {
                    hlsDownloader.downloadHlsStream(
                        taskId = task.id,
                        playlistUrl = task.finalUrl.ifBlank { task.url },
                        outputFile = partFile,
                        selection = selection,
                        userAgent = task.userAgent,
                        referer = task.referer,
                        cookieHeader = task.cookieHeader,
                        maxParallelWorkers = effectiveWorkers,
                        autoRetry = settings.autoRetry,
                        registerCall = { registerCall(task.id, it) },
                        unregisterCall = { unregisterCall(task.id, it) },
                        onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                        onProgressEstimate = { done, est ->
                            runtime.downloadedBytes.set(done)
                            if (est > 0L) runtime.totalBytes.set(est)
                        },
                        onMuxingStarted = {
                            dao.updateTaskStatus(task.id, DownloadStatus.MUXING, "")
                        }
                    )
                } catch (liveEx: HlsDownloader.LiveHlsPlaylistException) {
                    // Automatically route live HLS stream into LiveProtocolRecorder with Stop & Save!
                    val stopSignal = AtomicBoolean(false)
                    liveStopSignals[task.id] = stopSignal
                    runtime.activeThreads.set(1)
                    liveRecorder.recordStream(
                        streamUrl = liveEx.mediaUrl,
                        outputFile = partFile,
                        outputContainer = selection?.outputContainer ?: targetFile.extension.ifBlank { "mp4" },
                        audioOnly = selection?.audioOnly == true,
                        userAgent = task.userAgent,
                        referer = task.referer,
                        cookieHeader = task.cookieHeader,
                        stopAndSaveRequested = stopSignal,
                        onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                        onProgressBytes = { bytes -> runtime.downloadedBytes.set(bytes) }
                    )
                }
            }
            task.supportsRanges && task.totalBytes > 512 * 1024L && effectiveWorkers > 1 -> {
                val taskCalls = activeCalls.computeIfAbsent(task.id) { ConcurrentHashMap.newKeySet() }
                val candidateUrls = resolveOrderedMirrors(task, settings.mirrorRacingEnabled)
                var lastErr: Throwable? = null
                var resultBytes = -1L
                for (mirrorUrl in candidateUrls) {
                    try {
                        resultBytes = segmentDownloader.downloadSegmented(
                            task = task,
                            partFile = partFile,
                            totalBytes = task.totalBytes,
                            segmentCount = effectiveWorkers,
                            turboMode = settings.turboModeEnabled,
                            workStealingEnabled = settings.workStealingEnabled,
                            bufferSizeKb = settings.bufferSizeKb,
                            autoRetryEnabled = settings.autoRetry,
                            activeCalls = taskCalls,
                            activeUrlProvider = { mirrorUrl },
                            onRuntimeSegmentsReady = { segs -> runtime.segments = segs },
                            onBytesDelta = { delta ->
                                speedTracker.recordBytes(task.id, delta)
                                runtime.downloadedBytes.addAndGet(delta)
                            },
                            onCheckpoint = { downloadedBytes, snapshots ->
                                runtime.downloadedBytes.set(downloadedBytes)
                                val activeSegThreads = runtime.segments.count { it.active.get() }
                                runtime.activeThreads.set(activeSegThreads)
                                dao.checkpointTaskAndSegments(
                                    taskId = task.id,
                                    downloadedBytes = downloadedBytes,
                                    speed = _telemetry.value.taskMetrics[task.id]?.speedBytesPerSec ?: 0L,
                                    segments = snapshots
                                )
                            }
                        )
                        lastErr = null
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        lastErr = t
                    }
                }
                if (lastErr != null || resultBytes < 0L) throw (lastErr ?: IOException("All mirrors failed"))
                resultBytes
            }
            else -> {
                val taskCalls = activeCalls.computeIfAbsent(task.id) { ConcurrentHashMap.newKeySet() }
                runtime.activeThreads.set(1)
                val candidateUrls = resolveOrderedMirrors(task, settings.mirrorRacingEnabled)
                var lastErr: Throwable? = null
                var resultBytes = -1L
                for (mirrorUrl in candidateUrls) {
                    try {
                        resultBytes = segmentDownloader.downloadSingleStream(
                            task = task,
                            partFile = partFile,
                            knownTotalBytes = task.totalBytes,
                            bufferSizeKb = settings.bufferSizeKb,
                            autoRetryEnabled = settings.autoRetry,
                            activeCalls = taskCalls,
                            activeUrlProvider = { mirrorUrl },
                            onBytesDelta = { delta ->
                                speedTracker.recordBytes(task.id, delta)
                                runtime.downloadedBytes.addAndGet(delta)
                            },
                            onProgressCommit = { written ->
                                runtime.downloadedBytes.set(written)
                                dao.updateTaskProgress(
                                    taskId = task.id,
                                    downloadedBytes = written,
                                    speed = _telemetry.value.taskMetrics[task.id]?.speedBytesPerSec ?: 0L
                                )
                            }
                        )
                        lastErr = null
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        lastErr = t
                    }
                }
                if (lastErr != null || resultBytes < 0L) throw (lastErr ?: IOException("All mirrors failed"))
                resultBytes
            }
        }

        // Move .veloxpart -> final target file atomically
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }

        val resolvedMime = storage.resolveCleanMimeType(task.fileName, task.mimeType)
        val actualFileBytes = if (targetFile.exists()) targetFile.length() else 0L
        val (finalSavePath, mediaStoreUri) = storage.finalizeCompletedFile(
            privateFile = targetFile,
            displayName = task.fileName,
            mimeType = resolvedMime,
            exportToPublicDownloads = settings.exportToPublicDownloads
        )

        val completedBytes = maxOf(finalBytes, actualFileBytes)
        dao.markTaskCompleted(
            taskId = task.id,
            finalBytes = completedBytes,
            savePath = finalSavePath,
            mediaStoreUri = mediaStoreUri,
            completedAt = System.currentTimeMillis()
        )
        // Clean up finished segment rows so SQLite stays lean and snappy
        dao.deleteSegmentsForTask(task.id)
        storage.deleteStreamCachesForTask(task.id)

        VeloxDownloadService.notifyCompleted(context, task.id, task.fileName, completedBytes)

        // Auto-verify checksum when user supplied an expected hash (supports CRC32/MD5/SHA-1/SHA-256/SHA-512)
        if (task.expectedChecksum.isNotBlank()) {
            runCatching {
                val algo = storage.detectChecksumAlgorithm(task.expectedChecksum)
                val digest = storage.computeDigest(finalSavePath, mediaStoreUri, algo)
                dao.updateComputedSha256(task.id, digest)
            }
        }
    }

    private suspend fun resolveOrderedMirrors(task: DownloadTaskEntity, racingEnabled: Boolean): List<String> {
        val primary = task.finalUrl.ifBlank { task.url }
        val mirrors = task.mirrorUrlList()
        if (mirrors.isEmpty()) return listOf(primary)
        if (!racingEnabled) return (listOf(primary) + mirrors).distinct()
        val ranked = mirrorEngine.raceMirrors(
            primaryUrl = primary,
            mirrorUrls = mirrors,
            expectedSize = task.totalBytes,
            userAgent = task.userAgent,
            referer = task.referer,
            cookieHeader = task.cookieHeader
        )
        val healthy = ranked.filter { it.healthy }.map { it.resolvedUrl.ifBlank { it.url } }.distinct()
        return if (healthy.isNotEmpty()) healthy else (listOf(primary) + mirrors).distinct()
    }

    // ───────────────────────── Task Lifecycle Controls ─────────────────────────

    suspend fun pauseTask(taskId: Long, reason: String = "") = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext
        if (task.status == DownloadStatus.COMPLETED) return@withContext
        dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, reason)
        cancelTaskExecution(taskId)
    }

    suspend fun resumeTask(taskId: Long) = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext
        if (task.status == DownloadStatus.COMPLETED) return@withContext
        dao.updateTaskStatus(taskId, DownloadStatus.QUEUED, "")
        scheduleQueuedTasks()
    }

    suspend fun retryTask(taskId: Long) = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext
        cancelTaskExecution(taskId)
        dao.deleteSegmentsForTask(taskId)
        if (task.savePath.isNotBlank()) {
            runCatching { storage.partFileFor(task.savePath).delete() }
        }
        storage.deleteStreamCachesForTask(taskId)
        val resetPath = task.savePath.ifBlank { storage.confinedTargetFile(task.fileName).absolutePath }
        dao.updateTask(
            task.copy(
                status = DownloadStatus.QUEUED,
                downloadedBytes = 0L,
                savePath = resetPath,
                mediaStoreUri = "",
                errorMessage = "",
                computedSha256 = ""
            )
        )
        scheduleQueuedTasks()
    }

    suspend fun prioritizeTask(taskId: Long) = withContext(Dispatchers.IO) {
        dao.updateTaskPriorityAndQueue(taskId, TaskPriority.HIGH.value)
        scheduleQueuedTasks()
    }

    suspend fun setTaskPriority(taskId: Long, priority: TaskPriority) = withContext(Dispatchers.IO) {
        dao.updateTaskPriority(taskId, priority.value)
        scheduleQueuedTasks()
    }

    suspend fun updateTaskMirrors(taskId: Long, mirrors: List<String>): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleaned = mirrors.map { it.trim() }.filter { UrlParser.isSupportedHttpUrl(it) }.distinct().joinToString("\n")
            dao.updateTaskMirrorUrls(taskId, cleaned)
        }
    }

    suspend fun updateExpectedChecksum(taskId: Long, checksum: String) = withContext(Dispatchers.IO) {
        dao.updateExpectedChecksum(taskId, checksum.trim())
    }

    fun stopAndSaveLiveTask(taskId: Long): Boolean {
        val sig = liveStopSignals[taskId] ?: return false
        sig.set(true)
        return true
    }

    suspend fun updateTaskUrl(taskId: Long, newUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = newUrl.trim()
            require(UrlParser.isValidHttpUrl(clean)) { "Enter a valid HTTP or HTTPS link" }
            dao.updateTaskUrl(taskId, clean)
            dao.updateTaskStatus(taskId, DownloadStatus.QUEUED, "")
            scheduleQueuedTasks()
        }
    }

    suspend fun renameTask(taskId: Long, newFileName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            val sanitized = UrlParser.sanitizeFileName(newFileName.trim())
            require(sanitized.isNotBlank()) { "Filename cannot be empty" }
            var newSavePath = task.savePath
            if (task.status == DownloadStatus.COMPLETED) {
                if (task.savePath.isNotBlank()) {
                    val oldFile = File(task.savePath)
                    if (oldFile.exists() && storage.isInsideDownloadsDir(oldFile)) {
                        val dest = storage.confinedTargetFile(storage.resolveUniqueFileName(sanitized))
                        if (oldFile.renameTo(dest)) {
                            newSavePath = dest.absolutePath
                        }
                    }
                }
                if (task.mediaStoreUri.isNotBlank()) {
                    storage.renameMediaStoreEntry(task.mediaStoreUri, sanitized)
                }
            }
            val category = CategoryClassifier.classify(sanitized, task.mimeType)
            dao.updateTaskFileName(taskId, sanitized, newSavePath, category)
        }
    }

    suspend fun deleteTask(taskId: Long, deleteFileFromDisk: Boolean) = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId)
        cancelTaskExecution(taskId)
        if (task != null) {
            if (task.savePath.isNotBlank()) {
                runCatching { storage.partFileFor(task.savePath).delete() }
                if (deleteFileFromDisk) {
                    val f = File(task.savePath)
                    if (f.exists() && storage.isInsideDownloadsDir(f)) {
                        runCatching { f.delete() }
                    }
                }
            }
            if (deleteFileFromDisk && task.mediaStoreUri.isNotBlank()) {
                storage.deleteMediaStoreEntry(task.mediaStoreUri)
            }
            storage.deleteStreamCachesForTask(taskId)
        }
        dao.deleteTaskById(taskId)
    }

    suspend fun deleteTasks(taskIds: Collection<Long>, deleteFilesFromDisk: Boolean) = withContext(Dispatchers.IO) {
        taskIds.forEach { deleteTask(it, deleteFilesFromDisk) }
    }

    suspend fun pauseAll(reason: String = "") = withContext(Dispatchers.IO) {
        val ids = activeJobs.keys.toList()
        dao.pauseAllActiveTasksInDb(reason)
        ids.forEach { cancelTaskExecution(it) }
    }

    fun pauseAllAsync(reason: String = "") {
        engineScope.launch { pauseAll(reason) }
    }

    suspend fun resumeAll() = withContext(Dispatchers.IO) {
        val paused = dao.getTasksByStatus(DownloadStatus.PAUSED)
        paused.forEach { dao.updateTaskStatus(it.id, DownloadStatus.QUEUED, "") }
        scheduleQueuedTasks()
    }

    suspend fun clearCompleted() = withContext(Dispatchers.IO) {
        val completed = dao.getTasksByStatus(DownloadStatus.COMPLETED)
        for (task in completed) {
            // Clean private-only files so clearing completed doesn't leave invisible orphaned bytes in App Data
            if (task.mediaStoreUri.isBlank() && task.savePath.isNotBlank()) {
                val f = File(task.savePath)
                if (f.exists() && storage.isInsideDownloadsDir(f)) {
                    runCatching { f.delete() }
                }
            }
        }
        dao.deleteCompletedTasks()
        onCheckpointDatabase()
    }

    // ───────────────────────── Media Studio, Archive & Storage Delegation ─────────────────────────

    suspend fun inspectLocalMedia(taskId: Long): MediaCodecDetails = mediaStudio.inspectLocalMediaDetails(taskId)

    suspend fun extractAudioFromTask(taskId: Long, format: String = "m4a"): Result<DownloadTaskEntity> =
        mediaStudio.extractAudioFromTask(taskId, format, currentSettings.exportToPublicDownloads)

    suspend fun remuxTaskToMp4(taskId: Long): Result<DownloadTaskEntity> =
        mediaStudio.remuxTaskToMp4(taskId, currentSettings.exportToPublicDownloads)

    suspend fun muteVideoTask(taskId: Long): Result<DownloadTaskEntity> =
        mediaStudio.muteVideoTask(taskId, currentSettings.exportToPublicDownloads)

    suspend fun trimMediaTask(taskId: Long, startSeconds: Double, endSeconds: Double): Result<DownloadTaskEntity> =
        mediaStudio.trimMediaTask(taskId, startSeconds, endSeconds, currentSettings.exportToPublicDownloads)

    suspend fun exportGifFromTask(taskId: Long, startSeconds: Double, durationSeconds: Double): Result<DownloadTaskEntity> =
        mediaStudio.exportAnimatedGifFromTask(taskId, startSeconds, durationSeconds, currentSettings.exportToPublicDownloads)

    suspend fun captureVideoFrame(taskId: Long, timestampSeconds: Double): Result<DownloadTaskEntity> =
        mediaStudio.captureVideoFrameSnapshot(taskId, timestampSeconds, currentSettings.exportToPublicDownloads)

    suspend fun compressVideoTask(taskId: Long, preset: VideoCompressPreset): Result<DownloadTaskEntity> =
        mediaStudio.compressVideoTask(taskId, preset, currentSettings.exportToPublicDownloads)

    suspend fun normalizeAudioTask(taskId: Long): Result<DownloadTaskEntity> =
        mediaStudio.normalizeAudioTask(taskId, currentSettings.exportToPublicDownloads)

    suspend fun inspectArchiveTask(taskId: Long): ArchiveSummary = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext ArchiveSummary()
        if (task.status != DownloadStatus.COMPLETED || !ArchiveEngine.isSupportedArchive(task.fileName)) {
            return@withContext ArchiveSummary()
        }
        runCatching {
            storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { file ->
                ArchiveEngine.inspectArchive(file, task.fileName)
            }
        }.getOrDefault(ArchiveSummary())
    }

    suspend fun extractArchiveTask(taskId: Long): Result<ArchiveExtractResult> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before extracting" }
            storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { file ->
                ArchiveEngine.extractArchive(file, task.fileName, storage, currentSettings.exportToPublicDownloads)
            }
        }
    }

    suspend fun computeFileHash(taskId: Long, algorithm: HashAlgorithm? = null): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "File is not completed yet" }
            val algo = algorithm?.jcaName ?: if (task.expectedChecksum.isNotBlank()) {
                storage.detectChecksumAlgorithm(task.expectedChecksum)
            } else {
                "SHA-256"
            }
            val digest = storage.computeDigest(task.savePath, task.mediaStoreUri, algo)
            dao.updateComputedSha256(taskId, digest)
            digest
        }
    }

    suspend fun computeFileSha256(taskId: Long): Result<String> = computeFileHash(taskId, null)

    suspend fun mergePdfTasks(taskIds: List<Long>): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val pdfTasks = taskIds.mapNotNull { dao.getTaskById(it) }
                .filter { it.status == DownloadStatus.COMPLETED && it.fileName.endsWith(".pdf", ignoreCase = true) }
            require(pdfTasks.size >= 2) { "Select at least 2 completed PDF files to merge" }

            val stagedFiles = mutableListOf<File>()
            val tempToClean = mutableListOf<File>()
            try {
                for (t in pdfTasks) {
                    val local = t.savePath.takeIf { it.isNotBlank() }?.let { File(it) }
                    if (local != null && local.exists() && local.isFile && storage.isInsideDownloadsDir(local)) {
                        stagedFiles.add(local)
                    } else if (t.mediaStoreUri.isNotBlank()) {
                        val tmp = File.createTempFile("velox_merge_", ".pdf", context.cacheDir)
                        context.contentResolver.openInputStream(android.net.Uri.parse(t.mediaStoreUri))?.use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
                        } ?: error("Cannot read ${t.fileName}")
                        tempToClean.add(tmp)
                        stagedFiles.add(tmp)
                    }
                }
                require(stagedFiles.size >= 2) { "Could not read at least 2 PDF files from storage" }

                val settings = preferences.settingsFlow.first()
                val baseTitle = pdfTasks.first().fileName.substringBeforeLast('.').take(36)
                val outName = storage.resolveUniqueFileName("${baseTitle}_merged_${pdfTasks.size}pdfs.pdf")
                val outFile = storage.confinedTargetFile(outName)
                val bytes = pdfBoxStudio.mergePdfs(stagedFiles, outFile, title = outName.substringBeforeLast('.'))
                val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                    privateFile = outFile,
                    displayName = outName,
                    mimeType = "application/pdf",
                    exportToPublicDownloads = settings.exportToPublicDownloads
                )
                val entity = DownloadTaskEntity(
                    url = "local://pdfbox/merge/$outName",
                    finalUrl = "local://pdfbox/merge/$outName",
                    fileName = outName,
                    category = DownloadCategory.DOCUMENT,
                    status = DownloadStatus.COMPLETED,
                    totalBytes = bytes,
                    downloadedBytes = bytes,
                    segmentCount = 1,
                    mimeType = "application/pdf",
                    savePath = finalPath,
                    mediaStoreUri = mediaUri,
                    completedAt = System.currentTimeMillis()
                )
                entity.copy(id = dao.insertTask(entity))
            } finally {
                tempToClean.forEach { runCatching { it.delete() } }
            }
        }
    }

    suspend fun clearTempPartFiles(): Int = maintenance.clearIncompleteTempFiles(hasActiveTasks())

    suspend fun reclaimAppStorage(purgeBrowserData: Boolean = true): StorageCleanupReport {
        val report = if (purgeBrowserData) {
            maintenance.deepCleanAppData(hasActiveTasks())
        } else {
            maintenance.reclaimAppStorage(hasActiveTasks())
        }
        onCheckpointDatabase()
        return report
    }

    suspend fun purgeBrowserStorage(clearCookies: Boolean = true): Long {
        val (_, bytes) = maintenance.shredBrowserData(clearCookies)
        return bytes
    }

    fun inspectStorageBreakdown(): StorageBreakdown = storage.inspectStorageBreakdown()
    fun calculateLocalStorageBytes(): Long = storage.calculateLocalStorageBytes()
    fun calculateAvailableStorageBytes(): Long = storage.calculateAvailableStorageBytes()

    // ───────────────────────── PDFBox Studio, Gallery-DL & Multi-Source Models ─────────────────────────

    private suspend fun seedDefaultModelsIfNeeded() {
        runCatching {
            val settings = preferences.settingsFlow.first()
            if (!settings.modelsSeeded) {
                if (dao.getCustomModelsSnapshot().isEmpty()) {
                    dao.insertCustomModels(CustomModelEngine.defaultBuiltInModels())
                }
                preferences.markModelsSeeded()
            }
        }
    }

    suspend fun extractGalleryFromUrl(
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<DocumentCaptureBundle> = withContext(Dispatchers.IO) {
        val extractors = dao.getCustomModelsSnapshot().filter {
            it.isEnabled && it.role == ModelRole.SITE_EXTRACTOR
        }
        GalleryExtractorEngine.extractFromUrl(
            client = okHttpClient,
            url = url,
            userAgent = userAgent,
            referer = referer,
            cookieHeader = cookieHeader,
            customExtractors = extractors
        )
    }

    suspend fun buildBundleFromWebScan(
        payloadJson: String,
        htmlSnapshot: String,
        fallbackUrl: String,
        referer: String,
        cookieHeader: String,
        userAgent: String
    ): DocumentCaptureBundle = withContext(Dispatchers.IO) {
        val extractors = dao.getCustomModelsSnapshot().filter {
            it.isEnabled && it.role == ModelRole.SITE_EXTRACTOR
        }
        GalleryExtractorEngine.buildBundleFromWebScan(
            payloadJson = payloadJson,
            htmlSnapshot = htmlSnapshot,
            fallbackUrl = fallbackUrl,
            referer = referer,
            cookieHeader = cookieHeader,
            userAgent = userAgent,
            customExtractors = extractors
        )
    }

    suspend fun compileGalleryToPdf(
        items: List<GalleryItem>,
        options: PdfCompileOptions,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = "",
        onPageProgress: (Int, Int) -> Unit = { _, _ -> }
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = preferences.settingsFlow.first()
            val cleanBase = UrlParser.sanitizeFileName(
                options.fileName.trim().substringBeforeLast('.').ifBlank { "compiled_document" }
            )
            val uniqueName = storage.resolveUniqueFileName("$cleanBase.pdf")
            val targetFile = storage.confinedTargetFile(uniqueName)
            val writtenBytes = pdfBoxStudio.compileItemsToPdf(
                items = items,
                options = options.copy(fileName = uniqueName),
                outputFile = targetFile,
                userAgent = userAgent.ifBlank { settings.defaultUserAgentPreset.value },
                referer = referer,
                cookieHeader = cookieHeader,
                onPageProgress = onPageProgress
            )
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = "application/pdf",
                exportToPublicDownloads = settings.exportToPublicDownloads
            )
            val entity = DownloadTaskEntity(
                url = options.sourceUrl.ifBlank { "local://pdfbox/$uniqueName" },
                finalUrl = options.sourceUrl.ifBlank { "local://pdfbox/$uniqueName" },
                fileName = uniqueName,
                category = DownloadCategory.DOCUMENT,
                status = DownloadStatus.COMPLETED,
                totalBytes = writtenBytes,
                downloadedBytes = writtenBytes,
                segmentCount = 1,
                mimeType = "application/pdf",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun inspectPdfTask(taskId: Long): PdfInspectionInfo = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext PdfInspectionInfo()
        if (task.status != DownloadStatus.COMPLETED || !task.fileName.endsWith(".pdf", ignoreCase = true)) {
            return@withContext PdfInspectionInfo()
        }
        runCatching {
            storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { file ->
                pdfBoxStudio.inspectPdf(file)
            }
        }.getOrDefault(PdfInspectionInfo())
    }

    suspend fun extractPdfTextFromTask(taskId: Long): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Download not found")
            require(task.status == DownloadStatus.COMPLETED && task.fileName.endsWith(".pdf", ignoreCase = true)) {
                "Select a completed PDF document"
            }
            val settings = preferences.settingsFlow.first()
            val base = UrlParser.sanitizeFileName(task.fileName.substringBeforeLast('.').ifBlank { "document" })
            val uniqueName = storage.resolveUniqueFileName("${base}_text.txt")
            val targetFile = storage.confinedTargetFile(uniqueName)
            val writtenBytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                pdfBoxStudio.extractFullTextToFile(srcFile, targetFile)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = "text/plain",
                exportToPublicDownloads = settings.exportToPublicDownloads
            )
            val entity = DownloadTaskEntity(
                url = "local://pdfbox/text/$uniqueName",
                finalUrl = "local://pdfbox/text/$uniqueName",
                fileName = uniqueName,
                category = DownloadCategory.DOCUMENT,
                status = DownloadStatus.COMPLETED,
                totalBytes = writtenBytes,
                downloadedBytes = writtenBytes,
                segmentCount = 1,
                mimeType = "text/plain",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun runNetworkBenchmark(
        onProgress: (NetworkBenchmarkUiState.Running) -> Unit
    ): Result<NetworkBenchmarkResult> = networkDiagnostics.runBenchmark(onProgress)

    suspend fun zipCompletedTasks(taskIds: List<Long>): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val tasks = taskIds.mapNotNull { dao.getTaskById(it) }
                .filter { it.status == DownloadStatus.COMPLETED }
            require(tasks.size >= 2) { "Select at least 2 completed downloads to pack as ZIP" }

            val settings = preferences.settingsFlow.first()
            val stagedFiles = mutableListOf<Pair<String, File>>()
            val tempCopies = mutableListOf<File>()
            try {
                for (task in tasks) {
                    val directFile = task.savePath.takeIf { it.isNotBlank() }?.let { File(it) }
                        ?.takeIf { it.exists() && it.isFile && it.canRead() }
                    if (directFile != null) {
                        stagedFiles.add(task.fileName to directFile)
                    } else if (task.mediaStoreUri.isNotBlank()) {
                        val tempCopy = File(context.cacheDir, "zip_stage_${task.id}_${System.nanoTime()}")
                        val copied = runCatching {
                            context.contentResolver.openInputStream(android.net.Uri.parse(task.mediaStoreUri))?.use { input ->
                                FileOutputStream(tempCopy).use { out -> input.copyTo(out, 64 * 1024) }
                            }
                            tempCopy.exists() && tempCopy.length() > 0L
                        }.getOrDefault(false)
                        if (copied) {
                            tempCopies.add(tempCopy)
                            stagedFiles.add(task.fileName to tempCopy)
                        } else {
                            tempCopy.delete()
                        }
                    }
                }
                require(stagedFiles.size >= 2) { "Could not read at least 2 files from storage" }

                val outName = storage.resolveUniqueFileName("DownloaderX_Pack_${stagedFiles.size}files.zip")
                val targetFile = storage.confinedTargetFile(outName)
                val writtenBytes = ArchiveEngine.packFilesToZip(stagedFiles, targetFile)
                val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                    privateFile = targetFile,
                    displayName = outName,
                    mimeType = "application/zip",
                    exportToPublicDownloads = settings.exportToPublicDownloads
                )
                val entity = DownloadTaskEntity(
                    url = "local://archive/zip/$outName",
                    finalUrl = "local://archive/zip/$outName",
                    fileName = outName,
                    category = DownloadCategory.ARCHIVE,
                    status = DownloadStatus.COMPLETED,
                    totalBytes = writtenBytes,
                    downloadedBytes = writtenBytes,
                    segmentCount = 1,
                    mimeType = "application/zip",
                    savePath = finalPath,
                    mediaStoreUri = mediaUri,
                    completedAt = System.currentTimeMillis()
                )
                entity.copy(id = dao.insertTask(entity))
            } finally {
                tempCopies.forEach { runCatching { it.delete() } }
            }
        }
    }

    suspend fun splitPdfTask(taskId: Long, pageRangeExpression: String): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Download not found")
            require(task.status == DownloadStatus.COMPLETED && task.fileName.endsWith(".pdf", ignoreCase = true)) {
                "Select a completed PDF document"
            }
            val settings = preferences.settingsFlow.first()
            val base = UrlParser.sanitizeFileName(task.fileName.substringBeforeLast('.').ifBlank { "document" })
            val safeRangeTag = pageRangeExpression.trim().replace(Regex("""[^0-9,-]"""), "").take(18).ifBlank { "pages" }
            val uniqueName = storage.resolveUniqueFileName("${base}_p${safeRangeTag}.pdf")
            val targetFile = storage.confinedTargetFile(uniqueName)
            val writtenBytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                pdfBoxStudio.splitPdfPages(
                    sourceFile = srcFile,
                    pageRangeExpression = pageRangeExpression,
                    outputFile = targetFile,
                    title = "${base} (Pages $safeRangeTag)"
                )
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(
                privateFile = targetFile,
                displayName = uniqueName,
                mimeType = "application/pdf",
                exportToPublicDownloads = settings.exportToPublicDownloads
            )
            val entity = DownloadTaskEntity(
                url = "local://pdfbox/split/$uniqueName",
                finalUrl = "local://pdfbox/split/$uniqueName",
                fileName = uniqueName,
                category = DownloadCategory.DOCUMENT,
                status = DownloadStatus.COMPLETED,
                totalBytes = writtenBytes,
                downloadedBytes = writtenBytes,
                segmentCount = 1,
                mimeType = "application/pdf",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun testCustomModel(model: CustomModelEntity): ModelConnectionTestResult =
        customModelEngine.testModelConnection(model)

    suspend fun analyzeWithModel(
        model: CustomModelEntity,
        pageUrl: String,
        pageTitle: String,
        textExcerpt: String,
        detectedSummary: String
    ): Result<ModelAnalysisResult> = customModelEngine.analyzePageOrDocument(
        model = model,
        pageUrl = pageUrl,
        pageTitle = pageTitle,
        textExcerpt = textExcerpt,
        detectedSummary = detectedSummary
    )

    suspend fun exportModelsJson(): String = withContext(Dispatchers.IO) {
        customModelEngine.exportModelsToJson(dao.getCustomModelsSnapshot())
    }

    suspend fun importModelsJson(rawJson: String): Result<Int> = withContext(Dispatchers.IO) {
        customModelEngine.importModelsFromJson(rawJson).map { imported ->
            dao.insertCustomModels(imported)
            imported.size
        }
    }

    // ───────────────────────── Telemetry & OS Lifecycle Guards ─────────────────────────

    private fun ensureTelemetryLoopRunning() {
        engineScope.launch {
            telemetryMutex.withLock {
                if (telemetryLoopJob?.isActive == true) return@withLock
                telemetryLoopJob = engineScope.launch {
                    var lastBatteryCheckMs = 0L
                    var lastSampleMs = System.currentTimeMillis()
                    while (isActive) {
                        if (activeStates.isEmpty()) {
                            speedTracker.resetGlobal()
                            _telemetry.value = EngineTelemetry()
                            break
                        }

                        val now = System.currentTimeMillis()
                        val intervalMs = (now - lastSampleMs).coerceAtLeast(100L)
                        lastSampleMs = now
                        val (aggSpeed, perTask) = speedTracker.sampleInterval(intervalMs, activeStates.keys)
                        val metricsMap = LinkedHashMap<Long, TaskLiveMetrics>(activeStates.size)
                        var totalThreads = 0

                        for ((id, rt) in activeStates) {
                            val pair = perTask[id]
                            val tSpeed = pair?.first ?: 0L
                            val tHistory = pair?.second.orEmpty()
                            val segs = rt.segments
                            val done = if (segs.isNotEmpty()) {
                                segs.sumOf { (it.currentByte.get() - it.startByte).coerceAtLeast(0L) }
                            } else {
                                rt.downloadedBytes.get()
                            }
                            val total = rt.totalBytes.get()
                            val eta = if (total > 0L && tSpeed > 0L && done < total) {
                                ((total - done) / tSpeed).coerceAtLeast(1L)
                            } else -1L
                            val threads = if (segs.isNotEmpty()) {
                                segs.count { it.active.get() }.coerceAtLeast(1)
                            } else {
                                rt.activeThreads.get().coerceAtLeast(0)
                            }
                            totalThreads += threads

                            metricsMap[id] = TaskLiveMetrics(
                                taskId = id,
                                fileName = rt.fileName,
                                downloadedBytes = done,
                                totalBytes = total,
                                speedBytesPerSec = tSpeed,
                                etaSeconds = eta,
                                activeThreads = threads,
                                speedHistory = tHistory,
                                segments = segs.map { it.toSnapshot() }
                            )

                            if (now - rt.lastDbCheckpointMs >= DB_CHECKPOINT_INTERVAL_MS && segs.isEmpty()) {
                                rt.lastDbCheckpointMs = now
                                runCatching { dao.updateTaskProgress(id, done, tSpeed) }
                            }
                        }

                        _telemetry.value = EngineTelemetry(
                            aggregateSpeedBytesPerSec = aggSpeed,
                            activeTaskCount = metricsMap.size,
                            activeThreadCount = totalThreads,
                            aggregateSpeedHistory = speedTracker.globalHistorySnapshot(),
                            taskMetrics = metricsMap
                        )

                        if (currentSettings.pauseOnLowBattery && now - lastBatteryCheckMs >= BATTERY_CHECK_INTERVAL_MS) {
                            lastBatteryCheckMs = now
                            if (isBatteryCriticallyLow()) {
                                pauseAll(LOW_BATTERY_REASON)
                                break
                            }
                        }

                        val cadence = when {
                            !isAppInForeground -> BACKGROUND_TELEMETRY_MS
                            isPowerSaveOrThermallyThrottled() -> POWER_SAVE_TELEMETRY_MS
                            else -> FOREGROUND_TELEMETRY_MS
                        }
                        delay(cadence)
                    }
                }
            }
        }
    }

    private fun cancelTaskExecution(taskId: Long) {
        muxer.cancelTask(taskId)
        cancelAllCallsForTask(taskId)
        activeJobs.remove(taskId)?.cancel()
    }

    private fun registerCall(taskId: Long, call: Call) {
        activeCalls.computeIfAbsent(taskId) { ConcurrentHashMap.newKeySet() }.add(call)
    }

    private fun unregisterCall(taskId: Long, call: Call) {
        activeCalls[taskId]?.remove(call)
    }

    private fun cancelAllCallsForTask(taskId: Long) {
        activeCalls.remove(taskId)?.forEach { runCatching { it.cancel() } }
    }

    private suspend fun recoverInterruptedTasksOnStartup() {
        val running = dao.getRunningTasks()
        for (task in running) {
            dao.updateTaskStatus(task.id, DownloadStatus.PAUSED, "Interrupted — tap Resume to continue")
        }
    }

    private fun registerNetworkCallback() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    engineScope.launch {
                        resumeAutoPausedTasks(NETWORK_WAIT_REASON)
                        if (isOnUnmeteredOrWifi()) {
                            resumeAutoPausedTasks(WIFI_WAIT_REASON)
                        }
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val onWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    engineScope.launch {
                        if (onWifi) {
                            resumeAutoPausedTasks(WIFI_WAIT_REASON)
                        } else if (currentSettings.wifiOnly && hasActiveTasks()) {
                            pauseAll(WIFI_WAIT_REASON)
                        }
                    }
                }

                override fun onLost(network: Network) {
                    engineScope.launch {
                        delay(1_200L)
                        if (cm.activeNetwork == null && hasActiveTasks()) {
                            pauseAll(NETWORK_WAIT_REASON)
                        }
                    }
                }
            })
        }
    }

    private suspend fun resumeAutoPausedTasks(reason: String) {
        val paused = dao.getTasksByStatus(DownloadStatus.PAUSED)
            .filter { it.errorMessage == reason }
        if (paused.isEmpty()) return
        paused.forEach { dao.updateTaskStatus(it.id, DownloadStatus.QUEUED, "") }
        scheduleQueuedTasks()
    }

    private fun isOnUnmeteredOrWifi(): Boolean {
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
        return (level * 100) / scale < 15
    }

    private fun isPowerSaveOrThermallyThrottled(): Boolean {
        return runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return false
            pm.isPowerSaveMode || pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        }.getOrDefault(false)
    }

    private fun effectiveWorkerCap(requested: Int): Int {
        return if (isPowerSaveOrThermallyThrottled()) requested.coerceAtMost(6) else requested
    }

    private fun syncForegroundService(activeCount: Int) {
        if (activeCount > 0) VeloxDownloadService.start(context)
        else VeloxDownloadService.stop(context)
    }

    companion object {
        private const val WIFI_WAIT_REASON = "Waiting for Wi-Fi connection"
        private const val NETWORK_WAIT_REASON = "Waiting for network to return"
        private const val LOW_BATTERY_REASON = "Paused — low battery (<15%)"
        private const val FOREGROUND_TELEMETRY_MS = 280L
        private const val POWER_SAVE_TELEMETRY_MS = 750L
        private const val BACKGROUND_TELEMETRY_MS = 2_000L
        private const val DB_CHECKPOINT_INTERVAL_MS = 4_000L
        private const val BATTERY_CHECK_INTERVAL_MS = 10_000L
        private const val PROBE_CACHE_TTL_MS = 90_000L
        private const val MAX_HTML_FETCH_BYTES = 6 * 1024 * 1024
    }
}
