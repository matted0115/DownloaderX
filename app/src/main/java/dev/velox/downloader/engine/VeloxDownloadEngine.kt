package dev.velox.downloader.engine

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import android.provider.MediaStore
import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadSegmentEntity
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SegmentState
import dev.velox.downloader.data.prefs.VeloxPreferences
import dev.velox.downloader.data.prefs.VeloxSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Intelligent Maximum-Throughput Multi-Segment Download Engine for Android 15 arm64-v8a:
 * - Adaptive segment planner (1..24 parallel connections scaled intelligently by file size)
 * - FastDnsCache with multi-IP CDN edge rotation across parallel workers
 * - 512 KB TCP receive window (HighThroughputSocketFactory) + HTTP/2 & keep-alive pool
 * - ETA-guided dynamic work-stealing (bisects slowest segment down to 128 KB tail)
 * - Automatic slow-socket stall rescue (recycles sockets stalled > 6s without losing a byte)
 * - Full Cookie, Referer, User-Agent propagation + HLS (.m3u8) parallel downloader + blob/data import
 */
class VeloxDownloadEngine(
    private val context: Context,
    private val dao: VeloxDao,
    private val preferences: VeloxPreferences
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val schedulerMutex = Mutex()
    private val limiter = TokenBucketLimiter()
    private val speedTracker = SpeedTracker(historyCapacity = 36)
    private val fastDns = FastDnsCache(ttlMs = 60_000L)

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 128
                maxRequestsPerHost = 32
            }
        )
        .dns(fastDns)
        .socketFactory(HighThroughputSocketFactory(receiveBufferBytes = 512 * 1024))
        .connectionPool(ConnectionPool(48, 5, TimeUnit.MINUTES))
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val hlsDownloader = HlsDownloader(okHttpClient, limiter)

    private class MutableSegmentRuntime(
        val id: Long,
        val index: Int,
        val startByte: Long,
        initialEndByte: Long,
        initialCurrentByte: Long,
        initialActive: Boolean
    ) {
        val endByte = AtomicLong(initialEndByte)
        val currentByte = AtomicLong(initialCurrentByte)
        val active = AtomicBoolean(initialActive)
        val done = AtomicBoolean(false)
        val lastProgressMs = AtomicLong(System.currentTimeMillis())
        val recentBytesPerSec = AtomicLong(1L)

        fun remainingBytes(): Long = (endByte.get() - currentByte.get() + 1L).coerceAtLeast(0L)
        fun downloadedBytes(): Long = (currentByte.get() - startByte).coerceAtLeast(0L)

        /** Higher score = slower / longer ETA -> prime target for work-stealing bisection */
        fun estimatedRemainingMillis(): Long {
            val rem = remainingBytes()
            val spd = recentBytesPerSec.get().coerceAtLeast(16_384L)
            return (rem * 1000L) / spd
        }
    }

    private class ActiveTaskHandle(
        val taskId: Long,
        val job: Job,
        val totalBytes: AtomicLong,
        val downloadedBytes: AtomicLong,
        val segments: CopyOnWriteArrayList<MutableSegmentRuntime>,
        val nextSegmentIndex: AtomicInteger
    )

    private val activeHandles = ConcurrentHashMap<Long, ActiveTaskHandle>()
    private val _telemetry = MutableStateFlow(EngineTelemetry())
    val telemetry: StateFlow<EngineTelemetry> = _telemetry.asStateFlow()

    @Volatile
    private var currentSettings: VeloxSettings = VeloxSettings()

    init {
        engineScope.launch {
            preferences.settingsFlow.collect { settings ->
                currentSettings = settings
                fastDns.rotateEdgeIps = settings.turboModeEnabled
                limiter.setLimitKbps(settings.globalSpeedLimitKbps)
                if (settings.wifiOnly && !isOnUnmeteredWifi()) {
                    pauseAllInternal()
                } else {
                    scheduleQueuedTasks()
                }
            }
        }

        // Recover any tasks left running before a process termination
        engineScope.launch {
            val stale = dao.getRunningTasks()
            for (task in stale) {
                dao.updateTaskStatus(task.id, DownloadStatus.PAUSED, "")
            }
            scheduleQueuedTasks()
        }

        // 250ms telemetry loop for fluid 120Hz UI updates & Room checkpointing
        engineScope.launch {
            var lastSampleMs = System.currentTimeMillis()
            var dbFlushCounter = 0
            while (isActive) {
                delay(250L)
                val now = System.currentTimeMillis()
                val elapsed = (now - lastSampleMs).coerceAtLeast(100L)
                lastSampleMs = now

                val activeIds = activeHandles.keys.toSet()
                val (globalSpeed, perTaskSpeeds) = speedTracker.sampleInterval(elapsed, activeIds)

                var totalActiveThreads = 0
                val metricsMap = HashMap<Long, TaskLiveMetrics>(activeHandles.size)
                dbFlushCounter++
                val shouldFlushDb = dbFlushCounter >= 3 // ~750ms Room checkpoint cadence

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
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        speedBytesPerSec = taskSpeed,
                        etaSeconds = etaSeconds,
                        activeThreads = activeThreads,
                        speedHistory = history,
                        segments = segSnapshots
                    )

                    if (shouldFlushDb) {
                        dao.updateTaskProgress(taskId, downloaded, taskSpeed)
                        for (seg in segments) {
                            val state = when {
                                seg.done.get() -> SegmentState.DONE
                                seg.active.get() -> SegmentState.ACTIVE
                                else -> SegmentState.PENDING
                            }
                            dao.updateSegmentProgress(
                                segmentId = seg.id,
                                currentByte = seg.currentByte.get(),
                                endByte = seg.endByte.get(),
                                state = state
                            )
                        }
                    }
                }

                if (shouldFlushDb) dbFlushCounter = 0

                _telemetry.value = EngineTelemetry(
                    aggregateSpeedBytesPerSec = globalSpeed,
                    activeTaskCount = activeHandles.size,
                    activeThreadCount = totalActiveThreads,
                    aggregateSpeedHistory = speedTracker.globalHistorySnapshot(),
                    taskMetrics = metricsMap
                )

                syncForegroundService(activeHandles.size)
            }
        }
    }

    suspend fun probeUrl(
        url: String,
        userAgent: String = currentSettings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<ProbeResult> = withContext(Dispatchers.IO) {
        runCatching {
            val headRequest = buildRequest(url, userAgent, referer, cookieHeader).head().build()
            var finalUrl = url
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

            // Fallback to Range: bytes=0-0 GET when server rejects HEAD or hides Content-Range
            if (!headSucceeded || !supportsRanges || contentLength <= 0L) {
                val rangeReq = buildRequest(finalUrl, userAgent, referer, cookieHeader)
                    .get()
                    .header("Range", "bytes=0-0")
                    .build()
                okHttpClient.newCall(rangeReq).execute().use { resp ->
                    if (resp.isSuccessful || resp.code == 206) {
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
                    } else if (!headSucceeded) {
                        throw IllegalStateException("HTTP ${resp.code} ${resp.message}")
                    }
                }
            }

            val cleanMime = contentType?.substringBefore(';')?.trim().orEmpty().ifBlank { "application/octet-stream" }
            val isHls = CategoryClassifier.isHlsUrlOrMime(finalUrl, cleanMime)
            val isHtml = cleanMime.equals("text/html", ignoreCase = true) &&
                contentDisposition.isNullOrBlank() &&
                !isHls

            var suggestedName = UrlParser.extractFileName(finalUrl, contentDisposition, cleanMime)
            if (isHls && !suggestedName.endsWith(".mp4", ignoreCase = true) && !suggestedName.endsWith(".ts", ignoreCase = true)) {
                suggestedName = suggestedName.substringBeforeLast('.') + ".mp4"
            }

            ProbeResult(
                originalUrl = url,
                finalUrl = finalUrl,
                suggestedFileName = suggestedName,
                contentLength = contentLength,
                supportsRanges = supportsRanges && contentLength > 0L,
                mimeType = cleanMime,
                etag = etag,
                category = CategoryClassifier.classify(suggestedName, cleanMime),
                isHtmlPage = isHtml,
                isHlsStream = isHls
            )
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
        val isHls = preProbed?.isHlsStream ?: CategoryClassifier.isHlsUrlOrMime(url, preProbed?.mimeType)
        val rawName = explicitFileName.trim().ifBlank {
            preProbed?.suggestedFileName ?: UrlParser.extractFileName(url, null, preProbed?.mimeType)
        }
        val normalizedName = if (isHls && !rawName.endsWith(".mp4", ignoreCase = true) && !rawName.endsWith(".ts", ignoreCase = true)) {
            UrlParser.sanitizeFileName(rawName.substringBeforeLast('.') + ".mp4")
        } else {
            UrlParser.sanitizeFileName(rawName)
        }

        val uniqueName = resolveUniqueFileName(normalizedName)
        val targetFile = confinedTargetFile(uniqueName)

        val entity = DownloadTaskEntity(
            url = url.trim(),
            finalUrl = preProbed?.finalUrl ?: url.trim(),
            fileName = uniqueName,
            category = preProbed?.category ?: CategoryClassifier.classify(uniqueName, preProbed?.mimeType),
            status = DownloadStatus.QUEUED,
            totalBytes = preProbed?.contentLength ?: -1L,
            downloadedBytes = 0L,
            segmentCount = segmentCount.coerceIn(1, 24),
            supportsRanges = preProbed?.supportsRanges ?: false,
            etag = preProbed?.etag.orEmpty(),
            mimeType = preProbed?.mimeType ?: "application/octet-stream",
            savePath = targetFile.absolutePath,
            userAgent = userAgent.ifBlank { currentSettings.defaultUserAgentPreset.value },
            referer = referer.trim(),
            cookieHeader = cookieHeader.trim(),
            isHlsStream = isHls,
            expectedChecksum = expectedChecksum.trim().lowercase()
        )

        val id = dao.insertTask(entity)
        scheduleQueuedTasks()
        return id
    }

    /**
     * Imports a JavaScript `blob:` or `data:` download captured from the built-in Browser
     * straight into Velox's downloads directory and MediaStore.
     */
    suspend fun importBlobBytes(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        bytes: ByteArray
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = resolveUniqueFileName(UrlParser.sanitizeFileName(fileName))
            val targetFile = confinedTargetFile(safeName)
            targetFile.writeBytes(bytes)
            val cleanMime = mimeType.substringBefore(';').trim().ifBlank { "application/octet-stream" }
            val mediaUri = if (currentSettings.exportToPublicDownloads) {
                exportToMediaStoreDownloads(targetFile, safeName, cleanMime).orEmpty()
            } else {
                ""
            }
            val now = System.currentTimeMillis()
            dao.insertTask(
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
                    savePath = targetFile.absolutePath,
                    mediaStoreUri = mediaUri,
                    createdAt = now,
                    completedAt = now
                )
            )
        }
    }

    suspend fun pauseTask(taskId: Long) {
        val handle = activeHandles.remove(taskId)
        handle?.job?.cancel()
        speedTracker.clearTask(taskId)
        dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, "")
        scheduleQueuedTasks()
    }

    suspend fun resumeTask(taskId: Long) {
        val task = dao.getTaskById(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED) return
        if (currentSettings.wifiOnly && !isOnUnmeteredWifi()) {
            dao.updateTaskStatus(taskId, DownloadStatus.PAUSED, "Waiting for Wi-Fi connection")
            return
        }
        dao.updateTaskStatus(taskId, DownloadStatus.QUEUED, "")
        scheduleQueuedTasks()
    }

    suspend fun retryTask(taskId: Long) {
        val task = dao.getTaskById(taskId) ?: return
        pauseTask(taskId)
        partFileFor(task.savePath).delete()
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

    suspend fun deleteTask(taskId: Long, deleteFileFromDisk: Boolean) {
        val handle = activeHandles.remove(taskId)
        handle?.job?.cancel()
        speedTracker.clearTask(taskId)
        val task = dao.getTaskById(taskId)
        if (task != null) {
            partFileFor(task.savePath).delete()
            if (deleteFileFromDisk && task.savePath.isNotBlank()) {
                val f = File(task.savePath)
                if (isInsideDownloadsDir(f)) {
                    f.delete()
                }
            }
        }
        dao.deleteTaskById(taskId)
        scheduleQueuedTasks()
    }

    suspend fun pauseAll() {
        pauseAllInternal()
    }

    suspend fun resumeAll() {
        val paused = dao.getTasksByStatus(DownloadStatus.PAUSED) + dao.getTasksByStatus(DownloadStatus.FAILED)
        for (task in paused) {
            dao.updateTaskStatus(task.id, DownloadStatus.QUEUED, "")
        }
        scheduleQueuedTasks()
    }

    suspend fun clearCompleted() {
        dao.deleteCompletedTasks()
    }

    suspend fun clearTempPartFiles(): Int = withContext(Dispatchers.IO) {
        val dir = getDownloadsDirectory()
        val activePaths = activeHandles.keys.mapNotNull { id ->
            dao.getTaskById(id)?.savePath?.let { partFileFor(it).absolutePath }
        }.toSet()

        var deletedCount = 0
        dir.listFiles()?.forEach { file ->
            if ((file.name.endsWith(".veloxpart") || file.name.startsWith(".hls_")) &&
                file.absolutePath !in activePaths
            ) {
                val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
                if (deleted) deletedCount++
            }
        }
        deletedCount
    }

    suspend fun computeFileSha256(taskId: Long): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Transfer not found")
            val file = File(task.savePath)
            if (!file.exists()) error("Local file does not exist")

            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(128 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            dao.updateComputedSha256(taskId, hex)
            hex
        }
    }

    fun getDownloadsDirectory(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun calculateLocalStorageBytes(): Long {
        val dir = getDownloadsDirectory()
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    private suspend fun pauseAllInternal() {
        val handles = activeHandles.values.toList()
        activeHandles.clear()
        handles.forEach {
            it.job.cancel()
            speedTracker.clearTask(it.taskId)
        }
        dao.pauseAllActiveTasksInDb()
        syncForegroundService(0)
    }

    private suspend fun scheduleQueuedTasks() {
        schedulerMutex.withLock {
            val settings = preferences.settingsFlow.first()
            currentSettings = settings
            if (settings.wifiOnly && !isOnUnmeteredWifi()) return

            val slotsAvailable = settings.maxConcurrentTasks - activeHandles.size
            if (slotsAvailable <= 0) return

            val queued = dao.getTasksByStatus(DownloadStatus.QUEUED)
            for (task in queued.take(slotsAvailable)) {
                if (activeHandles.containsKey(task.id)) continue
                launchTaskWorker(task.id)
            }
        }
    }

    private fun launchTaskWorker(taskId: Long) {
        val segmentsList = CopyOnWriteArrayList<MutableSegmentRuntime>()
        val totalBytesAtomic = AtomicLong(-1L)
        val downloadedAtomic = AtomicLong(0L)
        val nextSegIdx = AtomicInteger(0)

        val job = engineScope.launch {
            try {
                executeTask(
                    taskId = taskId,
                    totalBytesAtomic = totalBytesAtomic,
                    downloadedAtomic = downloadedAtomic,
                    segmentsList = segmentsList,
                    nextSegIdx = nextSegIdx
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message?.take(220) ?: "Transfer interrupted"
                dao.updateTaskStatus(taskId, DownloadStatus.FAILED, msg)
            } finally {
                activeHandles.remove(taskId)
                speedTracker.clearTask(taskId)
                scheduleQueuedTasks()
            }
        }

        activeHandles[taskId] = ActiveTaskHandle(
            taskId = taskId,
            job = job,
            totalBytes = totalBytesAtomic,
            downloadedBytes = downloadedAtomic,
            segments = segmentsList,
            nextSegmentIndex = nextSegIdx
        )
    }

    private suspend fun executeTask(
        taskId: Long,
        totalBytesAtomic: AtomicLong,
        downloadedAtomic: AtomicLong,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger
    ) {
        var task = dao.getTaskById(taskId) ?: return
        val settings = currentSettings

        // Step 1: Probe URL if metadata isn't fully discovered yet
        if (!task.isHlsStream && (task.totalBytes <= 0L || !task.supportsRanges)) {
            dao.updateTaskStatus(taskId, DownloadStatus.PROBING, "")
            val probe = probeUrl(task.url, task.userAgent, task.referer, task.cookieHeader).getOrNull()
            if (probe != null) {
                val shouldAdoptProbeName = task.fileName.startsWith("download_") ||
                    task.fileName.endsWith(".bin") ||
                    (probe.isHlsStream && !task.fileName.endsWith(".mp4", ignoreCase = true))
                val updatedName = if (shouldAdoptProbeName) {
                    resolveUniqueFileName(probe.suggestedFileName)
                } else {
                    task.fileName
                }
                val updatedPath = if (updatedName != task.fileName || task.savePath.isBlank()) {
                    confinedTargetFile(updatedName).absolutePath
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
                    isHlsStream = probe.isHlsStream
                )
                dao.updateTask(task)
            }
        }

        totalBytesAtomic.set(task.totalBytes)
        dao.updateTaskStatus(taskId, DownloadStatus.DOWNLOADING, "")

        val finalFile = if (task.savePath.isNotBlank()) {
            File(task.savePath)
        } else {
            confinedTargetFile(task.fileName)
        }
        finalFile.parentFile?.mkdirs()
        val partFile = partFileFor(finalFile.absolutePath)

        val bufferSizeBytes = settings.bufferSizeKb * 1024

        if (task.isHlsStream || CategoryClassifier.isHlsUrlOrMime(task.finalUrl, task.mimeType)) {
            hlsDownloader.downloadHlsStream(
                playlistUrl = task.finalUrl,
                outputFile = partFile,
                userAgent = task.userAgent,
                referer = task.referer,
                cookieHeader = task.cookieHeader,
                maxParallelWorkers = task.segmentCount.coerceIn(4, 16),
                autoRetry = settings.autoRetry,
                onBytesDelta = { delta -> speedTracker.recordBytes(task.id, delta) },
                onProgressEstimate = { doneBytes, estTotal ->
                    downloadedAtomic.set(doneBytes)
                    totalBytesAtomic.set(estTotal)
                }
            )
        } else {
            val optimalSegments = computeOptimalSegments(
                totalBytes = task.totalBytes,
                requestedMax = task.segmentCount,
                turboEnabled = settings.turboModeEnabled
            )
            val canMultiSegment = task.supportsRanges && task.totalBytes >= MIN_MULTI_SEGMENT_BYTES && optimalSegments > 1

            if (canMultiSegment) {
                runMultiSegmentDownload(
                    task = task,
                    workerCount = optimalSegments,
                    partFile = partFile,
                    segmentsList = segmentsList,
                    nextSegIdx = nextSegIdx,
                    bufferSizeBytes = bufferSizeBytes
                )
            } else {
                runSingleStreamDownload(
                    task = task,
                    partFile = partFile,
                    totalBytesAtomic = totalBytesAtomic,
                    downloadedAtomic = downloadedAtomic,
                    bufferSizeBytes = bufferSizeBytes
                )
            }
        }

        // Atomic move .veloxpart -> finalFile
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }

        val finalSize = finalFile.length()
        val mediaUri = if (currentSettings.exportToPublicDownloads) {
            exportToMediaStoreDownloads(finalFile, task.fileName, task.mimeType).orEmpty()
        } else {
            ""
        }

        dao.markTaskCompleted(
            taskId = taskId,
            finalBytes = finalSize,
            savePath = finalFile.absolutePath,
            mediaStoreUri = mediaUri,
            completedAt = System.currentTimeMillis()
        )
    }

    /**
     * Intelligent Adaptive Segment Planner:
     * Balances TCP handshake latency against multi-stream bandwidth saturation.
     */
    private fun computeOptimalSegments(
        totalBytes: Long,
        requestedMax: Int,
        turboEnabled: Boolean
    ): Int {
        val cap = requestedMax.coerceIn(1, 24)
        if (!turboEnabled) return cap
        if (totalBytes <= 0L) return 1
        val mb = totalBytes / (1024L * 1024L)
        val recommended = when {
            totalBytes < MIN_MULTI_SEGMENT_BYTES -> 1
            mb < 2L -> 4
            mb < 16L -> 8
            mb < 100L -> 16
            else -> 24
        }
        return minOf(cap, recommended).coerceAtLeast(1)
    }

    private suspend fun runMultiSegmentDownload(
        task: DownloadTaskEntity,
        workerCount: Int,
        partFile: File,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger,
        bufferSizeBytes: Int
    ) {
        val totalBytes = task.totalBytes
        var persistedSegments = dao.getSegmentsForTask(task.id)

        if (persistedSegments.isEmpty() || !partFile.exists() || partFile.length() != totalBytes) {
            dao.deleteSegmentsForTask(task.id)
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.setLength(totalBytes)
            }
            val chunkSize = totalBytes / workerCount
            val initialSegments = (0 until workerCount).map { idx ->
                val start = idx * chunkSize
                val end = if (idx == workerCount - 1) totalBytes - 1L else ((idx + 1) * chunkSize) - 1L
                DownloadSegmentEntity(
                    taskId = task.id,
                    segmentIndex = idx,
                    startByte = start,
                    endByte = end,
                    currentByte = start,
                    state = SegmentState.PENDING
                )
            }
            dao.insertSegments(initialSegments)
            persistedSegments = dao.getSegmentsForTask(task.id)
        }

        segmentsList.clear()
        val runtimeSegments = persistedSegments.map { entity ->
            val isDone = entity.currentByte > entity.endByte
            MutableSegmentRuntime(
                id = entity.id,
                index = entity.segmentIndex,
                startByte = entity.startByte,
                initialEndByte = entity.endByte,
                initialCurrentByte = entity.currentByte,
                initialActive = false
            ).apply {
                done.set(isDone)
            }
        }
        segmentsList.addAll(runtimeSegments)
        nextSegIdx.set((persistedSegments.maxOfOrNull { it.segmentIndex } ?: 0) + 1)

        val stealMutex = Mutex()
        val initialPendingQueue = ArrayDeque(runtimeSegments.filter { !it.done.get() })

        coroutineScope {
            val workers = (0 until workerCount).map {
                async(Dispatchers.IO) {
                    while (isActive) {
                        val segment: MutableSegmentRuntime = stealMutex.withLock {
                            if (initialPendingQueue.isNotEmpty()) {
                                initialPendingQueue.removeFirst()
                            } else if (currentSettings.workStealingEnabled) {
                                tryStealSlowestSegment(task.id, segmentsList, nextSegIdx)
                            } else {
                                null
                            }
                        } ?: break

                        downloadSegmentRange(
                            task = task,
                            partFile = partFile,
                            segment = segment,
                            bufferSizeBytes = bufferSizeBytes
                        )
                    }
                }
            }
            workers.awaitAll()
        }

        if (segmentsList.any { !it.done.get() }) {
            throw IllegalStateException("One or more segments failed to complete")
        }
    }

    /**
     * ETA-Guided Dynamic Work-Stealing:
     * Picks the active segment with the longest predicted remaining time (remainingBytes / workerSpeed)
     * and bisects its remaining range down to a 128 KB minimum tail threshold.
     */
    private suspend fun tryStealSlowestSegment(
        taskId: Long,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger
    ): MutableSegmentRuntime? {
        val candidate = segmentsList
            .filter { it.active.get() && !it.done.get() && it.remainingBytes() >= MIN_STEAL_SPLIT_BYTES }
            .maxByOrNull { it.estimatedRemainingMillis() }
            ?: return null

        val current = candidate.currentByte.get()
        val oldEnd = candidate.endByte.get()
        val remaining = oldEnd - current + 1L
        if (remaining < MIN_STEAL_SPLIT_BYTES) return null

        val mid = current + (remaining / 2L)
        val newCandidateEnd = mid - 1L
        if (!candidate.endByte.compareAndSet(oldEnd, newCandidateEnd)) return null

        val newIndex = nextSegIdx.getAndIncrement()
        val newEntity = DownloadSegmentEntity(
            taskId = taskId,
            segmentIndex = newIndex,
            startByte = mid,
            endByte = oldEnd,
            currentByte = mid,
            state = SegmentState.ACTIVE
        )
        val newId = dao.insertSegment(newEntity)
        val stolenRuntime = MutableSegmentRuntime(
            id = newId,
            index = newIndex,
            startByte = mid,
            initialEndByte = oldEnd,
            initialCurrentByte = mid,
            initialActive = true
        )
        segmentsList.add(stolenRuntime)
        return stolenRuntime
    }

    private suspend fun downloadSegmentRange(
        task: DownloadTaskEntity,
        partFile: File,
        segment: MutableSegmentRuntime,
        bufferSizeBytes: Int
    ) {
        segment.active.set(true)
        val maxRetries = if (currentSettings.autoRetry) 4 else 0
        var attempt = 0

        try {
            while (true) {
                val startOffset = segment.currentByte.get()
                val targetEnd = segment.endByte.get()
                if (startOffset > targetEnd) {
                    segment.done.set(true)
                    return
                }

                try {
                    val req = buildRequest(task.finalUrl, task.userAgent, task.referer, task.cookieHeader)
                        .get()
                        .header("Range", "bytes=$startOffset-$targetEnd")
                        .build()

                    val call = okHttpClient.newCall(req)
                    // Stall watchdog coroutine: recycles a hung socket after 7s of zero progress in Turbo mode
                    val watchdog = if (currentSettings.turboModeEnabled) {
                        engineScope.launch {
                            while (isActive) {
                                delay(2500L)
                                val idleMs = System.currentTimeMillis() - segment.lastProgressMs.get()
                                if (idleMs > 7_000L && !segment.done.get()) {
                                    call.cancel()
                                    break
                                }
                            }
                        }
                    } else null

                    try {
                        call.execute().use { response ->
                            if (response.code != 206 && !(response.code == 200 && startOffset == 0L)) {
                                throw IllegalStateException("HTTP ${response.code} on segment #${segment.index}")
                            }
                            val body = response.body ?: throw IllegalStateException("Empty body on segment #${segment.index}")
                            val input = body.byteStream()
                            val rawBuf = ByteArray(bufferSizeBytes)

                            RandomAccessFile(partFile, "rw").use { raf ->
                                val channel = raf.channel
                                var position = startOffset
                                var windowStartMs = System.currentTimeMillis()
                                var windowBytes = 0L
                                segment.lastProgressMs.set(windowStartMs)

                                while (true) {
                                    val currentEnd = segment.endByte.get()
                                    if (position > currentEnd) break

                                    val remainingToRead = (currentEnd - position + 1L)
                                    val toRead = minOf(rawBuf.size.toLong(), remainingToRead).toInt()
                                    val bytesRead = input.read(rawBuf, 0, toRead)
                                    if (bytesRead <= 0) break

                                    limiter.acquire(bytesRead)

                                    val byteBuffer = ByteBuffer.wrap(rawBuf, 0, bytesRead)
                                    var writePos = position
                                    while (byteBuffer.hasRemaining()) {
                                        writePos += channel.write(byteBuffer, writePos)
                                    }

                                    position += bytesRead
                                    segment.currentByte.set(position)
                                    speedTracker.recordBytes(task.id, bytesRead.toLong())

                                    val now = System.currentTimeMillis()
                                    segment.lastProgressMs.set(now)
                                    windowBytes += bytesRead
                                    val dt = now - windowStartMs
                                    if (dt >= 500L) {
                                        segment.recentBytesPerSec.set((windowBytes * 1000L) / dt)
                                        windowStartMs = now
                                        windowBytes = 0L
                                    }
                                }
                            }
                        }
                    } finally {
                        watchdog?.cancel()
                    }

                    if (segment.currentByte.get() > segment.endByte.get()) {
                        segment.done.set(true)
                        dao.updateSegmentProgress(
                            segmentId = segment.id,
                            currentByte = segment.currentByte.get(),
                            endByte = segment.endByte.get(),
                            state = SegmentState.DONE
                        )
                        return
                    } else {
                        throw IllegalStateException("Socket closed early on segment #${segment.index}")
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (attempt >= maxRetries) {
                        dao.updateSegmentProgress(
                            segmentId = segment.id,
                            currentByte = segment.currentByte.get(),
                            endByte = segment.endByte.get(),
                            state = SegmentState.ERROR
                        )
                        throw e
                    }
                    attempt++
                    delay(800L * attempt)
                }
            }
        } finally {
            segment.active.set(false)
        }
    }

    private suspend fun runSingleStreamDownload(
        task: DownloadTaskEntity,
        partFile: File,
        totalBytesAtomic: AtomicLong,
        downloadedAtomic: AtomicLong,
        bufferSizeBytes: Int
    ) {
        val existingLen = if (partFile.exists() && task.supportsRanges) partFile.length() else 0L
        val reqBuilder = buildRequest(task.finalUrl, task.userAgent, task.referer, task.cookieHeader).get()
        if (existingLen > 0L) {
            reqBuilder.header("Range", "bytes=$existingLen-")
        }

        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IllegalStateException("HTTP ${response.code} ${response.message}")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val append = response.code == 206 && existingLen > 0L
            val contentLen = body.contentLength()
            if (contentLen > 0L) {
                val total = if (append) existingLen + contentLen else contentLen
                totalBytesAtomic.set(total)
            }

            var written = if (append) existingLen else 0L
            downloadedAtomic.set(written)

            val rawBuf = ByteArray(bufferSizeBytes)
            RandomAccessFile(partFile, "rw").use { raf ->
                if (append) {
                    raf.seek(existingLen)
                } else {
                    raf.setLength(0L)
                }
                val input = body.byteStream()
                while (true) {
                    val read = input.read(rawBuf)
                    if (read <= 0) break
                    limiter.acquire(read)
                    raf.write(rawBuf, 0, read)
                    written += read
                    downloadedAtomic.set(written)
                    speedTracker.recordBytes(task.id, read.toLong())
                }
            }
        }
    }

    private fun exportToMediaStoreDownloads(sourceFile: File, displayName: String, mimeType: String): String? {
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Velox")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 128 * 1024)
                }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        }.getOrNull()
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

    private fun confinedTargetFile(fileName: String): File {
        val dir = getDownloadsDirectory()
        val safeName = UrlParser.sanitizeFileName(fileName)
        val candidate = File(dir, safeName)
        val basePrefix = dir.canonicalPath + File.separator
        require(candidate.canonicalPath.startsWith(basePrefix)) {
            "Invalid destination filename"
        }
        return candidate
    }

    private fun isInsideDownloadsDir(file: File): Boolean {
        val basePrefix = getDownloadsDirectory().canonicalPath + File.separator
        return runCatching { file.canonicalPath.startsWith(basePrefix) }.getOrDefault(false)
    }

    private fun resolveUniqueFileName(desired: String): String {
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

    private fun partFileFor(savePath: String): File = File("$savePath.veloxpart")

    private fun isOnUnmeteredWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun syncForegroundService(activeCount: Int) {
        if (activeCount > 0) {
            VeloxDownloadService.start(context)
        } else {
            VeloxDownloadService.stop(context)
        }
    }

    companion object {
        private const val MIN_MULTI_SEGMENT_BYTES = 256L * 1024L // 256 KB
        private const val MIN_STEAL_SPLIT_BYTES = 128L * 1024L // 128 KB tail bisection
    }
}
