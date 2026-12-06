package dev.velox.downloader.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class MediaCodecDetails(
    val videoCodec: String = "",
    val audioCodec: String = "",
    val resolutionLabel: String = "",
    val durationSeconds: Double = -1.0,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val audioChannels: Int = 0,
    val sampleRateHz: Int = 0,
    val bitrateBps: Long = 0L,
    val containerFormat: String = "",
    val isHdr: Boolean = false
) {
    val hasAnyInfo: Boolean
        get() = videoCodec.isNotBlank() || audioCodec.isNotBlank() || resolutionLabel.isNotBlank() || durationSeconds > 0.0

    val qualityBadge: String
        get() = buildString {
            val h = height
            val resTier = when {
                h >= 4320 -> "8K"
                h >= 2160 -> "4K"
                h >= 1440 -> "1440p"
                h >= 1080 -> "1080p"
                h >= 720 -> "720p"
                h >= 480 -> "480p"
                h > 0 -> "${h}p"
                else -> ""
            }
            if (resTier.isNotBlank()) {
                append(resTier)
                if (fps >= 50f) append("${fps.roundToInt()}")
                if (isHdr) append(" HDR")
            } else if (audioCodec.isNotBlank()) {
                append(audioCodec)
                if (sampleRateHz >= 48_000) append(" ${sampleRateHz / 1000}kHz")
            }
        }

    val bitrateLabel: String
        get() = when {
            bitrateBps >= 1_000_000L -> String.format(Locale.US, "%.1f Mbps", bitrateBps / 1_000_000.0)
            bitrateBps >= 1_000L -> "${bitrateBps / 1_000L} kbps"
            else -> ""
        }
}

/**
 * Dual-Engine Media Inspector (Android 15 MediaExtractor + FFprobeKit Fallback):
 * - Fast native header read for MP4/M4A/WebM/MP3/FLAC
 * - Deep FFprobeKit JSON analysis for MKV, AVI, FLV, MPEG-TS, AV1, 10-bit HDR, bitrates,
 *   and remote HTTP media streams where MediaExtractor lacks full container metadata
 */
object MediaInspector {

    private val probeableExtensions = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "3gp", "ts", "m2ts", "avi", "flv", "wmv",
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "alac", "wma"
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
            codecsStr.contains("hvc1") || codecsStr.contains("hev1") -> "HEVC / H.265"
            codecsStr.contains("vp09") || codecsStr.contains("vp9") -> "VP9"
            codecsStr.contains("vp8") -> "VP8"
            codecsStr.contains("avc1") || codecsStr.contains("avc3") -> "H.264 / AVC"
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
     * Inspects a remote HTTP/HTTPS direct media URL with strict timeout so UI stays snappy.
     * Uses Android 15 MediaExtractor first and falls back to FFprobeKit for rich codec/bitrate/HDR info.
     */
    suspend fun inspectRemoteMedia(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        timeoutMs: Long = 4_200L
    ): MediaCodecDetails = withContext(Dispatchers.IO) {
        val lower = url.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return@withContext MediaCodecDetails()
        }
        withTimeoutOrNull(timeoutMs) {
            val nativeDetails = runNativeRemote(url, userAgent, referer, cookieHeader)
            if (nativeDetails.hasAnyInfo && (nativeDetails.width > 0 || nativeDetails.bitrateBps > 0L || nativeDetails.audioCodec.isNotBlank())) {
                return@withTimeoutOrNull nativeDetails
            }
            val ffprobeDetails = runFfprobe(
                target = url,
                userAgent = userAgent,
                referer = referer,
                cookieHeader = cookieHeader,
                isRemote = true
            )
            mergeDetails(nativeDetails, ffprobeDetails)
        } ?: MediaCodecDetails()
    }

    /**
     * Inspects a downloaded local media file immediately on disk.
     */
    suspend fun inspectLocalFile(file: File): MediaCodecDetails = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) return@withContext MediaCodecDetails()
        val nativeDetails = run {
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
        val ffprobeDetails = withTimeoutOrNull(2_500L) {
            runFfprobe(target = file.absolutePath, userAgent = "", referer = "", cookieHeader = "", isRemote = false)
        } ?: MediaCodecDetails()
        mergeDetails(nativeDetails, ffprobeDetails)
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

    private fun runNativeRemote(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): MediaCodecDetails {
        val extractor = MediaExtractor()
        return try {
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
    }

    private suspend fun runFfprobe(
        target: String,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        isRemote: Boolean
    ): MediaCodecDetails {
        return runCatching {
            val args = mutableListOf(
                "-v", "quiet",
                "-print_format", "json",
                "-show_format",
                "-show_streams"
            )
            if (isRemote) {
                args.addAll(listOf("-probesize", "2000000", "-analyzeduration", "2000000"))
                if (userAgent.isNotBlank()) {
                    args.addAll(listOf("-user_agent", userAgent))
                }
                val headers = buildString {
                    if (referer.isNotBlank()) append("Referer: $referer\r\n")
                    if (cookieHeader.isNotBlank()) append("Cookie: $cookieHeader\r\n")
                }
                if (headers.isNotBlank()) {
                    args.addAll(listOf("-headers", headers))
                }
            }
            args.add(target)

            val session = suspendCancellableCoroutine { cont ->
                val activeSession = FFprobeKit.executeWithArgumentsAsync(args.toTypedArray()) { completed ->
                    if (cont.isActive) cont.resume(completed)
                }
                cont.invokeOnCancellation {
                    runCatching { FFmpegKit.cancel(activeSession.sessionId) }
                }
            }
            if (!ReturnCode.isSuccess(session.returnCode)) return MediaCodecDetails()
            val raw = session.output?.trim().orEmpty()
            val jsonStart = raw.indexOf('{')
            if (jsonStart < 0) return MediaCodecDetails()
            val root = JSONObject(raw.substring(jsonStart))

            var videoCodec = ""
            var audioCodec = ""
            var width = 0
            var height = 0
            var fps = 0f
            var channels = 0
            var sampleRate = 0
            var isHdr = false
            var durationSec = -1.0
            var bitrateBps = 0L
            var containerFmt = ""

            root.optJSONObject("format")?.let { fmtObj ->
                durationSec = fmtObj.optString("duration").toDoubleOrNull() ?: -1.0
                bitrateBps = fmtObj.optString("bit_rate").toLongOrNull() ?: 0L
                val fmtName = fmtObj.optString("format_name").lowercase(Locale.US)
                containerFmt = when {
                    fmtName.contains("matroska") -> "MKV"
                    fmtName.contains("webm") -> "WebM"
                    fmtName.contains("mp4") || fmtName.contains("mov") -> "MP4"
                    fmtName.contains("mpegts") -> "MPEG-TS"
                    fmtName.contains("flac") -> "FLAC"
                    fmtName.contains("ogg") -> "OGG / Opus"
                    fmtName.contains("mp3") -> "MP3"
                    fmtName.contains("wav") -> "WAV"
                    fmtName.contains("avi") -> "AVI"
                    fmtName.contains("flv") -> "FLV"
                    else -> fmtName.substringBefore(',').uppercase(Locale.US)
                }
            }

            val streams = root.optJSONArray("streams")
            if (streams != null) {
                for (i in 0 until streams.length()) {
                    val s = streams.optJSONObject(i) ?: continue
                    val type = s.optString("codec_type").lowercase(Locale.US)
                    val codecName = s.optString("codec_name").lowercase(Locale.US)
                    if (type == "video" && videoCodec.isBlank() && codecName != "mjpeg" && codecName != "png") {
                        videoCodec = friendlyVideoCodec(codecName)
                        width = s.optInt("width", 0)
                        height = s.optInt("height", 0)
                        fps = parseFrameRate(s.optString("avg_frame_rate").ifBlank { s.optString("r_frame_rate") })
                        val pixFmt = s.optString("pix_fmt").lowercase(Locale.US)
                        val colorTransfer = s.optString("color_transfer").lowercase(Locale.US)
                        isHdr = pixFmt.contains("10le") || pixFmt.contains("10be") ||
                            colorTransfer.contains("smpte2084") || colorTransfer.contains("arib-std-b67")
                        if (durationSec <= 0.0) {
                            durationSec = s.optString("duration").toDoubleOrNull() ?: -1.0
                        }
                        if (bitrateBps <= 0L) {
                            bitrateBps = s.optString("bit_rate").toLongOrNull() ?: 0L
                        }
                    } else if (type == "audio" && audioCodec.isBlank()) {
                        audioCodec = friendlyAudioCodec(codecName)
                        channels = s.optInt("channels", 0)
                        sampleRate = s.optString("sample_rate").toIntOrNull() ?: 0
                        if (durationSec <= 0.0) {
                            durationSec = s.optString("duration").toDoubleOrNull() ?: -1.0
                        }
                        if (bitrateBps <= 0L) {
                            bitrateBps = s.optString("bit_rate").toLongOrNull() ?: 0L
                        }
                    }
                }
            }

            val resLabel = buildString {
                if (width > 0 && height > 0) {
                    append("${width}×${height}")
                    if (fps >= 23.5f) append(" • ${fps.roundToInt()}fps")
                    if (isHdr) append(" HDR")
                }
            }
            val audioBadge = buildString {
                if (audioCodec.isNotBlank()) {
                    append(audioCodec)
                    if (channels >= 6) append(" 5.1")
                    else if (channels == 2) append(" Stereo")
                }
            }

            MediaCodecDetails(
                videoCodec = videoCodec,
                audioCodec = audioBadge,
                resolutionLabel = resLabel,
                durationSeconds = durationSec,
                width = width,
                height = height,
                fps = fps,
                audioChannels = channels,
                sampleRateHz = sampleRate,
                bitrateBps = bitrateBps,
                containerFormat = containerFmt,
                isHdr = isHdr
            )
        }.getOrDefault(MediaCodecDetails())
    }

    private fun parseFrameRate(raw: String): Float {
        if (raw.isBlank() || raw == "0/0") return 0f
        return if (raw.contains('/')) {
            val parts = raw.split('/')
            val num = parts.getOrNull(0)?.toFloatOrNull() ?: 0f
            val den = parts.getOrNull(1)?.toFloatOrNull() ?: 1f
            if (den > 0f) (num / den).coerceIn(0f, 240f) else 0f
        } else {
            raw.toFloatOrNull()?.coerceIn(0f, 240f) ?: 0f
        }
    }

    private fun mergeDetails(primary: MediaCodecDetails, secondary: MediaCodecDetails): MediaCodecDetails {
        if (!primary.hasAnyInfo) return secondary
        if (!secondary.hasAnyInfo) return primary
        val w = if (primary.width > 0) primary.width else secondary.width
        val h = if (primary.height > 0) primary.height else secondary.height
        val f = if (primary.fps > 0f) primary.fps else secondary.fps
        val hdr = primary.isHdr || secondary.isHdr
        val resLabel = buildString {
            if (w > 0 && h > 0) {
                append("${w}×${h}")
                if (f >= 23.5f) append(" • ${f.roundToInt()}fps")
                if (hdr) append(" HDR")
            }
        }.ifBlank { primary.resolutionLabel.ifBlank { secondary.resolutionLabel } }

        return MediaCodecDetails(
            videoCodec = primary.videoCodec.ifBlank { secondary.videoCodec },
            audioCodec = primary.audioCodec.ifBlank { secondary.audioCodec },
            resolutionLabel = resLabel,
            durationSeconds = if (primary.durationSeconds > 0.0) primary.durationSeconds else secondary.durationSeconds,
            width = w,
            height = h,
            fps = f,
            audioChannels = if (primary.audioChannels > 0) primary.audioChannels else secondary.audioChannels,
            sampleRateHz = if (primary.sampleRateHz > 0) primary.sampleRateHz else secondary.sampleRateHz,
            bitrateBps = if (primary.bitrateBps > 0L) primary.bitrateBps else secondary.bitrateBps,
            containerFormat = primary.containerFormat.ifBlank { secondary.containerFormat },
            isHdr = hdr
        )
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
        var bitrateBps = 0L

        for (i in 0 until extractor.trackCount) {
            val fmt = runCatching { extractor.getTrackFormat(i) }.getOrNull() ?: continue
            val mime = fmt.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.US).orEmpty()
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                val d = runCatching { fmt.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                if (d > durationUs) durationUs = d
            }
            if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                val br = runCatching { fmt.getInteger(MediaFormat.KEY_BIT_RATE).toLong() }.getOrDefault(0L)
                if (br > 0L) bitrateBps += br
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
                if (fps >= 23.5f) append(" • ${fps.roundToInt()}fps")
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
            sampleRateHz = sampleRate,
            bitrateBps = bitrateBps
        )
    }

    private fun friendlyVideoCodec(mime: String): String = when {
        mime.contains("av01") || mime.contains("av1") -> "AV1"
        mime.contains("hevc") || mime.contains("h265") -> "HEVC / H.265"
        mime.contains("vp9") -> "VP9"
        mime.contains("vp8") -> "VP8"
        mime.contains("avc") || mime.contains("h264") -> "H.264 / AVC"
        mime.contains("mp4v") || mime.contains("mpeg4") -> "MPEG-4"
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
        mime.contains("alac") -> "ALAC"
        mime.contains("pcm") || mime.contains("raw") -> "PCM"
        else -> mime.substringAfter('/').uppercase(Locale.US)
    }
}
