package dev.velox.downloader.engine

import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.DownloadSegmentEntity
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.SegmentState
import dev.velox.downloader.data.prefs.VeloxSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

internal class MutableSegmentRuntime(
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

    fun estimatedRemainingMillis(): Long {
        val rem = remainingBytes()
        val spd = recentBytesPerSec.get().coerceAtLeast(16_384L)
        return (rem * 1000L) / spd
    }
}

private class RangeNotHonoredException : Exception("Server ignored Range header")

/**
 * Multi-segment & single-stream HTTP/HTTPS transfer worker with:
 * - Adaptive connection scaling (1..24)
 * - ETA-guided dynamic work-stealing down to 128 KB tails
 * - Stall watchdog that recycles hung sockets without losing bytes
 * - Automatic fallback to single-stream if a server ignores Range requests (HTTP 200)
 * - Instant OkHttp call cancellation and guaranteed Room checkpointing on pause/exit
 */
internal class SegmentDownloader(
    private val dao: VeloxDao,
    private val okHttpClient: OkHttpClient,
    private val limiter: TokenBucketLimiter,
    private val speedTracker: SpeedTracker,
    private val settingsProvider: () -> VeloxSettings,
    private val requestBuilder: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Request.Builder
) {

    fun computeOptimalSegments(totalBytes: Long, requestedMax: Int, turboEnabled: Boolean): Int {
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

    suspend fun downloadMultiSegmentOrFallback(
        task: DownloadTaskEntity,
        workerCount: Int,
        partFile: File,
        totalBytesAtomic: AtomicLong,
        downloadedAtomic: AtomicLong,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger,
        bufferSizeBytes: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ) {
        try {
            runMultiSegmentDownload(
                task = task,
                workerCount = workerCount,
                partFile = partFile,
                segmentsList = segmentsList,
                nextSegIdx = nextSegIdx,
                bufferSizeBytes = bufferSizeBytes,
                registerCall = registerCall,
                unregisterCall = unregisterCall
            )
        } catch (_: RangeNotHonoredException) {
            // Server advertised Accept-Ranges but returned 200 OK; cleanly fall back to single-stream
            segmentsList.clear()
            dao.deleteSegmentsForTask(task.id)
            runSingleStreamDownload(
                task = task.copy(supportsRanges = false),
                partFile = partFile,
                totalBytesAtomic = totalBytesAtomic,
                downloadedAtomic = downloadedAtomic,
                bufferSizeBytes = bufferSizeBytes,
                registerCall = registerCall,
                unregisterCall = unregisterCall
            )
        }
    }

    private suspend fun runMultiSegmentDownload(
        task: DownloadTaskEntity,
        workerCount: Int,
        partFile: File,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger,
        bufferSizeBytes: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ) {
        val totalBytes = task.totalBytes
        var persistedSegments = dao.getSegmentsForTask(task.id)

        if (persistedSegments.isEmpty() || !partFile.exists() || partFile.length() != totalBytes) {
            dao.deleteSegmentsForTask(task.id)
            RandomAccessFile(partFile, "rw").use { raf -> raf.setLength(totalBytes) }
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
            MutableSegmentRuntime(
                id = entity.id,
                index = entity.segmentIndex,
                startByte = entity.startByte,
                initialEndByte = entity.endByte,
                initialCurrentByte = entity.currentByte,
                initialActive = false
            ).apply {
                done.set(entity.currentByte > entity.endByte)
            }
        }
        segmentsList.addAll(runtimeSegments)
        nextSegIdx.set((persistedSegments.maxOfOrNull { it.segmentIndex } ?: 0) + 1)

        val stealMutex = Mutex()
        val initialPendingQueue = ArrayDeque(runtimeSegments.filter { !it.done.get() })

        try {
            coroutineScope {
                val workers = (0 until workerCount).map {
                    async(Dispatchers.IO) {
                        while (isActive) {
                            val segment = stealMutex.withLock {
                                if (initialPendingQueue.isNotEmpty()) {
                                    initialPendingQueue.removeFirst()
                                } else if (settingsProvider().workStealingEnabled) {
                                    tryStealSlowestSegment(task.id, segmentsList, nextSegIdx)
                                } else {
                                    null
                                }
                            } ?: break

                            downloadSegmentRange(
                                task = task,
                                partFile = partFile,
                                segment = segment,
                                bufferSizeBytes = bufferSizeBytes,
                                registerCall = registerCall,
                                unregisterCall = unregisterCall
                            )
                        }
                    }
                }
                workers.awaitAll()
            }
        } finally {
            // Always persist exact byte offsets on pause/cancel/error so resume loses zero bytes
            withContext(NonCancellable + Dispatchers.IO) {
                val totalDone = segmentsList.sumOf { it.downloadedBytes() }
                dao.updateTaskProgress(task.id, totalDone, 0L)
                for (seg in segmentsList) {
                    val state = if (seg.done.get()) SegmentState.DONE else SegmentState.PENDING
                    dao.updateSegmentProgress(seg.id, seg.currentByte.get(), seg.endByte.get(), state)
                }
            }
        }

        if (segmentsList.any { !it.done.get() }) {
            throw IllegalStateException("One or more segments failed to complete")
        }
    }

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
        val newId = dao.insertSegment(
            DownloadSegmentEntity(
                taskId = taskId,
                segmentIndex = newIndex,
                startByte = mid,
                endByte = oldEnd,
                currentByte = mid,
                state = SegmentState.ACTIVE
            )
        )
        // Persist candidate's narrowed endByte right away
        dao.updateSegmentProgress(candidate.id, current, newCandidateEnd, SegmentState.ACTIVE)

        val stolen = MutableSegmentRuntime(
            id = newId,
            index = newIndex,
            startByte = mid,
            initialEndByte = oldEnd,
            initialCurrentByte = mid,
            initialActive = true
        )
        segmentsList.add(stolen)
        return stolen
    }

    private suspend fun downloadSegmentRange(
        task: DownloadTaskEntity,
        partFile: File,
        segment: MutableSegmentRuntime,
        bufferSizeBytes: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ) {
        segment.active.set(true)
        val maxRetries = if (settingsProvider().autoRetry) 4 else 0
        var attempt = 0

        try {
            while (true) {
                coroutineContext.ensureActive()
                val startOffset = segment.currentByte.get()
                val targetEnd = segment.endByte.get()
                if (startOffset > targetEnd) {
                    segment.done.set(true)
                    return
                }

                val reqBuilder = requestBuilder(task.finalUrl, task.userAgent, task.referer, task.cookieHeader)
                    .get()
                    .header("Range", "bytes=$startOffset-$targetEnd")
                if (task.etag.isNotBlank()) {
                    reqBuilder.header("If-Range", task.etag)
                }

                val call = okHttpClient.newCall(reqBuilder.build())
                registerCall(call)

                try {
                    coroutineScope {
                        val watchdog = if (settingsProvider().turboModeEnabled) {
                            launch {
                                while (isActive) {
                                    delay(3000L)
                                    val idleMs = System.currentTimeMillis() - segment.lastProgressMs.get()
                                    if (idleMs > 8_000L && !segment.done.get()) {
                                        call.cancel()
                                        break
                                    }
                                }
                            }
                        } else null

                        try {
                            call.execute().use { response ->
                                if (response.code == 200) {
                                    // Server refused byte-range and sent entire file
                                    throw RangeNotHonoredException()
                                }
                                if (response.code != 206) {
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
                                        coroutineContext.ensureActive()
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
                    }

                    if (segment.currentByte.get() > segment.endByte.get()) {
                        segment.done.set(true)
                        dao.updateSegmentProgress(segment.id, segment.currentByte.get(), segment.endByte.get(), SegmentState.DONE)
                        return
                    } else {
                        throw IllegalStateException("Connection dropped early on segment #${segment.index}")
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (rn: RangeNotHonoredException) {
                    throw rn
                } catch (e: Throwable) {
                    if (attempt >= maxRetries) {
                        dao.updateSegmentProgress(segment.id, segment.currentByte.get(), segment.endByte.get(), SegmentState.ERROR)
                        throw e
                    }
                    attempt++
                    delay(800L * attempt)
                } finally {
                    unregisterCall(call)
                }
            }
        } finally {
            segment.active.set(false)
        }
    }

    suspend fun runSingleStreamDownload(
        task: DownloadTaskEntity,
        partFile: File,
        totalBytesAtomic: AtomicLong,
        downloadedAtomic: AtomicLong,
        bufferSizeBytes: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ) {
        val maxRetries = if (settingsProvider().autoRetry) 3 else 0
        var attempt = 0

        while (true) {
            coroutineContext.ensureActive()
            val existingLen = if (partFile.exists() && task.supportsRanges) partFile.length() else 0L
            val reqBuilder = requestBuilder(task.finalUrl, task.userAgent, task.referer, task.cookieHeader).get()
            if (existingLen > 0L) {
                reqBuilder.header("Range", "bytes=$existingLen-")
                if (task.etag.isNotBlank()) reqBuilder.header("If-Range", task.etag)
            }

            val call = okHttpClient.newCall(reqBuilder.build())
            registerCall(call)
            try {
                call.execute().use { response ->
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
                        if (append) raf.seek(existingLen) else raf.setLength(0L)
                        val input = body.byteStream()
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(rawBuf)
                            if (read <= 0) break
                            limiter.acquire(read)
                            raf.write(rawBuf, 0, read)
                            written += read
                            downloadedAtomic.set(written)
                            speedTracker.recordBytes(task.id, read.toLong())
                        }
                    }
                    return
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    dao.updateTaskProgress(task.id, downloadedAtomic.get(), 0L)
                }
                throw ce
            } catch (t: Throwable) {
                if (attempt >= maxRetries) throw t
                attempt++
                delay(800L * attempt)
            } finally {
                unregisterCall(call)
            }
        }
    }

    companion object {
        const val MIN_MULTI_SEGMENT_BYTES = 256L * 1024L
        private const val MIN_STEAL_SPLIT_BYTES = 128L * 1024L
    }
}
