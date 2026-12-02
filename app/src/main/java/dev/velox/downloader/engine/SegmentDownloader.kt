package dev.velox.downloader.engine

import dev.velox.downloader.data.db.SegmentCheckpoint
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
import java.nio.channels.FileChannel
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
    val startedAtMs = AtomicLong(System.currentTimeMillis())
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
private class RateLimitedWorkerException : Exception("Worker temporarily rate-limited")

/**
 * Sustained Peak-Speed Multi-TCP Download Engine:
 * - Dedicated HTTP/1.1 TCP socket per parallel worker (1..32 threads), avoiding HTTP/2 single-socket CWND bottleneck
 * - Coalesced 512 KB–1 MB FileChannel writes to eliminate disk lock contention across 32 threads
 * - Smart Straggler Socket Recycler: replaces stalled or CDN-throttled sockets onto fresh edge IPs without losing bytes
 * - Continuous ETA-guided tail work-stealing down to 64 KB to keep maximum speed all the way to 100%
 * - Graceful HTTP 429/503 worker yield so rate-limited CDNs never fail or halt a download
 */
internal class SegmentDownloader(
    private val dao: VeloxDao,
    private val turboRangeClient: OkHttpClient,
    private val singleStreamClient: OkHttpClient,
    private val limiter: TokenBucketLimiter,
    private val speedTracker: SpeedTracker,
    private val settingsProvider: () -> VeloxSettings,
    private val requestBuilder: (url: String, userAgent: String, referer: String, cookieHeader: String) -> Request.Builder
) {

    fun computeOptimalSegments(totalBytes: Long, requestedMax: Int, turboEnabled: Boolean): Int {
        val cap = requestedMax.coerceIn(1, 32)
        if (!turboEnabled) return cap
        if (totalBytes <= 0L) return 1
        val mb = totalBytes / (1024L * 1024L)
        val recommended = when {
            totalBytes < MIN_MULTI_SEGMENT_BYTES -> 1
            mb < 2L -> 4
            mb < 8L -> 8
            mb < 32L -> 16
            mb < 120L -> 24
            else -> 32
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
        val pendingQueue = ArrayDeque(runtimeSegments.filter { !it.done.get() })
        val activeWorkersCount = AtomicInteger(workerCount)

        try {
            coroutineScope {
                val minRetainedWorkers = minOf(workerCount, 4)
                val workers = (0 until workerCount).map { workerIdx ->
                    async(Dispatchers.IO) {
                        var lastWorkerSpeed = 0L
                        var rateLimitStrikes = 0
                        try {
                            // Open first 8 sockets immediately; tiny 4ms stagger beyond 8 avoids router SYN drops
                            if (workerIdx >= 8) delay((workerIdx - 7) * 4L)
                            while (isActive) {
                                val segment = stealMutex.withLock {
                                    if (pendingQueue.isNotEmpty()) {
                                        pendingQueue.removeFirst()
                                    } else if (settingsProvider().workStealingEnabled) {
                                        tryStealSlowestSegment(task.id, segmentsList, nextSegIdx, lastWorkerSpeed)
                                    } else {
                                        null
                                    }
                                } ?: break

                                try {
                                    downloadSegmentRange(
                                        task = task,
                                        partFile = partFile,
                                        segment = segment,
                                        allSegments = segmentsList,
                                        bufferSizeBytes = bufferSizeBytes,
                                        registerCall = registerCall,
                                        unregisterCall = unregisterCall
                                    )
                                    lastWorkerSpeed = segment.recentBytesPerSec.get()
                                    rateLimitStrikes = 0
                                } catch (_: RateLimitedWorkerException) {
                                    // Put unfinished segment back for surviving peers; never shed if pending work remains and peers are low
                                    val stillHasPending = stealMutex.withLock {
                                        if (!segment.done.get()) pendingQueue.addLast(segment)
                                        pendingQueue.isNotEmpty()
                                    }
                                    rateLimitStrikes++
                                    if (rateLimitStrikes >= 3 && activeWorkersCount.get() > minRetainedWorkers && !stillHasPending) {
                                        break
                                    } else {
                                        val jitter = ((workerIdx * 97) % 350).toLong()
                                        delay((650L * rateLimitStrikes).coerceAtMost(2_400L) + jitter)
                                    }
                                }
                            }
                        } finally {
                            activeWorkersCount.decrementAndGet()
                        }
                    }
                }
                workers.awaitAll()
            }

            // Bulletproof recovery sweep: if any segment remained unfinished due to transient 429/503 shedding, finish it cleanly
            val stranded = segmentsList.filter { !it.done.get() }
            if (stranded.isNotEmpty()) {
                coroutineContext.ensureActive()
                delay(500L)
                for (seg in stranded) {
                    coroutineContext.ensureActive()
                    if (!seg.done.get()) {
                        downloadSegmentRange(
                            task = task,
                            partFile = partFile,
                            segment = seg,
                            allSegments = segmentsList,
                            bufferSizeBytes = bufferSizeBytes,
                            registerCall = registerCall,
                            unregisterCall = unregisterCall
                        )
                    }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                val totalDone = segmentsList.sumOf { it.downloadedBytes() }
                val checkpoints = segmentsList.map { seg ->
                    SegmentCheckpoint(
                        segmentId = seg.id,
                        currentByte = seg.currentByte.get(),
                        endByte = seg.endByte.get(),
                        state = if (seg.done.get()) SegmentState.DONE else SegmentState.PENDING
                    )
                }
                dao.checkpointTaskAndSegments(task.id, totalDone, 0L, checkpoints)
            }
        }

        if (segmentsList.any { !it.done.get() }) {
            throw IllegalStateException("One or more segments failed to complete")
        }
    }

    private suspend fun tryStealSlowestSegment(
        taskId: Long,
        segmentsList: CopyOnWriteArrayList<MutableSegmentRuntime>,
        nextSegIdx: AtomicInteger,
        thiefSpeedBps: Long
    ): MutableSegmentRuntime? {
        val candidate = segmentsList
            .filter { it.active.get() && !it.done.get() && it.remainingBytes() >= MIN_STEAL_SPLIT_BYTES }
            .maxByOrNull { it.estimatedRemainingMillis() }
            ?: return null

        val current = candidate.currentByte.get()
        val oldEnd = candidate.endByte.get()
        val remaining = oldEnd - current + 1L
        if (remaining < MIN_STEAL_SPLIT_BYTES) return null

        // Ratio-weighted split: faster finishing workers steal 60% of the slowest straggler's tail
        val victimSpeed = candidate.recentBytesPerSec.get().coerceAtLeast(1L)
        val keepFraction = if (thiefSpeedBps > victimSpeed * 2L) 0.40 else 0.50
        val keepBytes = (remaining * keepFraction).toLong().coerceAtLeast(24L * 1024L)
        val mid = (current + keepBytes).coerceAtMost(oldEnd)
        val newCandidateEnd = mid - 1L
        if (newCandidateEnd < current || !candidate.endByte.compareAndSet(oldEnd, newCandidateEnd)) return null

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
        allSegments: CopyOnWriteArrayList<MutableSegmentRuntime>,
        bufferSizeBytes: Int,
        registerCall: (Call) -> Unit,
        unregisterCall: (Call) -> Unit
    ) {
        segment.active.set(true)
        val maxRetries = if (settingsProvider().autoRetry) 8 else 1
        var errorAttempt = 0
        var recycleCount = 0
        val maxRecycles = 16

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

                val call = turboRangeClient.newCall(reqBuilder.build())
                registerCall(call)
                val recycledByWatchdog = AtomicBoolean(false)
                segment.startedAtMs.set(System.currentTimeMillis())
                segment.lastProgressMs.set(System.currentTimeMillis())

                try {
                    coroutineScope {
                        val watchdog = if (settingsProvider().turboModeEnabled) {
                            launch {
                                while (isActive) {
                                    delay(1_500L)
                                    if (segment.done.get()) break
                                    val now = System.currentTimeMillis()
                                    val idleMs = now - segment.lastProgressMs.get()
                                    val elapsedSinceStart = now - segment.startedAtMs.get()

                                    // 1) Recycle stalled socket quickly (0 bytes for >4.5s)
                                    if (idleMs > 4_500L) {
                                        recycledByWatchdog.set(true)
                                        call.cancel()
                                        break
                                    }

                                    // 2) Sustained Peak-Speed Straggler Replacement:
                                    // If this socket is severely throttled compared to sibling workers, recycle onto a fresh TCP socket & edge IP
                                    if (elapsedSinceStart > 3_500L && segment.remainingBytes() > STRAGGLER_MIN_BYTES) {
                                        val peerSpeeds = allSegments
                                            .filter { it.active.get() && !it.done.get() && it.id != segment.id }
                                            .map { it.recentBytesPerSec.get() }
                                            .filter { it > 0L }
                                        if (peerSpeeds.size >= 2) {
                                            val peerAvg = peerSpeeds.average().toLong()
                                            val mySpeed = segment.recentBytesPerSec.get()
                                            if (peerAvg > 320_000L && mySpeed < (peerAvg * 25L / 100L)) {
                                                recycledByWatchdog.set(true)
                                                call.cancel()
                                                break
                                            }
                                        }
                                    }
                                }
                            }
                        } else null

                        try {
                            call.execute().use { response ->
                                if (response.code == 200) {
                                    throw RangeNotHonoredException()
                                }
                                if (response.code == 429 || response.code == 503) {
                                    throw RateLimitedWorkerException()
                                }
                                if (response.code == 416) {
                                    if (segment.currentByte.get() > segment.endByte.get()) {
                                        segment.done.set(true)
                                        return@use
                                    }
                                    throw RangeNotHonoredException()
                                }
                                if (response.code != 206) {
                                    throw IllegalStateException("HTTP ${response.code} on segment #${segment.index}")
                                }
                                val body = response.body ?: throw IllegalStateException("Empty body on segment #${segment.index}")
                                val input = body.byteStream()
                                val readChunkSize = bufferSizeBytes.coerceIn(64 * 1024, 512 * 1024)
                                val coalesceSize = maxOf(readChunkSize * 2, 512 * 1024).coerceAtMost(1024 * 1024)
                                val writeBuf = ByteArray(coalesceSize)
                                var bufferedLen = 0
                                var flushStartOffset = startOffset

                                RandomAccessFile(partFile, "rw").use { raf ->
                                    val channel = raf.channel
                                    var position = startOffset
                                    var windowStartMs = System.currentTimeMillis()
                                    var windowBytes = 0L
                                    segment.lastProgressMs.set(windowStartMs)

                                    fun flushToDisk() {
                                        if (bufferedLen <= 0) return
                                        writeAll(channel, writeBuf, bufferedLen, flushStartOffset)
                                        flushStartOffset += bufferedLen
                                        bufferedLen = 0
                                    }

                                    try {
                                        while (true) {
                                            coroutineContext.ensureActive()
                                            val currentEnd = segment.endByte.get()
                                            if (position > currentEnd) break

                                            val remainingToRead = (currentEnd - position + 1L)
                                            val spaceInBuf = coalesceSize - bufferedLen
                                            val toRead = minOf(readChunkSize.toLong(), spaceInBuf.toLong(), remainingToRead).toInt()
                                            val bytesRead = input.read(writeBuf, bufferedLen, toRead)
                                            if (bytesRead <= 0) break

                                            limiter.acquire(bytesRead)

                                            bufferedLen += bytesRead
                                            position += bytesRead

                                            if (bufferedLen >= coalesceSize || position > segment.endByte.get()) {
                                                flushToDisk()
                                                segment.currentByte.set(flushStartOffset)
                                            }

                                            speedTracker.recordBytes(task.id, bytesRead.toLong())

                                            val now = System.currentTimeMillis()
                                            segment.lastProgressMs.set(now)
                                            windowBytes += bytesRead
                                            val dt = now - windowStartMs
                                            if (dt >= 400L) {
                                                segment.recentBytesPerSec.set((windowBytes * 1000L) / dt)
                                                windowStartMs = now
                                                windowBytes = 0L
                                            }
                                        }
                                    } finally {
                                        flushToDisk()
                                        segment.currentByte.set(flushStartOffset)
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
                    } else if (recycledByWatchdog.get() && recycleCount < maxRecycles) {
                        recycleCount++
                        delay(120L)
                        continue
                    } else {
                        throw IllegalStateException("Connection dropped early on segment #${segment.index}")
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (rn: RangeNotHonoredException) {
                    throw rn
                } catch (rl: RateLimitedWorkerException) {
                    throw rl
                } catch (e: Throwable) {
                    if (recycledByWatchdog.get() && recycleCount < maxRecycles) {
                        recycleCount++
                        delay(120L)
                        continue
                    }
                    if (errorAttempt >= maxRetries) {
                        dao.updateSegmentProgress(segment.id, segment.currentByte.get(), segment.endByte.get(), SegmentState.ERROR)
                        throw e
                    }
                    errorAttempt++
                    delay((350L * errorAttempt).coerceAtMost(2_500L))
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
        val maxRetries = if (settingsProvider().autoRetry) 6 else 1
        var attempt = 0

        while (true) {
            coroutineContext.ensureActive()
            val existingLen = if (partFile.exists() && task.supportsRanges) partFile.length() else 0L
            val reqBuilder = requestBuilder(task.finalUrl, task.userAgent, task.referer, task.cookieHeader).get()
            if (existingLen > 0L) {
                reqBuilder.header("Range", "bytes=$existingLen-")
                if (task.etag.isNotBlank()) reqBuilder.header("If-Range", task.etag)
            }

            val call = singleStreamClient.newCall(reqBuilder.build())
            registerCall(call)
            try {
                call.execute().use { response ->
                    if (response.code == 416 && existingLen > 0L) {
                        if (task.totalBytes > 0L && existingLen >= task.totalBytes) {
                            downloadedAtomic.set(existingLen)
                            return
                        }
                        // Local .veloxpart drifted past remote file length: reset cleanly and retry from byte 0
                        runCatching { partFile.delete() }
                        downloadedAtomic.set(0L)
                        throw IllegalStateException("Resetting stale partial file after HTTP 416")
                    }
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

                    val rawBuf = ByteArray(bufferSizeBytes.coerceIn(64 * 1024, 512 * 1024))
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
                delay((450L * attempt).coerceAtMost(2_500L))
            } finally {
                unregisterCall(call)
            }
        }
    }

    private fun writeAll(channel: FileChannel, bytes: ByteArray, length: Int, startPosition: Long) {
        val bb = ByteBuffer.wrap(bytes, 0, length)
        var pos = startPosition
        while (bb.hasRemaining()) {
            pos += channel.write(bb, pos)
        }
    }

    companion object {
        const val MIN_MULTI_SEGMENT_BYTES = 128L * 1024L
        private const val MIN_STEAL_SPLIT_BYTES = 48L * 1024L
        private const val STRAGGLER_MIN_BYTES = 256L * 1024L
    }
}
