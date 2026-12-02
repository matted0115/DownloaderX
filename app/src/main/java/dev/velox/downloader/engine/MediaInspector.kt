package dev.velox.downloader.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

data class MediaCodecDetails(
    val videoCodec: String = "",
    val audioCodec: String = "",
    val resolutionLabel: String = "",
    val durationSeconds: Double = -1.0,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val audioChannels: Int = 0,
    val sampleRateHz: Int = 0
) {
    val hasAnyInfo: Boolean
        get() = videoCodec.isNotBlank() || audioCodec.isNotBlank() || resolutionLabel.isNotBlank() || durationSeconds > 0.0
}

/**
 * Fast native Android 15 MediaExtractor codec & track inspector.
 * Reads only the container header (moov/tracks) for remote direct media URLs or local files
 * so users see exact video codec, audio codec, resolution, frame rate, and duration before downloading.
 */
object MediaInspector {

    private val probeableExtensions = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "3gp", "ts", "m2ts", "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav"
    )

    fun isProbeableMedia(fileName: String, mimeType: String?): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return ext in probeableExtensions || mime.startsWith("video/") || mime.startsWith("audio/")
    }

    /**
     * Parses RFC 6381 `codecs="..."` parameter directly from a Content-Type header if present.
     */
    fun parseCodecsFromContentType(rawContentType: String?): Pair<String, String> {
        if (rawContentType.isNullOrBlank()) return "" to ""
        val match = Regex("""codecs\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE).find(rawContentType)
            ?: return "" to ""
        val codecsStr = match.groupValues[1].lowercase(Locale.US)
        val video = when {
            codecsStr.contains("av01") -> "AV1"
            codecsStr.contains("hvc1") || codecsStr.contains("hev1") -> "HEVC"
            codecsStr.contains("vp09") || codecsStr.contains("vp9") -> "VP9"
            codecsStr.contains("vp8") -> "VP8"
            codecsStr.contains("avc1") || codecsStr.contains("avc3") -> "H.264"
            else -> ""
        }
        val audio = when {
            codecsStr.contains("opus") -> "Opus"
            codecsStr.contains("ec-3") -> "E-AC-3"
            codecsStr.contains("ac-3") -> "AC-3"
            codecsStr.contains("flac") -> "FLAC"
            codecsStr.contains("mp4a") -> "AAC"
            codecsStr.contains("vorbis") -> "Vorbis"
            codecsStr.contains("mp3") -> "MP3"
            else -> ""
        }
        return video to audio
    }

    /**
     * Inspects a remote HTTP/HTTPS direct media URL with a strict 3.5s timeout so UI stays snappy.
     */
    suspend fun inspectRemoteMedia(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        timeoutMs: Long = 3_500L
    ): MediaCodecDetails = withContext(Dispatchers.IO) {
        val lower = url.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return@withContext MediaCodecDetails()
        }
        withTimeoutOrNull(timeoutMs) {
            val extractor = MediaExtractor()
            try {
                val headers = LinkedHashMap<String, String>()
                if (userAgent.isNotBlank()) headers["User-Agent"] = userAgent
                if (referer.isNotBlank()) headers["Referer"] = referer
                if (cookieHeader.isNotBlank()) headers["Cookie"] = cookieHeader
                extractor.setDataSource(url, headers)
                extractDetails(extractor)
            } catch (_: Throwable) {
                MediaCodecDetails()
            } finally {
                runCatching { extractor.release() }
            }
        } ?: MediaCodecDetails()
    }

    /**
     * Inspects a downloaded local media file immediately on disk.
     */
    suspend fun inspectLocalFile(file: File): MediaCodecDetails = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) return@withContext MediaCodecDetails()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            extractDetails(extractor)
        } catch (_: Throwable) {
            MediaCodecDetails()
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Inspects a public MediaStore content:// media file directly via ContentResolver with zero disk copy.
     */
    suspend fun inspectContentUri(context: android.content.Context, uriString: String): MediaCodecDetails = withContext(Dispatchers.IO) {
        if (uriString.isBlank()) return@withContext MediaCodecDetails()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, android.net.Uri.parse(uriString), null)
            extractDetails(extractor)
        } catch (_: Throwable) {
            MediaCodecDetails()
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun extractDetails(extractor: MediaExtractor): MediaCodecDetails {
        var videoCodec = ""
        var audioCodec = ""
        var width = 0
        var height = 0
        var fps = 0f
        var durationUs = 0L
        var channels = 0
        var sampleRate = 0

        for (i in 0 until extractor.trackCount) {
            val fmt = runCatching { extractor.getTrackFormat(i) }.getOrNull() ?: continue
            val mime = fmt.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.US).orEmpty()
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                val d = runCatching { fmt.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                if (d > durationUs) durationUs = d
            }

            if (mime.startsWith("video/") && videoCodec.isBlank()) {
                videoCodec = friendlyVideoCodec(mime)
                if (fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                    width = runCatching { fmt.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(0)
                }
                if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                    height = runCatching { fmt.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(0)
                }
                if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrElse {
                        runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrDefault(0f)
                    }
                }
            } else if (mime.startsWith("audio/") && audioCodec.isBlank()) {
                audioCodec = friendlyAudioCodec(mime)
                if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = runCatching { fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(0)
                }
                if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = runCatching { fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(0)
                }
            }
        }

        val resLabel = buildString {
            if (width > 0 && height > 0) {
                append("${width}×${height}")
                if (fps >= 23.5f) append(" • ${fps.toInt()}fps")
            }
        }

        val audioBadge = buildString {
            if (audioCodec.isNotBlank()) {
                append(audioCodec)
                if (channels >= 6) append(" 5.1")
                else if (channels == 2) append(" Stereo")
            }
        }

        return MediaCodecDetails(
            videoCodec = videoCodec,
            audioCodec = audioBadge,
            resolutionLabel = resLabel,
            durationSeconds = if (durationUs > 0L) durationUs / 1_000_000.0 else -1.0,
            width = width,
            height = height,
            fps = fps,
            audioChannels = channels,
            sampleRateHz = sampleRate
        )
    }

    private fun friendlyVideoCodec(mime: String): String = when {
        mime.contains("av01") || mime.contains("av1") -> "AV1"
        mime.contains("hevc") || mime.contains("h265") -> "HEVC / H.265"
        mime.contains("vp9") -> "VP9"
        mime.contains("vp8") -> "VP8"
        mime.contains("avc") || mime.contains("h264") -> "H.264 / AVC"
        mime.contains("mp4v") -> "MPEG-4"
        mime.contains("mpeg2") -> "MPEG-2"
        else -> mime.substringAfter('/').uppercase(Locale.US)
    }

    private fun friendlyAudioCodec(mime: String): String = when {
        mime.contains("opus") -> "Opus"
        mime.contains("mp4a") || mime.contains("aac") -> "AAC"
        mime.contains("flac") -> "FLAC"
        mime.contains("mpeg") || mime.contains("mp3") -> "MP3"
        mime.contains("vorbis") -> "Vorbis"
        mime.contains("eac3") -> "E-AC-3"
        mime.contains("ac3") -> "AC-3"
        mime.contains("raw") -> "PCM"
        else -> mime.substringAfter('/').uppercase(Locale.US)
    }
}
