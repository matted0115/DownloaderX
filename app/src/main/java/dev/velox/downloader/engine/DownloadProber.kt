package dev.velox.downloader.engine

import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.UserAgentPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/**
 * Modular Pre-Download Prober Engine:
 * - Resolves redirects, exact file sizes, byte-range acceleration support, ETag, and RFC 5987 filenames
 * - Safely cancels OkHttp calls whenever a host returns HTTP 200 on a Range: bytes=0-0 probe (prevents socket drain stalls)
 * - Enriches direct media links with real FFprobe codec/resolution/bitrate/HDR metadata
 */
class DownloadProber(
    private val standardClient: OkHttpClient,
    private val mediaInspector: MediaInspector
) {

    suspend fun probeUrl(
        rawUrl: String,
        userAgent: String = UserAgentPreset.CHROME_ANDROID_15.value,
        referer: String = "",
        cookieHeader: String = ""
    ): ProbeResult = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        require(UrlParser.isValidHttpUrl(url) || CategoryClassifier.isLiveStreamProtocolUrl(url)) {
            "Enter a valid http://, https://, rtmp://, or rtsp:// URL"
        }

        if (CategoryClassifier.isLiveStreamProtocolUrl(url)) {
            val fileName = UrlParser.extractFileName(url, null, "video/mp4").let { base ->
                if (base.substringAfterLast('.', "").lowercase(Locale.US) in setOf("mp4", "mkv", "ts")) base
                else "${base.substringBeforeLast('.')}.mp4"
            }
            val badge = CategoryClassifier.protocolBadgeForUrl(url)
            return@withContext ProbeResult(
                originalUrl = url,
                finalUrl = url,
                suggestedFileName = fileName,
                contentLength = -1L,
                supportsRanges = false,
                mimeType = "video/mp4",
                etag = "",
                category = DownloadCategory.VIDEO,
                isLiveProtocol = true,
                fileTypeLabel = "$badge Live Stream",
                protocolLabel = "$badge • FFmpeg Live"
            )
        }

        var finalUrl = url
        var contentLength = -1L
        var supportsRanges = false
        var mimeType = "application/octet-stream"
        var rawContentType = ""
        var etag = ""
        var disposition: String? = null
        var headSucceeded = false
        var anyHttpSuccess = false
        var lastHttpErrorCode = 0
        var lastHttpErrorMessage = ""
        var lastNetworkException: Throwable? = null

        // 1) Fast HTTP HEAD probe
        val headReq = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .apply {
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
            .build()

        runCatching {
            val call = standardClient.newCall(headReq)
            call.execute().use { resp ->
                if (resp.isSuccessful) {
                    headSucceeded = true
                    anyHttpSuccess = true
                    finalUrl = resp.request.url.toString()
                    contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    supportsRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    val fullCt = resp.header("Content-Type").orEmpty()
                    if (fullCt.isNotBlank()) rawContentType = fullCt
                    mimeType = fullCt.substringBefore(';').trim().ifBlank { "application/octet-stream" }
                    etag = resp.header("ETag").orEmpty()
                    disposition = resp.header("Content-Disposition")
                } else {
                    lastHttpErrorCode = resp.code
                    lastHttpErrorMessage = resp.message
                }
            }
        }.onFailure { lastNetworkException = it }

        // 2) Confirm exact Content-Length & Range capability via Range: bytes=0-0
        //    CRITICAL: always cancel call before closing if host returns 200 to avoid draining multi-GB bodies!
        if (!headSucceeded || contentLength <= 0L || !supportsRanges) {
            val rangeReq = Request.Builder()
                .url(finalUrl)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-0")
                .apply {
                    if (referer.isNotBlank()) header("Referer", referer)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()

            runCatching {
                val call = standardClient.newCall(rangeReq)
                call.execute().use { resp ->
                    try {
                        if (resp.code == 206 || resp.isSuccessful) {
                            anyHttpSuccess = true
                            finalUrl = resp.request.url.toString()
                            val contentRange = resp.header("Content-Range")
                            val parsedRangeTotal = parseTotalFromContentRange(contentRange)
                            val directLen = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                            if (resp.code == 206) {
                                supportsRanges = true
                                if (parsedRangeTotal > 0L) contentLength = parsedRangeTotal
                            } else if (directLen > 0L && contentLength <= 0L) {
                                contentLength = directLen
                            }
                            val fullCt = resp.header("Content-Type").orEmpty()
                            if (fullCt.isNotBlank() && rawContentType.isBlank()) rawContentType = fullCt
                            val ct = fullCt.substringBefore(';').trim()
                            if (ct.isNotBlank()) mimeType = ct
                            if (disposition.isNullOrBlank()) disposition = resp.header("Content-Disposition")
                            if (etag.isBlank()) etag = resp.header("ETag").orEmpty()
                        } else {
                            lastHttpErrorCode = resp.code
                            lastHttpErrorMessage = resp.message
                        }
                    } finally {
                        if (resp.code != 206) {
                            call.cancel()
                        }
                    }
                }
            }.onFailure { lastNetworkException = it }
        }

        // 3) Fallback GET header peek (cancels immediately) if server rejects both HEAD & Range
        if (!anyHttpSuccess || (contentLength <= 0L && !headSucceeded)) {
            val getReq = Request.Builder()
                .url(finalUrl)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .apply {
                    if (referer.isNotBlank()) header("Referer", referer)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()
            runCatching {
                val call = standardClient.newCall(getReq)
                call.execute().use { resp ->
                    try {
                        if (resp.isSuccessful) {
                            anyHttpSuccess = true
                            finalUrl = resp.request.url.toString()
                            val directLen = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                            if (directLen > 0L) contentLength = directLen
                            val fullCt = resp.header("Content-Type").orEmpty()
                            if (fullCt.isNotBlank() && rawContentType.isBlank()) rawContentType = fullCt
                            val ct = fullCt.substringBefore(';').trim()
                            if (ct.isNotBlank()) mimeType = ct
                            if (disposition.isNullOrBlank()) disposition = resp.header("Content-Disposition")
                            if (etag.isBlank()) etag = resp.header("ETag").orEmpty()
                        } else {
                            lastHttpErrorCode = resp.code
                            lastHttpErrorMessage = resp.message
                        }
                    } finally {
                        call.cancel()
                    }
                }
            }.onFailure { lastNetworkException = it }
        }

        if (!anyHttpSuccess) {
            val errMsg = when {
                lastHttpErrorCode > 0 -> {
                    val label = lastHttpErrorMessage.ifBlank {
                        when (lastHttpErrorCode) {
                            401 -> "Unauthorized"
                            403 -> "Access Forbidden (try Browser capture or Cookie/User-Agent)"
                            404 -> "File Not Found"
                            410 -> "Link Expired (Gone)"
                            429 -> "Rate Limited"
                            500, 502, 503, 504 -> "Server Temporarily Unavailable"
                            else -> "Request Rejected"
                        }
                    }
                    "HTTP $lastHttpErrorCode • $label"
                }
                lastNetworkException != null -> {
                    val reason = lastNetworkException?.localizedMessage?.take(140).orEmpty()
                    if (reason.isNotBlank()) "Connection failed: $reason" else "Network unreachable — check internet or enable DoH DNS"
                }
                else -> "Unable to reach server"
            }
            throw java.io.IOException(errMsg, lastNetworkException)
        }

        val isHls = CategoryClassifier.isHlsUrlOrMime(finalUrl, mimeType) ||
            CategoryClassifier.isHlsUrlOrMime(url, mimeType)
        val isDash = !isHls && (
            CategoryClassifier.isDashUrlOrMime(finalUrl, mimeType) ||
                CategoryClassifier.isDashUrlOrMime(url, mimeType)
            )
        val isHtml = !isHls && !isDash && (
            mimeType.equals("text/html", ignoreCase = true) ||
                mimeType.equals("application/xhtml+xml", ignoreCase = true)
            )
        val rawSuggested = UrlParser.extractFileName(finalUrl, disposition, mimeType)
        val suggestedName = if (isHtml) {
            val base = rawSuggested.substringBeforeLast('.').trim().trim('.')
            if (base.isBlank()) "webpage_${System.currentTimeMillis() % 100000}.html" else "$base.html"
        } else {
            rawSuggested
        }
        val category = when {
            isHls || isDash -> DownloadCategory.VIDEO
            else -> CategoryClassifier.classify(suggestedName, mimeType)
        }
        val fileTypeLabel = CategoryClassifier.describeFileType(suggestedName, mimeType)
        val protocolLabel = CategoryClassifier.protocolBadgeForUrl(
            url = finalUrl,
            isHls = isHls,
            isDash = isDash,
            supportsRanges = supportsRanges && contentLength > 256 * 1024L
        )

        val (ctVideoCodec, ctAudioCodec) = MediaInspector.parseCodecsFromContentType(rawContentType)
        var videoCodec = ctVideoCodec
        var audioCodec = ctAudioCodec
        var resolutionLabel = ""
        var durationSeconds = -1.0
        var bitrateLabel = ""
        var qualityBadge = ""
        var containerFormat = ""
        var isHdr = false

        if (!isHtml && !isHls && !isDash && (category == DownloadCategory.VIDEO || category == DownloadCategory.AUDIO)) {
            val mediaDetails = runCatching {
                mediaInspector.inspectRemoteMedia(
                    url = finalUrl,
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader,
                    timeoutMs = 3_000L
                )
            }.getOrNull()
            if (mediaDetails != null && mediaDetails.hasAnyInfo) {
                if (mediaDetails.videoCodec.isNotBlank()) videoCodec = mediaDetails.videoCodec
                if (mediaDetails.audioCodec.isNotBlank()) audioCodec = mediaDetails.audioCodec
                resolutionLabel = mediaDetails.resolutionLabel
                durationSeconds = mediaDetails.durationSeconds
                bitrateLabel = mediaDetails.bitrateLabel
                qualityBadge = mediaDetails.qualityBadge
                containerFormat = mediaDetails.containerFormat
                isHdr = mediaDetails.isHdr
            }
        }

        ProbeResult(
            originalUrl = url,
            finalUrl = finalUrl,
            suggestedFileName = suggestedName,
            contentLength = contentLength,
            supportsRanges = supportsRanges && contentLength > 256 * 1024L,
            mimeType = mimeType,
            etag = etag,
            category = category,
            isHtmlPage = isHtml,
            isHlsStream = isHls,
            isDashStream = isDash,
            isLiveProtocol = false,
            fileTypeLabel = fileTypeLabel,
            protocolLabel = protocolLabel,
            videoCodec = videoCodec,
            audioCodec = audioCodec,
            resolutionLabel = resolutionLabel,
            durationSeconds = durationSeconds,
            bitrateLabel = bitrateLabel,
            qualityBadge = qualityBadge,
            containerFormat = containerFormat,
            isHdr = isHdr
        )
    }

    suspend fun probeBatchUrls(
        urls: List<String>,
        userAgent: String = UserAgentPreset.CHROME_ANDROID_15.value,
        referer: String = "",
        cookieHeader: String = "",
        maxConcurrency: Int = 5
    ): Map<String, ProbeResult> = coroutineScope {
        val gate = Semaphore(maxConcurrency.coerceIn(1, 8))
        val results = urls.distinct().take(40).map { url ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    runCatching {
                        url to probeUrl(url, userAgent, referer, cookieHeader)
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
        results.toMap()
    }

    companion object {
        fun parseTotalFromContentRange(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val slashIdx = header.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx + 1 >= header.length) return -1L
            val totalStr = header.substring(slashIdx + 1).trim()
            return if (totalStr == "*") -1L else totalStr.toLongOrNull() ?: -1L
        }
    }
}
