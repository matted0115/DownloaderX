package dev.velox.downloader.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

data class NetworkBenchmarkResult(
    val systemDnsMs: Long = -1L,
    val dohDnsMs: Long = -1L,
    val edgeRttMs: Long = -1L,
    val throughputBytesPerSec: Long = 0L,
    val peakBurstBytesPerSec: Long = 0L,
    val transferredBytes: Long = 0L,
    val recommendedThreads: Int = 16,
    val dohRecommended: Boolean = false,
    val summary: String = ""
)

sealed interface NetworkBenchmarkUiState {
    data object Idle : NetworkBenchmarkUiState
    data class Running(
        val stage: String,
        val progress: Float,
        val liveBytesPerSec: Long = 0L,
        val liveRttMs: Long = -1L
    ) : NetworkBenchmarkUiState

    data class Completed(val result: NetworkBenchmarkResult) : NetworkBenchmarkUiState
    data class Error(val message: String) : NetworkBenchmarkUiState
}

/**
 * Real-time Multi-Socket Network Diagnostic & Speed Benchmark Engine:
 * - Compares System DNS vs Cloudflare DoH (1.1.1.1) lookup latency
 * - Probes real HTTPS edge TTFB / RTT against Cloudflare's global anycast edge
 * - Runs a 4-socket parallel burst download (8 MB total) to measure sustained throughput
 *   and recommend optimal TCP thread count & DoH settings for the active connection
 */
class NetworkDiagnosticsEngine(
    private val baseClient: OkHttpClient
) {
    private val diagClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .build()
    }

    suspend fun runBenchmark(
        onProgress: (NetworkBenchmarkUiState.Running) -> Unit
    ): Result<NetworkBenchmarkResult> = withContext(Dispatchers.IO) {
        runCatching {
            // Stage 1: System DNS vs Cloudflare DoH latency
            onProgress(NetworkBenchmarkUiState.Running("Testing System DNS vs DoH…", 0.12f))
            val sysDnsStart = System.nanoTime()
            val sysDnsMs = runCatching {
                InetAddress.getAllByName("speed.cloudflare.com")
                ((System.nanoTime() - sysDnsStart) / 1_000_000L).coerceAtLeast(1L)
            }.getOrDefault(-1L)

            coroutineContext.ensureActive()

            val dohStart = System.nanoTime()
            val dohDnsMs = runCatching {
                val req = Request.Builder()
                    .url("https://cloudflare-dns.com/dns-query?name=speed.cloudflare.com&type=A")
                    .header("Accept", "application/dns-json")
                    .get()
                    .build()
                diagClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        resp.body?.string()
                        ((System.nanoTime() - dohStart) / 1_000_000L).coerceAtLeast(1L)
                    } else -1L
                }
            }.getOrDefault(-1L)

            coroutineContext.ensureActive()

            // Stage 2: HTTPS Edge RTT / TTFB (3-sample median)
            onProgress(NetworkBenchmarkUiState.Running("Measuring edge RTT latency…", 0.28f))
            val rttSamples = mutableListOf<Long>()
            repeat(3) {
                coroutineContext.ensureActive()
                val t0 = System.nanoTime()
                val req = Request.Builder()
                    .url("https://speed.cloudflare.com/__down?bytes=0&t=${System.nanoTime()}")
                    .header("Cache-Control", "no-store")
                    .get()
                    .build()
                runCatching {
                    diagClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.bytes()
                            rttSamples.add(((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L))
                        }
                    }
                }
            }
            val medianRttMs = rttSamples.sorted().let { sorted ->
                if (sorted.isEmpty()) -1L else sorted[sorted.size / 2]
            }

            // Stage 3: 4-Socket Parallel Burst Throughput Test (4 x 2 MB = 8 MB)
            val streamCount = 4
            val bytesPerStream = 2L * 1024L * 1024L
            val targetTotalBytes = streamCount * bytesPerStream
            val totalRead = AtomicLong(0L)
            val peakBurst = AtomicLong(0L)
            val lastSampleBytes = AtomicLong(0L)
            val lastSampleNs = AtomicLong(System.nanoTime())
            val startNs = System.nanoTime()

            onProgress(
                NetworkBenchmarkUiState.Running(
                    stage = "Running 4-socket parallel burst…",
                    progress = 0.35f,
                    liveRttMs = medianRttMs
                )
            )

            coroutineScope {
                (0 until streamCount).map { idx ->
                    async(Dispatchers.IO) {
                        val req = Request.Builder()
                            .url("https://speed.cloudflare.com/__down?bytes=$bytesPerStream&s=$idx&t=${System.nanoTime()}")
                            .header("Cache-Control", "no-store")
                            .header("Accept-Encoding", "identity")
                            .get()
                            .build()
                        diagClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                error("Benchmark edge returned HTTP ${resp.code}")
                            }
                            val body = resp.body ?: error("Empty benchmark response")
                            val buf = ByteArray(64 * 1024)
                            body.byteStream().use { input ->
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    val accumulated = totalRead.addAndGet(n.toLong())
                                    val nowNs = System.nanoTime()
                                    val prevNs = lastSampleNs.get()
                                    if (nowNs - prevNs >= 180_000_000L && lastSampleNs.compareAndSet(prevNs, nowNs)) {
                                        val prevBytes = lastSampleBytes.getAndSet(accumulated)
                                        val windowSec = (nowNs - prevNs) / 1_000_000_000.0
                                        if (windowSec > 0.01) {
                                            val instRate = ((accumulated - prevBytes) / windowSec).toLong().coerceAtLeast(0L)
                                            peakBurst.updateAndGet { old -> maxOf(old, instRate) }
                                            val frac = (0.35f + 0.65f * (accumulated.toFloat() / targetTotalBytes.toFloat())).coerceIn(0.35f, 0.99f)
                                            onProgress(
                                                NetworkBenchmarkUiState.Running(
                                                    stage = "Measuring multi-TCP saturation…",
                                                    progress = frac,
                                                    liveBytesPerSec = instRate,
                                                    liveRttMs = medianRttMs
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()
            }

            val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
            val transferred = totalRead.get()
            require(transferred > 0L) { "No data received from benchmark server" }
            val avgBytesPerSec = (transferred / elapsedSec).toLong().coerceAtLeast(1L)
            val peakBytesPerSec = maxOf(peakBurst.get(), avgBytesPerSec)

            // Compute optimal TCP thread recommendation from real bandwidth-delay product
            val mbps = (avgBytesPerSec * 8.0) / 1_000_000.0
            val recommendedThreads = when {
                mbps >= 120.0 -> 32
                mbps >= 50.0 -> 24
                mbps >= 15.0 -> 16
                mbps >= 5.0 -> 10
                else -> 6
            }
            val dohBetter = dohDnsMs > 0L && (sysDnsMs <= 0L || dohDnsMs + 15L < sysDnsMs)

            val summary = buildString {
                append(if (mbps >= 80.0) "Ultra-fast fiber/5G link" else if (mbps >= 25.0) "High-speed broadband link" else "Moderate link")
                append(" • Recommended: ${recommendedThreads}x TCP threads")
                if (dohBetter) append(" • DoH faster")
            }

            NetworkBenchmarkResult(
                systemDnsMs = sysDnsMs,
                dohDnsMs = dohDnsMs,
                edgeRttMs = medianRttMs,
                throughputBytesPerSec = avgBytesPerSec,
                peakBurstBytesPerSec = peakBytesPerSec,
                transferredBytes = transferred,
                recommendedThreads = recommendedThreads,
                dohRecommended = dohBetter,
                summary = summary
            )
        }
    }
}
