package dev.velox.downloader.engine

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Streamlink-class Native Network Protocol Recorder powered by FFmpegKit:
 * - Captures RTMP / RTMPS / RTSP / RTSPS / SRT / MMS / UDP / Live HLS / MPEG-TS streams natively
 * - Always sets explicit -f output muxer so .veloxpart temp files write reliably without format errors
 * - Uses fragmented faststart MP4 (-movflags +frag_keyframe+empty_moov+faststart) or MKV so
 *   even live streams stopped mid-broadcast produce 100% playable, non-corrupt video files
 * - Passes strict argument arrays only (never shell interpolation) for security
 */
class LiveProtocolRecorder {

    suspend fun recordStream(
        streamUrl: String,
        outputFile: File,
        outputContainer: String = "mp4",
        audioOnly: Boolean = false,
        userAgent: String = "",
        referer: String = "",
        cookieHeader: String = "",
        stopAndSaveRequested: AtomicBoolean = AtomicBoolean(false),
        onBytesDelta: (Long) -> Unit,
        onProgressBytes: (Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val cleanUrl = streamUrl.trim()
        val lower = cleanUrl.lowercase(Locale.US)
        val validScheme = lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtmp://") ||
            lower.startsWith("rtmps://") ||
            lower.startsWith("rtsp://") ||
            lower.startsWith("rtsps://") ||
            lower.startsWith("mms://") ||
            lower.startsWith("mmsh://") ||
            lower.startsWith("srt://") ||
            lower.startsWith("udp://")
        require(validScheme) { "Unsupported stream protocol" }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val ext = outputContainer.lowercase(Locale.US).removePrefix(".").ifBlank {
            if (audioOnly) "m4a" else "mp4"
        }

        val args = mutableListOf(
            "-y",
            "-hide_banner",
            "-loglevel", "error",
            "-probesize", "5000000",
            "-analyzeduration", "5000000"
        )

        if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")) {
            args.addAll(listOf("-rtsp_transport", "tcp"))
        }

        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            args.addAll(listOf("-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5"))
            if (userAgent.isNotBlank()) {
                args.addAll(listOf("-user_agent", userAgent))
            }
            val headerLines = buildString {
                if (referer.isNotBlank()) append("Referer: $referer\r\n")
                if (cookieHeader.isNotBlank()) append("Cookie: $cookieHeader\r\n")
            }
            if (headerLines.isNotBlank()) {
                args.addAll(listOf("-headers", headerLines))
            }
        }

        args.addAll(listOf("-i", cleanUrl))

        if (audioOnly) {
            args.addAll(listOf("-vn", "-c:a", "copy"))
        } else {
            args.addAll(listOf("-c", "copy"))
        }

        when (ext) {
            "mp4", "m4a" -> {
                args.addAll(listOf("-movflags", "+frag_keyframe+empty_moov+faststart"))
                if (lower.contains(".m3u8") || lower.startsWith("rtmp") || lower.startsWith("rtsp") || lower.startsWith("udp")) {
                    args.addAll(listOf("-bsf:a", "aac_adtstoasc"))
                }
                args.addAll(listOf("-f", "mp4"))
            }
            "mkv" -> args.addAll(listOf("-f", "matroska"))
            "webm" -> args.addAll(listOf("-f", "webm"))
            "ts" -> args.addAll(listOf("-f", "mpegts"))
            "opus", "ogg" -> args.addAll(listOf("-f", "ogg"))
            "flac" -> args.addAll(listOf("-f", "flac"))
            "wav" -> args.addAll(listOf("-f", "wav"))
            "mp3" -> args.addAll(listOf("-f", "mp3"))
            else -> args.addAll(listOf("-movflags", "+frag_keyframe+empty_moov+faststart", "-f", "mp4"))
        }

        args.add(outputFile.absolutePath)

        val activeSessionRef = AtomicReference<FFmpegSession?>(null)
        var lastObservedSize = 0L

        val monitorJob = launch(Dispatchers.IO) {
            while (isActive) {
                delay(300L)
                val sizeNow = if (outputFile.exists()) outputFile.length() else 0L
                if (sizeNow > lastObservedSize) {
                    val delta = sizeNow - lastObservedSize
                    lastObservedSize = sizeNow
                    onBytesDelta(delta)
                    onProgressBytes(sizeNow)
                }
            }
        }

        try {
            val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray(), {})
            activeSessionRef.set(session)

            while (session.returnCode == null) {
                if (stopAndSaveRequested.get()) {
                    runCatching { FFmpegKit.cancel(session.sessionId) }
                    delay(250L)
                    break
                }
                delay(180L)
            }

            val finalSize = if (outputFile.exists()) outputFile.length() else 0L
            if (finalSize > lastObservedSize) {
                onBytesDelta(finalSize - lastObservedSize)
                onProgressBytes(finalSize)
                lastObservedSize = finalSize
            }

            if (stopAndSaveRequested.get() && finalSize > 0L) {
                return@withContext finalSize
            }
            if (ReturnCode.isSuccess(session.returnCode) && finalSize > 0L) {
                return@withContext finalSize
            }
            if (ReturnCode.isCancel(session.returnCode)) {
                throw CancellationException("Stream recording stopped")
            }

            // Fallback without aac_adtstoasc if stream already has ASC or non-AAC audio (e.g., Opus/MP3)
            if (args.contains("aac_adtstoasc")) {
                if (outputFile.exists()) outputFile.delete()
                lastObservedSize = 0L
                onProgressBytes(0L)
                val fallbackArgs = args.toMutableList().apply {
                    val idx = indexOf("-bsf:a")
                    if (idx >= 0 && idx + 1 < size) {
                        removeAt(idx + 1)
                        removeAt(idx)
                    }
                }
                val retrySession = FFmpegKit.executeWithArgumentsAsync(fallbackArgs.toTypedArray(), {})
                activeSessionRef.set(retrySession)
                while (retrySession.returnCode == null) {
                    if (stopAndSaveRequested.get()) {
                        runCatching { FFmpegKit.cancel(retrySession.sessionId) }
                        delay(250L)
                        break
                    }
                    delay(180L)
                }
                val retrySize = if (outputFile.exists()) outputFile.length() else 0L
                if ((stopAndSaveRequested.get() || ReturnCode.isSuccess(retrySession.returnCode)) && retrySize > 0L) {
                    if (retrySize > lastObservedSize) onBytesDelta(retrySize - lastObservedSize)
                    onProgressBytes(retrySize)
                    return@withContext retrySize
                }
            }

            val logHint = session.failStackTrace?.take(120)
                ?: session.allLogsAsString?.lines()?.lastOrNull { it.isNotBlank() }?.take(140)
                ?: "Unable to capture stream"
            throw IllegalStateException("Protocol capture failed: $logHint")
        } catch (ce: CancellationException) {
            activeSessionRef.get()?.let { sess ->
                runCatching { FFmpegKit.cancel(sess.sessionId) }
            }
            throw ce
        } finally {
            monitorJob.cancel()
        }
    }
}
