package dev.velox.downloader.engine

import dev.velox.downloader.data.model.UserAgentPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class MirrorProbeMetric(
    val url: String,
    val resolvedUrl: String,
    val latencyMs: Long,
    val supportsRanges: Boolean,
    val contentLength: Long,
    val healthy: Boolean
)

/**
 * Multi-Mirror Racing & Failover Engine:
 * - Races a primary URL and all backup mirrors concurrently using fast Range/HEAD probes
 * - Ranks healthy mirrors by Range-capability first, then lowest round-trip latency
 * - Enables seamless mid-download mirror switching on 429/5xx/network drops while preserving
 *   all downloaded bytes in the pre-allocated .veloxpart file
 */
class MirrorFailoverEngine(
    baseClient: OkHttpClient
) {
    private val raceClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    /**
     * Probes all candidate URLs in parallel and returns them ordered from fastest healthy mirror
     * to slowest, keeping the primary URL as ultimate fallback if probes fail.
     */
    suspend fun raceMirrors(
        primaryUrl: String,
        mirrorUrls: List<String>,
        expectedSize: Long = -1L,
        userAgent: String = UserAgentPreset.CHROME_ANDROID_15.value,
        referer: String = "",
        cookieHeader: String = ""
    ): List<MirrorProbeMetric> = withContext(Dispatchers.IO) {
        val candidates = (listOf(primaryUrl) + mirrorUrls)
            .map { it.trim() }
            .filter { UrlParser.isSupportedHttpUrl(it) }
            .distinct()
            .take(8)

        if (candidates.size <= 1) {
            return@withContext candidates.map {
                MirrorProbeMetric(
                    url = it,
                    resolvedUrl = it,
                    latencyMs = 0L,
                    supportsRanges = true,
                    contentLength = expectedSize,
                    healthy = true
                )
            }
        }

        val probed = coroutineScope {
            candidates.map { candidate ->
                async(Dispatchers.IO) {
                    withTimeoutOrNull(5_500L) {
                        probeSingleMirror(candidate, userAgent, referer, cookieHeader)
                    } ?: MirrorProbeMetric(
                        url = candidate,
                        resolvedUrl = candidate,
                        latencyMs = Long.MAX_VALUE,
                        supportsRanges = false,
                        contentLength = -1L,
                        healthy = false
                    )
                }
            }.awaitAll()
        }

        // Filter out mirrors whose Content-Length explicitly disagrees with expectedSize
        val compatible = probed.map { metric ->
            val sizeMismatch = expectedSize > 0L && metric.contentLength > 0L && metric.contentLength != expectedSize
            if (sizeMismatch) metric.copy(healthy = false) else metric
        }

        compatible.sortedWith(
            compareByDescending<MirrorProbeMetric> { it.healthy }
                .thenByDescending { it.supportsRanges }
                .thenBy { it.latencyMs }
        )
    }

    private fun probeSingleMirror(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): MirrorProbeMetric {
        val started = System.currentTimeMillis()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=0-0")
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .apply {
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
            .build()

        return runCatching {
            val call = raceClient.newCall(req)
            call.execute().use { resp ->
                try {
                    val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                    val ok = resp.code == 206 || resp.isSuccessful
                    val rangeOk = resp.code == 206 ||
                        resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    val len = if (resp.code == 206) {
                        DownloadProber.parseTotalFromContentRange(resp.header("Content-Range"))
                    } else {
                        resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    }
                    MirrorProbeMetric(
                        url = url,
                        resolvedUrl = resp.request.url.toString(),
                        latencyMs = elapsed,
                        supportsRanges = rangeOk,
                        contentLength = len,
                        healthy = ok
                    )
                } finally {
                    if (resp.code != 206) {
                        call.cancel()
                    }
                }
            }
        }.getOrElse {
            MirrorProbeMetric(
                url = url,
                resolvedUrl = url,
                latencyMs = Long.MAX_VALUE,
                supportsRanges = false,
                contentLength = -1L,
                healthy = false
            )
        }
    }
}
