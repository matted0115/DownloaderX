package dev.velox.downloader.engine

import dev.velox.downloader.data.db.SegmentCheckpoint
import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.DownloadSegmentEntity
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.SegmentState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Mutable in-memory segment cursor with lock-free CAS splitting for continuous work-stealing
 * and accurate sustained throughput tracking for straggler recycling.
 */
class ActiveSegmentRuntime(
    val dbId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    initialEndByte: Long,
    initialCurrentByte: Long
) {
    val endByte = AtomicLong(initialEndByte)
    val currentByte = AtomicLong(initialCurrentByte)
    val active = AtomicBoolean(false)
    val sustainedBytesPerSec = AtomicLong(0L)
    val startedAtMs = AtomicLong(0L)
    val activeCall = java.util.concurrent.atomic.AtomicReference<Call?>(null)

    fun remainingBytes(): Long = (endByte.get() - currentByte.get() + 1L).coerceAtLeast(0L)

    fun isFinished(): Boolean = currentByte.get() > endByte.get()

    fun toSnapshot(): LiveSegmentSnapshot = LiveSegmentSnapshot(
        segmentId = dbId,
        segmentIndex = segmentIndex,
        startByte = startByte,
        endByte = endByte.get(),
        currentByte = currentByte.get(),
        active = active.get()
    )
}

/**
 * Velox Hyper-Speed Multi-TCP Segment Downloader (v5):
 * - Dedicated independent HTTP/1.1 TCP sockets per worker in Turbo mode to bypass HTTP/2 single-socket ceilings
 * - Zero-stall continuous tail work-stealing (immediately cancels truncated victim sockets so keep-alive never stalls)
 * - AIMD adaptive concurrency control with Retry-After parsing on HTTP 429 / 503
 * - Accurate sustained-throughput straggler watchdog with CDN edge rotation
 * - If-Range / ETag resume validation so modified remote files never corrupt local partial bytes
 * - Coalesced 512 KB–1 MB FileChannel positional writes for minimal Android 15 UFS I/O overhead
 */
class SegmentDownloader(
    private val standardClient: OkHttpClient,
    private val turboClient: OkHttpClient,
    private val dao: VeloxDao,
    private val limiter: TokenBucketLimiter,
    private val dnsCache: FastDnsCache
) {

    private class RateLimitedWorkerException(val retryAfterMs: Long) : IOException("HTTP rate limit / 503")
    private class RangeRejectedException : IOException("Server returned HTTP 200 instead of 206")
    private class StalledSocketException : IOException("Straggler socket recycled for faster CDN edge")

    suspend fun downloadSegmented(
        task: DownloadTaskEntity,
        partFile: File,
        totalBytes: Long,
        segmentCount: Int,
        turboMode: Boolean,
        workStealingEnabled: Boolean,
        bufferSizeKb: Int,
        autoRetryEnabled: Boolean,
        activeCalls: MutableSet<Call>,
        activeUrlProvider: () -> String = { task.finalUrl },
        onRuntimeSegmentsReady: (List<ActiveSegmentRuntime>) -> Unit,
        onBytesDelta: (Long) -> Unit,
        onCheckpoint: suspend (downloadedBytes: Long, snapshots: List<SegmentCheckpoint>) -> Unit
    ): Long {
        val effectiveWorkers = computeOptimalWorkerCount(totalBytes, segmentCount)
        val client = if (turboMode) turboClient else standardClient
        val readBufSize = (bufferSizeKb.coerceIn(64, 1024) * 1024)
        val flushThreshold = (readBufSize * 2).coerceIn(256 * 1024, 2 * 1024 * 1024)
        val maxRetries = if (autoRetryEnabled) 8 else 2

        val initialSegments = loadOrCreateSegments(task.id, partFile, totalBytes, effectiveWorkers)
        preAllocatePartFile(partFile, totalBytes)

        val runtimeSegments = CopyOnWriteArrayList(
            initialSegments.map {
                ActiveSegmentRuntime(
                    dbId = it.id,
                    segmentIndex = it.segmentIndex,
                    startByte = it.startByte,
                    initialEndByte = it.endByte,
                    initialCurrentByte = it.currentByte
                )
            }
        )
        onRuntimeSegmentsReady(runtimeSegments)

        val pendingQueue = ConcurrentLinkedQueue<ActiveSegmentRuntime>()
        runtimeSegments.filter { !it.isFinished() }.forEach { pendingQueue.add(it) }

        val nextSegmentIndex = AtomicInteger(runtimeSegments.size)
        val lastCheckpointMs = AtomicLong(System.currentTimeMillis())
        val fallbackToSingle = AtomicBoolean(false)
        val aimd = AimdConcurrencyController(effectiveWorkers)
        val activeWorkerCount = AtomicInteger(0)

        val workerRuntimes = ConcurrentHashMap<Int, ActiveSegmentRuntime>()

        suspend fun maybeCheckpoint(force: Boolean = false) {
            val now = System.currentTimeMillis()
            val prev = lastCheckpointMs.get()
            if (!force && now - prev < CHECKPOINT_INTERVAL_MS) return
            if (!force && !lastCheckpointMs.compareAndSet(prev, now)) return
            if (force) lastCheckpointMs.set(now)

            val checkpoints = runtimeSegments.map { seg ->
                val cur = seg.currentByte.get()
                val end = seg.endByte.get()
                SegmentCheckpoint(
                    segmentId = seg.dbId,
                    currentByte = cur,
                    endByte = end,
                    state = if (cur > end) SegmentState.DONE else if (seg.active.get()) SegmentState.ACTIVE else SegmentState.PENDING
                )
            }
            val totalDownloaded = runtimeSegments.sumOf { (it.currentByte.get() - it.startByte).coerceAtLeast(0L) }
            onCheckpoint(totalDownloaded, checkpoints)
        }

        suspend fun stealWorkIfAvailable(): ActiveSegmentRuntime? {
            if (!workStealingEnabled) return null
            val minSplitRemainder = if (turboMode) MIN_STEAL_REMAINDER_TURBO else MIN_STEAL_REMAINDER_STD

            val candidate = runtimeSegments
                .filter { !it.isFinished() && it.remainingBytes() >= minSplitRemainder * 2L }
                .maxByOrNull { it.remainingBytes() }
                ?: return null

            val oldEnd = candidate.endByte.get()
            val cur = candidate.currentByte.get()
            val rem = oldEnd - cur + 1L
            if (rem < minSplitRemainder * 2L) return null

            val stealStart = cur + (rem / 2L)
            val newCandidateEnd = stealStart - 1L
            if (newCandidateEnd < cur || stealStart > oldEnd) return null

            if (!candidate.endByte.compareAndSet(oldEnd, newCandidateEnd)) return null

            // Atomically shrink victim's endByte and insert the stolen tail slice in Room
            val idx = nextSegmentIndex.getAndIncrement()
            val entity = DownloadSegmentEntity(
                taskId = task.id,
                segmentIndex = idx,
                startByte = stealStart,
                endByte = oldEnd,
                currentByte = stealStart,
                state = SegmentState.ACTIVE
            )
            val victimCur = candidate.currentByte.get()
            val victimState = if (victimCur > newCandidateEnd) {
                SegmentState.DONE
            } else if (candidate.active.get()) {
                SegmentState.ACTIVE
            } else {
                SegmentState.PENDING
            }
            val newId = dao.persistWorkSteal(
                victimId = candidate.dbId,
                victimCurrentByte = victimCur,
                victimNewEndByte = newCandidateEnd,
                victimState = victimState,
                stolenSegment = entity
            )
            val stolen = ActiveSegmentRuntime(
                dbId = newId,
                segmentIndex = idx,
                startByte = stealStart,
                initialEndByte = oldEnd,
                initialCurrentByte = stealStart
            )
            runtimeSegments.add(stolen)
            return stolen
        }

        coroutineScope {
            val workerJobs = (0 until effectiveWorkers).map { workerId ->
                async(Dispatchers.IO) {
                    // Micro-stagger only for large worker counts to avoid SYN burst drops on strict servers
                    if (workerId > 0 && effectiveWorkers > 8) {
                        delay((workerId * 18L).coerceAtMost(220L))
                    }
                    val readBuf = ByteArray(readBufSize)
                    val writeBuf = ByteArray(flushThreshold)

                    while (true) {
                        coroutineContext.ensureActive()
                        if (fallbackToSingle.get()) break

                        // Respect AIMD concurrency ceiling when host rate-limits us
                        if (workerId >= aimd.effectiveLimit()) {
                            if (pendingQueue.isEmpty() && runtimeSegments.all { it.isFinished() }) break
                            delay(350L)
                            continue
                        }

                        val segment = pendingQueue.poll() ?: stealWorkIfAvailable() ?: break
                        if (segment.isFinished()) continue

                        workerRuntimes[workerId] = segment
                        activeWorkerCount.incrementAndGet()
                        try {
                            downloadSegmentRange(
                                task = task,
                                activeUrlProvider = activeUrlProvider,
                                client = client,
                                partFile = partFile,
                                segment = segment,
                                readBuf = readBuf,
                                writeBuf = writeBuf,
                                maxRetries = maxRetries,
                                turboMode = turboMode,
                                activeCalls = activeCalls,
                                allRuntimes = runtimeSegments,
                                aimd = aimd,
                                onBytesDelta = { delta ->
                                    aimd.onHealthyBytes(delta)
                                    onBytesDelta(delta)
                                },
                                onCheckpointCheck = { maybeCheckpoint(false) }
                            )
                        } catch (_: RangeRejectedException) {
                            fallbackToSingle.set(true)
                            break
                        } catch (rl: RateLimitedWorkerException) {
                            aimd.onRateLimited()
                            if (!segment.isFinished()) {
                                pendingQueue.add(segment)
                            }
                            delay(rl.retryAfterMs.coerceIn(750L, 12_000L))
                        } finally {
                            workerRuntimes.remove(workerId)
                            activeWorkerCount.decrementAndGet()
                            segment.active.set(false)
                            segment.activeCall.set(null)
                            segment.sustainedBytesPerSec.set(0L)
                        }
                    }
                }
            }
            workerJobs.awaitAll()
        }

        if (fallbackToSingle.get()) {
            dao.deleteSegmentsForTask(task.id)
            // Must clear pre-allocated part file before single-stream fallback so it doesn't send Range: bytes=totalBytes- (HTTP 416)
            if (partFile.exists()) {
                partFile.delete()
            }
            return downloadSingleStream(
                task = task,
                partFile = partFile,
                knownTotalBytes = totalBytes,
                bufferSizeKb = bufferSizeKb,
                autoRetryEnabled = autoRetryEnabled,
                activeCalls = activeCalls,
                activeUrlProvider = activeUrlProvider,
                onBytesDelta = onBytesDelta,
                onProgressCommit = { downloaded ->
                    onCheckpoint(downloaded, emptyList())
                }
            )
        }

        // Sequential recovery sweep for any unfinished ranges (handles 429/503 gracefully without throwing uncaught)
        val unfinished = runtimeSegments.filter { !it.isFinished() }
        if (unfinished.isNotEmpty()) {
            val readBuf = ByteArray(readBufSize)
            val writeBuf = ByteArray(flushThreshold)
            for (seg in unfinished) {
                var rateRetries = 0
                while (!seg.isFinished()) {
                    coroutineContext.ensureActive()
                    try {
                        downloadSegmentRange(
                            task = task,
                            activeUrlProvider = activeUrlProvider,
                            client = standardClient,
                            partFile = partFile,
                            segment = seg,
                            readBuf = readBuf,
                            writeBuf = writeBuf,
                            maxRetries = maxRetries + 2,
                            turboMode = false,
                            activeCalls = activeCalls,
                            allRuntimes = runtimeSegments,
                            aimd = aimd,
                            onBytesDelta = onBytesDelta,
                            onCheckpointCheck = { maybeCheckpoint(false) }
                        )
                    } catch (rl: RateLimitedWorkerException) {
                        rateRetries++
                        if (rateRetries > 6) throw IOException("Server rate-limited download after retries")
                        delay(rl.retryAfterMs.coerceIn(1_000L, 15_000L))
                    } finally {
                        seg.active.set(false)
                        seg.activeCall.set(null)
                    }
                }
            }
        }

        maybeCheckpoint(force = true)

        val missing = runtimeSegments.firstOrNull { !it.isFinished() }
        if (missing != null) {
            throw IOException("Incomplete segment #${missing.segmentIndex + 1} (${missing.remainingBytes()} bytes remaining)")
        }

        return totalBytes
    }

    private suspend fun downloadSegmentRange(
        task: DownloadTaskEntity,
        activeUrlProvider: () -> String,
        client: OkHttpClient,
        partFile: File,
        segment: ActiveSegmentRuntime,
        readBuf: ByteArray,
        writeBuf: ByteArray,
        maxRetries: Int,
        turboMode: Boolean,
        activeCalls: MutableSet<Call>,
        allRuntimes: List<ActiveSegmentRuntime>,
        aimd: AimdConcurrencyController,
        onBytesDelta: (Long) -> Unit,
        onCheckpointCheck: suspend () -> Unit
    ) {
        var attempt = 0
        var lastError: Throwable? = null
        var stalledRecycles = 0

        while (attempt <= maxRetries) {
            coroutineContext.ensureActive()
            val startPos = segment.currentByte.get()
            val targetEnd = segment.endByte.get()
            if (startPos > targetEnd) return

            val currentUrl = activeUrlProvider().ifBlank { task.finalUrl }
            val isPrimaryMirror = currentUrl == task.finalUrl
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Range", "bytes=$startPos-$targetEnd")
                .header("User-Agent", task.userAgent)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .header("Connection", "keep-alive")
            if (isPrimaryMirror && task.etag.isNotBlank()) {
                reqBuilder.header("If-Range", task.etag)
            }
            if (task.referer.isNotBlank()) {
                reqBuilder.header("Referer", task.referer)
            }
            if (task.cookieHeader.isNotBlank()) {
                reqBuilder.header("Cookie", task.cookieHeader)
            }

            val call = client.newCall(reqBuilder.build())
            activeCalls.add(call)
            segment.activeCall.set(call)
            segment.active.set(true)
            val socketStartedAtMs = System.currentTimeMillis()
            segment.startedAtMs.set(socketStartedAtMs)
            segment.sustainedBytesPerSec.set(0L)

            try {
                call.execute().use { resp ->
                    when {
                        resp.code == 429 || resp.code == 503 -> {
                            val retryMs = parseRetryAfterMs(resp.header("Retry-After"), attempt)
                            call.cancel()
                            throw RateLimitedWorkerException(retryMs)
                        }
                        resp.code == 200 -> {
                            // Server ignored Range or ETag changed (If-Range triggered full 200)
                            call.cancel()
                            throw RangeRejectedException()
                        }
                        resp.code == 416 -> {
                            if (segment.currentByte.get() > segment.endByte.get()) return
                            throw IOException("HTTP 416 Range Not Satisfiable")
                        }
                        resp.code != 206 -> {
                            throw IOException("HTTP ${resp.code} ${resp.message}")
                        }
                    }

                    val body = resp.body ?: throw IOException("Empty HTTP response body")
                    val input = body.byteStream()

                    RandomAccessFile(partFile, "rw").use { raf ->
                        val channel = raf.channel
                        var position = startPos
                        var writePos = startPos
                        var writeOffset = 0
                        var socketBytesRead = 0L
                        var lastWatchdogCheckMs = socketStartedAtMs
                        var lowSpeedStrikes = 0
                        var truncatedByWorkSteal = false
                        var recycledByWatchdog = false

                        fun flushToDisk() {
                            if (writeOffset <= 0) return
                            val allowedEnd = segment.endByte.get()
                            val clampedLen = minOf(
                                writeOffset.toLong(),
                                (allowedEnd - writePos + 1L).coerceAtLeast(0L)
                            ).toInt()
                            if (clampedLen > 0) {
                                val bb = ByteBuffer.wrap(writeBuf, 0, clampedLen)
                                var filePos = writePos
                                while (bb.hasRemaining()) {
                                    val written = channel.write(bb, filePos)
                                    if (written <= 0) break
                                    filePos += written
                                }
                                writePos += clampedLen
                                segment.currentByte.set(writePos)
                            }
                            writeOffset = 0
                        }

                        try {
                            while (true) {
                                coroutineContext.ensureActive()
                                val currentEnd = segment.endByte.get()
                                if (position > currentEnd) {
                                    truncatedByWorkSteal = true
                                    break
                                }

                                val maxToRead = minOf(
                                    readBuf.size.toLong(),
                                    (currentEnd - position + 1L).coerceAtLeast(0L)
                                ).toInt()
                                if (maxToRead <= 0) {
                                    truncatedByWorkSteal = true
                                    break
                                }

                                val rawRead = input.read(readBuf, 0, maxToRead)
                                if (rawRead <= 0) break

                                // Re-check endByte AFTER blocking socket read so concurrent work-stealing never double-counts bytes
                                val liveEnd = segment.endByte.get()
                                val allowed = (liveEnd - position + 1L).coerceAtLeast(0L)
                                val read = minOf(rawRead.toLong(), allowed).toInt()
                                if (read <= 0) {
                                    truncatedByWorkSteal = true
                                    break
                                }

                                limiter.acquire(read)

                                var srcOff = 0
                                while (srcOff < read) {
                                    val space = writeBuf.size - writeOffset
                                    val copyLen = minOf(read - srcOff, space)
                                    System.arraycopy(readBuf, srcOff, writeBuf, writeOffset, copyLen)
                                    writeOffset += copyLen
                                    srcOff += copyLen
                                    if (writeOffset >= writeBuf.size) {
                                        flushToDisk()
                                    }
                                }

                                position += read
                                socketBytesRead += read
                                onBytesDelta(read.toLong())
                                onCheckpointCheck()

                                if (read < rawRead) {
                                    truncatedByWorkSteal = true
                                    break
                                }

                                val now = System.currentTimeMillis()
                                val elapsedSinceStartMs = (now - socketStartedAtMs).coerceAtLeast(1L)
                                if (elapsedSinceStartMs >= 800L) {
                                    val mySustainedSpeed = (socketBytesRead * 1000L) / elapsedSinceStartMs
                                    segment.sustainedBytesPerSec.set(mySustainedSpeed)

                                    // Straggler watchdog after 5s warm-up (checks every 1.2s)
                                    if (turboMode &&
                                        stalledRecycles < 3 &&
                                        elapsedSinceStartMs >= 5_000L &&
                                        now - lastWatchdogCheckMs >= 1_200L &&
                                        segment.remainingBytes() > 512L * 1024L
                                    ) {
                                        lastWatchdogCheckMs = now
                                        val peerSpeeds = allRuntimes
                                            .filter { it !== segment && it.active.get() && it.sustainedBytesPerSec.get() > 256_000L }
                                            .map { it.sustainedBytesPerSec.get() }
                                        if (peerSpeeds.size >= 2) {
                                            val peerAvg = peerSpeeds.average().toLong()
                                            if (mySustainedSpeed < (peerAvg / 5L) && mySustainedSpeed < 160_000L) {
                                                lowSpeedStrikes++
                                                if (lowSpeedStrikes >= 3) {
                                                    recycledByWatchdog = true
                                                    break
                                                }
                                            } else {
                                                lowSpeedStrikes = 0
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            flushToDisk()
                            // Immediately abort socket when work-stealing truncated our tail or watchdog recycled us
                            // so OkHttp never stalls draining unread tail bytes on keep-alive!
                            if (truncatedByWorkSteal || recycledByWatchdog) {
                                runCatching { call.cancel() }
                            }
                        }

                        if (recycledByWatchdog) {
                            stalledRecycles++
                            runCatching {
                                val host = java.net.URI(currentUrl).host.orEmpty()
                                if (host.isNotBlank()) dnsCache.reportFailedHost(host)
                            }
                            throw StalledSocketException()
                        }
                    }

                    if (segment.currentByte.get() > segment.endByte.get()) {
                        return
                    }
                }
            } catch (ce: CancellationException) {
                runCatching { call.cancel() }
                throw ce
            } catch (rr: RangeRejectedException) {
                throw rr
            } catch (rl: RateLimitedWorkerException) {
                throw rl
            } catch (_: StalledSocketException) {
                // Immediate reconnect to fresh CDN edge without burning normal retry budget
                delay(120L)
                continue
            } catch (t: Throwable) {
                lastError = t
                attempt++
                if (attempt > maxRetries) break
                val backoff = (350L * (1L shl (attempt - 1).coerceAtMost(4))).coerceAtMost(6_000L)
                delay(backoff)
            } finally {
                activeCalls.remove(call)
                segment.activeCall.compareAndSet(call, null)
                segment.active.set(false)
            }
        }

        if (!segment.isFinished()) {
            throw lastError ?: IOException("Segment #${segment.segmentIndex + 1} failed after $maxRetries retries")
        }
    }

    suspend fun downloadSingleStream(
        task: DownloadTaskEntity,
        partFile: File,
        knownTotalBytes: Long,
        bufferSizeKb: Int,
        autoRetryEnabled: Boolean,
        activeCalls: MutableSet<Call>,
        activeUrlProvider: () -> String = { task.finalUrl },
        onBytesDelta: (Long) -> Unit,
        onProgressCommit: suspend (Long) -> Unit
    ): Long {
        val maxRetries = if (autoRetryEnabled) 6 else 1
        var attempt = 0
        var lastError: Throwable? = null
        val buf = ByteArray((bufferSizeKb.coerceIn(64, 1024)) * 1024)
        var lastCommitMs = System.currentTimeMillis()

        while (attempt <= maxRetries) {
            coroutineContext.ensureActive()
            val existingSize = if (partFile.exists()) partFile.length() else 0L
            val resumeOffset = if (task.supportsRanges && existingSize > 0L && (knownTotalBytes <= 0L || existingSize < knownTotalBytes)) {
                existingSize
            } else {
                0L
            }

            val currentUrl = activeUrlProvider().ifBlank { task.finalUrl }
            val isPrimaryMirror = currentUrl == task.finalUrl
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("User-Agent", task.userAgent)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
            if (resumeOffset > 0L) {
                reqBuilder.header("Range", "bytes=$resumeOffset-")
                if (isPrimaryMirror && task.etag.isNotBlank()) reqBuilder.header("If-Range", task.etag)
            }
            if (task.referer.isNotBlank()) reqBuilder.header("Referer", task.referer)
            if (task.cookieHeader.isNotBlank()) reqBuilder.header("Cookie", task.cookieHeader)

            val call = standardClient.newCall(reqBuilder.build())
            activeCalls.add(call)
            try {
                call.execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        val waitMs = parseRetryAfterMs(resp.header("Retry-After"), attempt)
                        call.cancel()
                        attempt++
                        if (attempt > maxRetries) throw IOException("Server rate-limited (HTTP ${resp.code})")
                        delay(waitMs)
                        continue
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IOException("HTTP ${resp.code} ${resp.message}")
                    }
                    val appendMode = resp.code == 206 && resumeOffset > 0L
                    var written = if (appendMode) resumeOffset else 0L
                    val body = resp.body ?: throw IOException("Empty response body")
                    val input = body.byteStream()

                    partFile.parentFile?.mkdirs()
                    FileOutputStream(partFile, appendMode).use { out ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            limiter.acquire(read)
                            out.write(buf, 0, read)
                            written += read
                            onBytesDelta(read.toLong())

                            val now = System.currentTimeMillis()
                            if (now - lastCommitMs >= CHECKPOINT_INTERVAL_MS) {
                                lastCommitMs = now
                                onProgressCommit(written)
                            }
                        }
                        out.flush()
                    }
                    onProgressCommit(written)
                    if (knownTotalBytes > 0L && written < knownTotalBytes) {
                        throw IOException("Connection closed early ($written / $knownTotalBytes bytes)")
                    }
                    return written
                }
            } catch (ce: CancellationException) {
                runCatching { call.cancel() }
                throw ce
            } catch (t: Throwable) {
                lastError = t
                attempt++
                if (attempt > maxRetries) break
                delay((600L * attempt).coerceAtMost(5_000L))
            } finally {
                activeCalls.remove(call)
            }
        }
        throw lastError ?: IOException("Single-stream download failed")
    }

    private fun parseRetryAfterMs(header: String?, attempt: Int): Long {
        if (!header.isNullOrBlank()) {
            val seconds = header.trim().toLongOrNull()
            if (seconds != null && seconds > 0L) {
                return (seconds * 1000L).coerceIn(1_000L, 15_000L)
            }
        }
        return (1_200L * (attempt + 1)).coerceIn(1_000L, 10_000L)
    }

    private suspend fun loadOrCreateSegments(
        taskId: Long,
        partFile: File,
        totalBytes: Long,
        segmentCount: Int
    ): List<DownloadSegmentEntity> {
        val existing = dao.getSegmentsForTask(taskId)
        val partFileValid = partFile.exists() && partFile.length() == totalBytes
        if (existing.isNotEmpty() && partFileValid) {
            val maxEnd = existing.maxOf { it.endByte }
            if (maxEnd == totalBytes - 1L) return existing
        }
        if (existing.isNotEmpty()) {
            dao.deleteSegmentsForTask(taskId)
        }

        val count = segmentCount.coerceIn(1, 32)
        val chunkSize = totalBytes / count
        val created = ArrayList<DownloadSegmentEntity>(count)
        for (i in 0 until count) {
            val start = i * chunkSize
            val end = if (i == count - 1) totalBytes - 1L else ((i + 1) * chunkSize) - 1L
            created.add(
                DownloadSegmentEntity(
                    taskId = taskId,
                    segmentIndex = i,
                    startByte = start,
                    endByte = end,
                    currentByte = start,
                    state = SegmentState.PENDING
                )
            )
        }
        dao.insertSegments(created)
        return dao.getSegmentsForTask(taskId)
    }

    private fun preAllocatePartFile(partFile: File, totalBytes: Long) {
        partFile.parentFile?.mkdirs()
        if (partFile.exists() && partFile.length() == totalBytes) return
        RandomAccessFile(partFile, "rw").use { raf ->
            if (raf.length() != totalBytes) {
                raf.setLength(totalBytes)
            }
        }
    }

    companion object {
        private const val CHECKPOINT_INTERVAL_MS = 3_500L
        private const val MIN_STEAL_REMAINDER_TURBO = 64L * 1024L
        private const val MIN_STEAL_REMAINDER_STD = 128L * 1024L

        fun computeOptimalWorkerCount(totalBytes: Long, requested: Int): Int {
            val clamped = requested.coerceIn(1, 32)
            return when {
                totalBytes <= 0L -> 1
                totalBytes < 256L * 1024L -> 1
                totalBytes < 1L * 1024L * 1024L -> clamped.coerceAtMost(4)
                totalBytes < 4L * 1024L * 1024L -> clamped.coerceAtMost(8)
                totalBytes < 20L * 1024L * 1024L -> clamped.coerceAtMost(16)
                else -> clamped
            }
        }
    }
}
