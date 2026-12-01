package dev.velox.downloader.engine

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

/**
 * High-speed in-memory DNS cache with IPv4-preferred healthy CDN edge rotation across parallel TCP workers.
 * Deprioritizes failing edge IPs for 30s so stalled sockets automatically reconnect to fast edges.
 */
class FastDnsCache(
    private val ttlMs: Long = 120_000L
) : Dns {

    private data class CacheEntry(
        val ipv4: List<InetAddress>,
        val ipv6: List<InetAddress>,
        val expiresAtMs: Long,
        val cursor: AtomicInteger = AtomicInteger(0)
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val failedEdgeCooldowns = ConcurrentHashMap<String, Long>()

    @Volatile
    var rotateEdgeIps: Boolean = true

    fun reportFailedAddress(hostname: String, address: InetAddress?) {
        val ip = address?.hostAddress ?: return
        failedEdgeCooldowns["$hostname|$ip"] = System.currentTimeMillis() + 30_000L
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        val entry = if (cached != null && cached.expiresAtMs > now && (cached.ipv4.isNotEmpty() || cached.ipv6.isNotEmpty())) {
            cached
        } else {
            val resolved = Dns.SYSTEM.lookup(hostname)
            val v4 = resolved.filterIsInstance<Inet4Address>()
            val v6 = resolved.filter { it !is Inet4Address }
            CacheEntry(v4, v6, now + ttlMs).also { fresh ->
                if (resolved.isNotEmpty()) cache[hostname] = fresh
            }
        }

        // Prefer IPv4 edges first when mixed IPv4/IPv6 exist to prevent carrier IPv6 half-open connect delays
        val primaryPool = if (entry.ipv4.isNotEmpty()) entry.ipv4 else entry.ipv6
        val secondaryPool = if (entry.ipv4.isNotEmpty()) entry.ipv6 else emptyList()

        val rotatedPrimary = if (rotateEdgeIps && primaryPool.size > 1) {
            val shift = (entry.cursor.getAndIncrement() and Int.MAX_VALUE) % primaryPool.size
            if (shift == 0) primaryPool else ArrayList<InetAddress>(primaryPool.size).apply {
                for (i in primaryPool.indices) add(primaryPool[(i + shift) % primaryPool.size])
            }
        } else {
            primaryPool
        }

        val combined = if (secondaryPool.isEmpty()) rotatedPrimary else rotatedPrimary + secondaryPool
        if (failedEdgeCooldowns.isEmpty()) return combined

        // Move any recently failed edge IPs to the back without dropping them completely
        val healthy = ArrayList<InetAddress>(combined.size)
        val cooledDown = ArrayList<InetAddress>(2)
        for (addr in combined) {
            val key = "$hostname|${addr.hostAddress}"
            val until = failedEdgeCooldowns[key]
            if (until != null && until > now) {
                cooledDown.add(addr)
            } else {
                if (until != null) failedEdgeCooldowns.remove(key)
                healthy.add(addr)
            }
        }
        if (cooledDown.isNotEmpty()) healthy.addAll(cooledDown)
        return healthy
    }
}

/**
 * Tunes TCP sockets with a 4 MB kernel receive window, 256 KB send window, TCP_NODELAY,
 * and IPTOS_THROUGHPUT to saturate Wi-Fi 6E/7 and 5G high-BDP pipes at peak velocity.
 */
class HighThroughputSocketFactory(
    private val receiveBufferBytes: Int = 4 * 1024 * 1024,
    private val sendBufferBytes: Int = 256 * 1024
) : SocketFactory() {

    private val delegate = getDefault()

    private fun Socket.tune(): Socket {
        runCatching {
            tcpNoDelay = true
            receiveBufferSize = receiveBufferBytes
            sendBufferSize = sendBufferBytes
            keepAlive = true
            trafficClass = 0x08 // IPTOS_THROUGHPUT
        }
        return this
    }

    override fun createSocket(): Socket = delegate.createSocket().tune()
    override fun createSocket(host: String?, port: Int): Socket = delegate.createSocket(host, port).tune()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(host, port, localHost, localPort).tune()
    override fun createSocket(host: InetAddress?, port: Int): Socket = delegate.createSocket(host, port).tune()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(address, port, localAddress, localPort).tune()
}

/**
 * Thread-safe token-bucket bandwidth cap shared across all concurrent download segments.
 * Fast-path zero overhead when limitBytesPerSec == 0 (Unlimited).
 */
class TokenBucketLimiter {

    private val limitBytesPerSec = AtomicLong(0L)
    private val mutex = Mutex()
    private var availableTokens: Double = 0.0
    private var lastRefillNanos: Long = System.nanoTime()

    fun setLimitKbps(limitKbps: Long) {
        val bytesPerSec = if (limitKbps <= 0L) 0L else limitKbps * 1024L
        limitBytesPerSec.set(bytesPerSec)
    }

    suspend fun acquire(bytes: Int) {
        val limit = limitBytesPerSec.get()
        if (limit <= 0L || bytes <= 0) return

        var waitMs = 0L
        mutex.withLock {
            val currentLimit = limitBytesPerSec.get()
            if (currentLimit <= 0L) return

            val now = System.nanoTime()
            val elapsedSec = ((now - lastRefillNanos).coerceAtLeast(0L)) / 1_000_000_000.0
            lastRefillNanos = now

            val capacity = (currentLimit.toDouble() * 0.5).coerceAtLeast(bytes.toDouble())
            availableTokens = (availableTokens + elapsedSec * currentLimit).coerceAtMost(capacity)

            if (availableTokens >= bytes) {
                availableTokens -= bytes
            } else {
                val deficit = bytes - availableTokens
                availableTokens = 0.0
                waitMs = ((deficit / currentLimit) * 1000.0).toLong().coerceIn(1L, 1000L)
            }
        }

        if (waitMs > 0L) delay(waitMs)
    }
}

@Immutable
data class LiveSegmentSnapshot(
    val segmentId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val active: Boolean
) {
    val totalBytes: Long get() = if (endByte >= startByte) (endByte - startByte + 1L) else 0L
    val downloadedBytes: Long get() = (currentByte - startByte).coerceAtLeast(0L)
    val progress: Float get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

@Immutable
data class TaskLiveMetrics(
    val taskId: Long,
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val activeThreads: Int,
    val speedHistory: List<Long>,
    val segments: List<LiveSegmentSnapshot>
)

@Immutable
data class EngineTelemetry(
    val aggregateSpeedBytesPerSec: Long = 0L,
    val activeTaskCount: Int = 0,
    val activeThreadCount: Int = 0,
    val aggregateSpeedHistory: List<Long> = emptyList(),
    val taskMetrics: Map<Long, TaskLiveMetrics> = emptyMap()
)

class SpeedTracker(private val historyCapacity: Int = 40) {

    private class RingBuffer(private val capacity: Int) {
        private val buffer = LongArray(capacity)
        private var size = 0
        private var head = 0

        @Synchronized
        fun push(value: Long) {
            buffer[head] = value
            head = (head + 1) % capacity
            if (size < capacity) size++
        }

        @Synchronized
        fun snapshot(): List<Long> {
            if (size == 0) return emptyList()
            val list = ArrayList<Long>(size)
            val start = if (size == capacity) head else 0
            for (i in 0 until size) list.add(buffer[(start + i) % capacity])
            return list
        }

        @Synchronized
        fun clear() {
            size = 0
            head = 0
        }
    }

    private val globalBytesAccumulator = AtomicLong(0L)
    private val taskBytesAccumulators = ConcurrentHashMap<Long, AtomicLong>()
    private val taskSpeedHistories = ConcurrentHashMap<Long, RingBuffer>()
    private val taskSmoothedSpeeds = ConcurrentHashMap<Long, Long>()
    private val globalHistory = RingBuffer(historyCapacity)

    @Volatile
    private var globalSmoothedSpeed: Long = 0L

    fun recordBytes(taskId: Long, deltaBytes: Long) {
        if (deltaBytes <= 0L) return
        globalBytesAccumulator.addAndGet(deltaBytes)
        taskBytesAccumulators.computeIfAbsent(taskId) { AtomicLong(0L) }.addAndGet(deltaBytes)
    }

    fun sampleInterval(
        intervalMs: Long,
        activeTaskIds: Set<Long>
    ): Pair<Long, Map<Long, Pair<Long, List<Long>>>> {
        val safeIntervalMs = intervalMs.coerceAtLeast(100L)
        val rawGlobalDelta = globalBytesAccumulator.getAndSet(0L)
        val instantGlobalSpeed = (rawGlobalDelta * 1000L) / safeIntervalMs
        globalSmoothedSpeed = if (activeTaskIds.isEmpty()) {
            0L
        } else if (globalSmoothedSpeed == 0L) {
            instantGlobalSpeed
        } else {
            ((globalSmoothedSpeed * 3L) + (instantGlobalSpeed * 7L)) / 10L
        }
        globalHistory.push(globalSmoothedSpeed)

        val perTask = HashMap<Long, Pair<Long, List<Long>>>(activeTaskIds.size)
        for (taskId in activeTaskIds) {
            val delta = taskBytesAccumulators[taskId]?.getAndSet(0L) ?: 0L
            val instant = (delta * 1000L) / safeIntervalMs
            val prev = taskSmoothedSpeeds[taskId] ?: 0L
            val smoothed = if (prev == 0L) instant else ((prev * 3L) + (instant * 7L)) / 10L
            taskSmoothedSpeeds[taskId] = smoothed
            val history = taskSpeedHistories.computeIfAbsent(taskId) { RingBuffer(historyCapacity) }
            history.push(smoothed)
            perTask[taskId] = smoothed to history.snapshot()
        }

        taskBytesAccumulators.keys.removeIf { it !in activeTaskIds }
        taskSmoothedSpeeds.keys.removeIf { it !in activeTaskIds }

        return globalSmoothedSpeed to perTask
    }

    fun globalHistorySnapshot(): List<Long> = globalHistory.snapshot()

    fun clearTask(taskId: Long) {
        taskBytesAccumulators.remove(taskId)
        taskSmoothedSpeeds.remove(taskId)
        taskSpeedHistories.remove(taskId)
    }

    fun resetGlobal() {
        globalBytesAccumulator.set(0L)
        globalSmoothedSpeed = 0L
        globalHistory.clear()
    }
}
