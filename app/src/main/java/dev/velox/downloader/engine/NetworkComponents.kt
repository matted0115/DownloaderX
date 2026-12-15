package dev.velox.downloader.engine

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

/**
 * High-speed in-memory DNS cache with:
 * - Optional DNS-over-HTTPS (DoH) via Cloudflare 1.1.1.1 & Google 8.8.8.8 (bypasses ISP DNS throttling/poisoning)
 * - Automatic DoH fallback whenever system DNS fails
 * - IPv4-preferred healthy CDN edge rotation across parallel TCP workers
 * - Accurate per-host edge cooldown tracking so stalled sockets truly rotate onto fast edges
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
    private val lastServedEdge = ConcurrentHashMap<String, InetAddress>()
    private val dohJson = Json { ignoreUnknownKeys = true }

    @Volatile
    var rotateEdgeIps: Boolean = true

    @Volatile
    var dohEnabled: Boolean = false

    fun reportFailedAddress(hostname: String, address: InetAddress?) {
        val resolvedAddr = address ?: lastServedEdge[hostname] ?: return
        val ip = resolvedAddr.hostAddress ?: return
        failedEdgeCooldowns["$hostname|$ip"] = System.currentTimeMillis() + 30_000L
    }

    fun reportFailedHost(hostname: String) {
        if (hostname.isBlank()) return
        reportFailedAddress(hostname, lastServedEdge[hostname])
    }

    fun clearCache() {
        cache.clear()
        failedEdgeCooldowns.clear()
        lastServedEdge.clear()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        val entry = if (cached != null && cached.expiresAtMs > now && (cached.ipv4.isNotEmpty() || cached.ipv6.isNotEmpty())) {
            cached
        } else {
            val resolved = resolveFresh(hostname)
            val v4 = resolved.filterIsInstance<Inet4Address>()
            val v6 = resolved.filter { it !is Inet4Address }
            CacheEntry(v4, v6, now + ttlMs).also { fresh ->
                if (resolved.isNotEmpty()) cache[hostname] = fresh
            }
        }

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
        val ordered = if (failedEdgeCooldowns.isEmpty()) {
            combined
        } else {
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
            healthy
        }

        ordered.firstOrNull()?.let { lastServedEdge[hostname] = it }
        return ordered
    }

    private fun resolveFresh(hostname: String): List<InetAddress> {
        // Never DoH-query raw IP literals or loopback
        if (isIpLiteral(hostname) || hostname.equals("localhost", ignoreCase = true)) {
            return Dns.SYSTEM.lookup(hostname)
        }

        if (dohEnabled) {
            val dohResult = resolveViaDoH(hostname)
            if (dohResult.isNotEmpty()) return dohResult
            return Dns.SYSTEM.lookup(hostname)
        }

        return try {
            val sys = Dns.SYSTEM.lookup(hostname)
            if (sys.isNotEmpty()) sys else resolveViaDoH(hostname).ifEmpty {
                throw UnknownHostException("Unable to resolve host: $hostname")
            }
        } catch (sysErr: UnknownHostException) {
            val fallback = resolveViaDoH(hostname)
            if (fallback.isNotEmpty()) fallback else throw sysErr
        }
    }

    private fun resolveViaDoH(hostname: String): List<InetAddress> {
        val encoded = runCatching { URLEncoder.encode(hostname, "UTF-8") }.getOrNull() ?: return emptyList()
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A"
        )
        for (endpoint in endpoints) {
            val parsed = queryDohEndpoint(hostname, endpoint)
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun queryDohEndpoint(hostname: String, urlStr: String): List<InetAddress> {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/dns-json")
                setRequestProperty("User-Agent", "DownloaderX/8.0")
            }
            try {
                if (conn.responseCode !in 200..299) return emptyList()
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = dohJson.parseToJsonElement(body).jsonObject
                val answers = root["Answer"]?.jsonArray ?: return emptyList()
                val result = ArrayList<InetAddress>(answers.size)
                for (item in answers) {
                    val obj = item.jsonObject
                    val type = obj["type"]?.jsonPrimitive?.content?.toIntOrNull() ?: continue
                    val data = obj["data"]?.jsonPrimitive?.content?.trim().orEmpty()
                    if ((type == 1 || type == 28) && data.isNotBlank()) {
                        runCatching {
                            val rawBytes = InetAddress.getByName(data).address
                            result.add(InetAddress.getByAddress(hostname, rawBytes))
                        }
                    }
                }
                result
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(emptyList())
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        return host.all { it.isDigit() || it == '.' }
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
 * Smooth low-jitter token-bucket bandwidth cap shared across all concurrent download workers.
 * Fast-path zero overhead when limitBytesPerSec == 0 (Unlimited).
 * Resets stale token accumulation on dynamic limit changes and paces arbitrarily large deficits accurately.
 */
class TokenBucketLimiter {

    private val limitBytesPerSec = AtomicLong(0L)
    private val limitVersion = AtomicInteger(0)
    private val mutex = Mutex()
    private var observedVersion: Int = 0
    private var availableTokens: Double = 0.0
    private var lastRefillNanos: Long = System.nanoTime()

    fun setLimitKbps(limitKbps: Long) {
        val bytesPerSec = if (limitKbps <= 0L) 0L else limitKbps * 1024L
        if (limitBytesPerSec.getAndSet(bytesPerSec) != bytesPerSec) {
            limitVersion.incrementAndGet()
        }
    }

    suspend fun acquire(bytes: Int) {
        val initialLimit = limitBytesPerSec.get()
        if (initialLimit <= 0L || bytes <= 0) return

        var remaining = bytes.toDouble()
        while (remaining > 0.0) {
            val currentLimit = limitBytesPerSec.get()
            if (currentLimit <= 0L) return

            var waitMs = 0L
            mutex.withLock {
                val lockedLimit = limitBytesPerSec.get()
                if (lockedLimit <= 0L) return

                val ver = limitVersion.get()
                val now = System.nanoTime()
                if (ver != observedVersion) {
                    observedVersion = ver
                    availableTokens = (lockedLimit * 0.15).coerceAtLeast(32_768.0)
                    lastRefillNanos = now
                } else {
                    val elapsedSec = ((now - lastRefillNanos).coerceAtLeast(0L)) / 1_000_000_000.0
                    lastRefillNanos = now
                    val burstCapacity = (lockedLimit * 0.25).coerceAtLeast(65_536.0)
                    availableTokens = (availableTokens + elapsedSec * lockedLimit).coerceAtMost(burstCapacity)
                }

                val grant = minOf(remaining, availableTokens)
                if (grant > 0.0) {
                    availableTokens -= grant
                    remaining -= grant
                }

                if (remaining > 0.0) {
                    val chunkToWait = minOf(remaining, lockedLimit * 0.15)
                    waitMs = ((chunkToWait / lockedLimit) * 1000.0).toLong().coerceIn(8L, 250L)
                }
            }

            if (waitMs > 0L) {
                delay(waitMs)
            }
        }
    }
}

/**
 * AIMD (Additive Increase, Multiplicative Decrease) adaptive concurrency controller.
 * Reacts to HTTP 429 / 503 rate limits or server throttling by halving the effective ceiling,
 * then gradually probes upward as healthy bytes flow.
 */
class AimdConcurrencyController(
    private val maxWorkers: Int
) {
    private val currentCeiling = AtomicInteger(maxWorkers.coerceAtLeast(1))
    private val healthyBytesSinceDecrease = AtomicLong(0L)
    private val lastDecreaseAtMs = AtomicLong(0L)

    fun effectiveLimit(): Int = currentCeiling.get().coerceIn(1, maxWorkers.coerceAtLeast(1))

    fun onRateLimited(): Int {
        lastDecreaseAtMs.set(System.currentTimeMillis())
        healthyBytesSinceDecrease.set(0L)
        return currentCeiling.updateAndGet { prev ->
            if (prev <= 1) 1 else (prev / 2).coerceAtLeast(1)
        }
    }

    fun onHealthyBytes(deltaBytes: Long) {
        if (deltaBytes <= 0L) return
        val ceiling = currentCeiling.get()
        if (ceiling >= maxWorkers) return
        val accumulated = healthyBytesSinceDecrease.addAndGet(deltaBytes)
        val now = System.currentTimeMillis()
        // Probe +1 worker after 8 MB healthy flow and at least 12s since last back-off
        if (accumulated >= 8L * 1024L * 1024L && (now - lastDecreaseAtMs.get()) >= 12_000L) {
            if (healthyBytesSinceDecrease.compareAndSet(accumulated, 0L)) {
                currentCeiling.updateAndGet { (it + 1).coerceAtMost(maxWorkers) }
            }
        }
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

class SpeedTracker(private val historyCapacity: Int = 48) {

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
