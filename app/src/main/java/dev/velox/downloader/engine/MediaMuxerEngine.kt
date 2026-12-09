package dev.velox.downloader.engine

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import dev.velox.downloader.data.model.VideoCompressPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * High-Speed Lossless Media Muxer Engine (FFmpeg + Android 15 Native MediaMuxer Fallback):
 * - Always specifies explicit FFmpeg output muxer format (-f) so .veloxpart temp files never fail format detection
 * - Tracks per-task FFmpeg session IDs so pausing/deleting one download never cancels unrelated tasks
 * - Combines separate DASH/HLS video + audio streams with zero re-encoding (-c copy -movflags +faststart)
 * - Remuxes raw MPEG-TS (.ts) and fragmented MP4 (.m4s) into clean, seekable MP4/MKV/WebM files
 * - Extracts audio losslessly into M4A, FLAC, Opus, MP3, or WAV
 */
class MediaMuxerEngine {

    private val activeTaskSessions = ConcurrentHashMap<Long, Long>()

    /**
     * Combines separate video and audio files into a single high-quality container file.
     * Returns the final file size in bytes.
     */
    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        outputContainer: String = "mp4",
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(videoFile.exists() && videoFile.length() > 0L) { "Video stream file is empty" }
        require(audioFile.exists() && audioFile.length() > 0L) { "Audio stream file is empty" }
        outputFile.parentFile?.mkdirs()

        val ext = outputContainer.lowercase(Locale.US).removePrefix(".")
        val muxerFmt = resolveFfmpegFormat(ext)
        val videoPath = videoFile.absolutePath
        val audioPath = audioFile.absolutePath
        val outPath = outputFile.absolutePath

        // 1) Primary FFmpeg lossless stream-copy muxing with explicit -f muxer
        val primaryArgs = when (ext) {
            "webm", "mkv" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", videoPath,
                "-i", audioPath,
                "-map", "0:v:0", "-map", "1:a:0",
                "-c", "copy",
                "-ignore_unknown",
                "-f", muxerFmt,
                outPath
            )
            else -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", videoPath,
                "-i", audioPath,
                "-map", "0:v:0", "-map", "1:a:0",
                "-c", "copy",
                "-ignore_unknown",
                "-strict", "experimental",
                "-movflags", "+faststart",
                "-f", muxerFmt,
                outPath
            )
        }

        if (runFfmpegArgs(primaryArgs, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        // 2) Secondary FFmpeg fallback: copy video losslessly, transcode incompatible audio (e.g. Opus -> AAC for strict MP4)
        if (ext == "mp4") {
            val transcodeAudioArgs = arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", videoPath,
                "-i", audioPath,
                "-map", "0:v:0", "-map", "1:a:0",
                "-c:v", "copy",
                "-c:a", "aac", "-b:a", "256k",
                "-movflags", "+faststart",
                "-f", "mp4",
                outPath
            )
            if (runFfmpegArgs(transcodeAudioArgs, taskId) && outputFile.exists() && outputFile.length() > 0L) {
                return@withContext outputFile.length()
            }
        }

        // 3) Native Android 15 MediaExtractor + MediaMuxer bitstream-copy fallback
        val muxFormat = if (ext == "webm") {
            MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        } else {
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        }
        if (muxWithAndroidNative(videoFile, audioFile, outputFile, muxFormat) && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        throw IllegalStateException("Failed to combine video and audio tracks into .$ext")
    }

    /**
     * Remuxes a single stream (such as concatenated HLS .ts or fMP4 segments) into a clean,
     * seekable container with fast-start moov atom for instant playback in any player.
     */
    suspend fun remuxToContainer(
        inputFile: File,
        outputFile: File,
        outputContainer: String = "mp4",
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        outputFile.parentFile?.mkdirs()

        val ext = outputContainer.lowercase(Locale.US).removePrefix(".")
        val muxerFmt = resolveFfmpegFormat(ext)
        val inPath = inputFile.absolutePath
        val outPath = outputFile.absolutePath

        // 1) Try FFmpeg copy with ADTS-to-ASC bitstream filter (ideal for MPEG-TS -> MP4)
        if (ext == "mp4") {
            val tsToMp4Args = arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-map", "0:v?", "-map", "0:a?",
                "-c", "copy",
                "-bsf:a", "aac_adtstoasc",
                "-movflags", "+faststart",
                "-f", "mp4",
                outPath
            )
            if (runFfmpegArgs(tsToMp4Args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
                return@withContext outputFile.length()
            }
        }

        // 2) Standard FFmpeg stream-copy remux (ideal for fMP4 / WebM / MKV / audio containers)
        val genericCopyArgs = if (ext in setOf("mp4", "m4a", "m4v", "mov")) {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-map", "0:v?", "-map", "0:a?",
                "-c", "copy",
                "-strict", "experimental",
                "-movflags", "+faststart",
                "-f", muxerFmt,
                outPath
            )
        } else {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-map", "0:v?", "-map", "0:a?",
                "-c", "copy",
                "-f", muxerFmt,
                outPath
            )
        }
        if (runFfmpegArgs(genericCopyArgs, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        // 3) Native Android MediaExtractor + MediaMuxer remux
        val muxFormat = if (ext == "webm") {
            MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        } else {
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        }
        if (remuxSingleNative(inputFile, outputFile, muxFormat) && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        // 4) Raw fallback so the user never loses their downloaded bytes
        inputFile.copyTo(outputFile, overwrite = true)
        outputFile.length()
    }

    /**
     * Extracts high-quality audio from any video or audio stream into M4A (AAC), FLAC (Lossless),
     * Opus, or WAV using encoders guaranteed available in ffmpeg-kit-min.
     */
    suspend fun extractAudio(
        inputFile: File,
        outputFile: File,
        outputFormat: String = "m4a",
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        outputFile.parentFile?.mkdirs()

        val normalizedExt = when (val raw = outputFormat.lowercase(Locale.US).removePrefix(".")) {
            "m4a", "flac", "opus", "wav", "aac", "mp3" -> raw
            else -> "m4a"
        }
        val muxerFmt = resolveFfmpegFormat(normalizedExt)
        val inPath = inputFile.absolutePath
        val outPath = outputFile.absolutePath

        // 1) Try zero-loss stream-copy first when container supports the original codec
        if (normalizedExt in setOf("m4a", "opus", "aac", "flac", "mp3")) {
            val copyArgs = if (normalizedExt == "m4a") {
                arrayOf(
                    "-y", "-hide_banner", "-loglevel", "error",
                    "-i", inPath,
                    "-vn", "-c:a", "copy",
                    "-movflags", "+faststart",
                    "-f", muxerFmt,
                    outPath
                )
            } else {
                arrayOf(
                    "-y", "-hide_banner", "-loglevel", "error",
                    "-i", inPath,
                    "-vn", "-c:a", "copy",
                    "-f", muxerFmt,
                    outPath
                )
            }
            if (runFfmpegArgs(copyArgs, taskId) && outputFile.exists() && outputFile.length() > 0L) {
                return@withContext outputFile.length()
            }
        }

        // 2) Built-in FFmpeg encoder
        val encodeArgs = when (normalizedExt) {
            "mp3" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "libmp3lame", "-b:a", "320k",
                "-f", "mp3",
                outPath
            )
            "flac" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "flac", "-compression_level", "5",
                "-f", "flac",
                outPath
            )
            "wav" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "pcm_s16le",
                "-f", "wav",
                outPath
            )
            "opus" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "opus", "-strict", "-2", "-b:a", "192k",
                "-f", "ogg",
                outPath
            )
            "aac" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "aac", "-b:a", "256k",
                "-f", "adts",
                outPath
            )
            else -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "aac", "-b:a", "256k",
                "-movflags", "+faststart",
                "-f", "mp4",
                outPath
            )
        }
        if (runFfmpegArgs(encodeArgs, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        // Fallback if libmp3lame isn't compiled into ffmpeg-kit-min: try built-in mp2/aac cleanly
        if (normalizedExt == "mp3") {
            val mp3Fallback = arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "aac", "-b:a", "256k",
                "-movflags", "+faststart",
                "-f", "mp4",
                outPath
            )
            if (runFfmpegArgs(mp3Fallback, taskId) && outputFile.exists() && outputFile.length() > 0L) {
                return@withContext outputFile.length()
            }
        }

        // 3) Native Android MediaMuxer audio-track extraction fallback (for M4A/AAC)
        if (normalizedExt == "m4a" && extractAudioNative(inputFile, outputFile) && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        throw IllegalStateException("Could not extract $normalizedExt audio track from this media file")
    }

    /**
     * Compresses and downscales video using FFmpeg (with automatic MPEG-4 fallback if libx264 is absent)
     * so large recordings shrink cleanly while keeping +faststart streaming seekability.
     */
    suspend fun compressVideo(
        inputFile: File,
        outputFile: File,
        preset: VideoCompressPreset,
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input video file is empty" }
        outputFile.parentFile?.mkdirs()

        val scaleFilter = "scale=-2:'min(${preset.maxHeight},ih)'"
        val h264Args = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", inputFile.absolutePath,
            "-vf", scaleFilter,
            "-c:v", "libx264", "-preset", "veryfast", "-crf", preset.crf.toString(),
            "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", preset.audioBitrate,
            "-movflags", "+faststart",
            "-f", "mp4",
            outputFile.absolutePath
        )
        if (runFfmpegArgs(h264Args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        val mpeg4Quality = when (preset) {
            VideoCompressPreset.BALANCED_1080P -> "5"
            VideoCompressPreset.COMPACT_720P -> "7"
            VideoCompressPreset.SAVER_480P -> "10"
        }
        val mpeg4Args = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", inputFile.absolutePath,
            "-vf", scaleFilter,
            "-c:v", "mpeg4", "-q:v", mpeg4Quality,
            "-c:a", "aac", "-b:a", preset.audioBitrate,
            "-movflags", "+faststart",
            "-f", "mp4",
            outputFile.absolutePath
        )
        if (runFfmpegArgs(mpeg4Args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }
        throw IllegalStateException("Could not compress video with ${preset.label} preset")
    }

    /**
     * Normalizes audio loudness to broadcast EBU R128 (-14 LUFS) using FFmpeg loudnorm filter
     * while stream-copying any video track untouched when present.
     */
    suspend fun normalizeAudio(
        inputFile: File,
        outputFile: File,
        keepVideo: Boolean,
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        outputFile.parentFile?.mkdirs()

        val args = if (keepVideo) {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inputFile.absolutePath,
                "-c:v", "copy",
                "-af", "loudnorm=I=-14:TP=-1.5:LRA=11",
                "-c:a", "aac", "-b:a", "256k",
                "-movflags", "+faststart",
                "-f", "mp4",
                outputFile.absolutePath
            )
        } else {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inputFile.absolutePath,
                "-vn",
                "-af", "loudnorm=I=-14:TP=-1.5:LRA=11",
                "-c:a", "aac", "-b:a", "256k",
                "-movflags", "+faststart",
                "-f", "mp4",
                outputFile.absolutePath
            )
        }
        if (runFfmpegArgs(args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }
        throw IllegalStateException("Could not normalize audio loudness on this media file")
    }

    /**
     * Losslessly removes the audio track from any video (-an -c:v copy -movflags +faststart)
     * in milliseconds with zero video quality loss.
     */
    suspend fun stripAudioFromVideo(
        inputFile: File,
        outputFile: File,
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input video file is empty" }
        outputFile.parentFile?.mkdirs()

        val ext = outputFile.extension.lowercase(Locale.US).ifBlank { "mp4" }
        val muxerFmt = resolveFfmpegFormat(ext)
        val args = if (ext in setOf("mp4", "m4v", "mov")) {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inputFile.absolutePath,
                "-an", "-c:v", "copy",
                "-movflags", "+faststart",
                "-f", muxerFmt,
                outputFile.absolutePath
            )
        } else {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inputFile.absolutePath,
                "-an", "-c:v", "copy",
                "-f", muxerFmt,
                outputFile.absolutePath
            )
        }
        if (runFfmpegArgs(args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }
        throw IllegalStateException("Could not remove audio track from this video container")
    }

    /**
     * Losslessly trims any video or audio file between [startSeconds] and [endSeconds]
     * using stream copy (-c copy -avoid_negative_ts make_zero) in milliseconds.
     */
    suspend fun trimMediaLossless(
        inputFile: File,
        outputFile: File,
        startSeconds: Double,
        endSeconds: Double,
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        val safeStart = startSeconds.coerceAtLeast(0.0)
        val duration = (endSeconds - safeStart).coerceAtLeast(0.5)
        outputFile.parentFile?.mkdirs()

        val ext = outputFile.extension.lowercase(Locale.US).ifBlank { "mp4" }
        val muxerFmt = resolveFfmpegFormat(ext)
        val startStr = String.format(Locale.US, "%.2f", safeStart)
        val durStr = String.format(Locale.US, "%.2f", duration)

        val fastArgs = if (ext in setOf("mp4", "m4a", "m4v", "mov")) {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-ss", startStr,
                "-i", inputFile.absolutePath,
                "-t", durStr,
                "-c", "copy",
                "-avoid_negative_ts", "make_zero",
                "-movflags", "+faststart",
                "-f", muxerFmt,
                outputFile.absolutePath
            )
        } else {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-ss", startStr,
                "-i", inputFile.absolutePath,
                "-t", durStr,
                "-c", "copy",
                "-avoid_negative_ts", "make_zero",
                "-f", muxerFmt,
                outputFile.absolutePath
            )
        }
        if (runFfmpegArgs(fastArgs, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }
        throw IllegalStateException("Could not trim this media container losslessly")
    }

    /**
     * Converts a video clip (up to 15 seconds) into a crisp, palette-optimized animated GIF
     * using FFmpeg's built-in palettegen + paletteuse filtergraph.
     */
    suspend fun exportAnimatedGif(
        inputFile: File,
        outputFile: File,
        startSeconds: Double,
        durationSeconds: Double,
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input video file is empty" }
        val safeStart = startSeconds.coerceAtLeast(0.0)
        val safeDuration = durationSeconds.coerceIn(0.5, 15.0)
        outputFile.parentFile?.mkdirs()

        val startStr = String.format(Locale.US, "%.2f", safeStart)
        val durStr = String.format(Locale.US, "%.2f", safeDuration)
        val filterGraph = "fps=14,scale=480:-1:flags=lanczos,split[s0][s1];[s0]palettegen=max_colors=128[p];[s1][p]paletteuse=dither=bayer"

        val args = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-ss", startStr,
            "-t", durStr,
            "-i", inputFile.absolutePath,
            "-vf", filterGraph,
            "-loop", "0",
            "-f", "gif",
            outputFile.absolutePath
        )
        if (runFfmpegArgs(args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }
        throw IllegalStateException("Could not render animated GIF from this video")
    }

    /**
     * Captures a full-resolution lossless PNG frame snapshot at [timestampSec].
     * Uses FFmpeg first and seamlessly falls back to Android 15 hardware MediaMetadataRetriever.
     */
    suspend fun captureVideoFrame(
        inputFile: File,
        outputFile: File,
        timestampSec: Double,
        taskId: Long = 0L
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input video file is empty" }
        val safeTs = timestampSec.coerceAtLeast(0.0)
        outputFile.parentFile?.mkdirs()

        val tsStr = String.format(Locale.US, "%.2f", safeTs)
        val args = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-ss", tsStr,
            "-i", inputFile.absolutePath,
            "-frames:v", "1",
            "-f", "image2",
            "-c:v", "png",
            outputFile.absolutePath
        )
        if (runFfmpegArgs(args, taskId) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        // Hardware fallback via Android MediaMetadataRetriever
        val retriever = MediaMetadataRetriever()
        var bitmap: Bitmap? = null
        try {
            retriever.setDataSource(inputFile.absolutePath)
            val timeUs = (safeTs * 1_000_000.0).toLong()
            bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (bitmap != null) {
                FileOutputStream(outputFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (outputFile.exists() && outputFile.length() > 0L) {
                    return@withContext outputFile.length()
                }
            }
        } finally {
            bitmap?.recycle()
            runCatching { retriever.release() }
        }

        throw IllegalStateException("Could not extract PNG video frame at ${tsStr}s")
    }

    /**
     * Cancels ONLY the active FFmpeg session belonging to [taskId] without disturbing other tasks.
     */
    fun cancelTask(taskId: Long) {
        val sessionId = activeTaskSessions.remove(taskId) ?: return
        runCatching { FFmpegKit.cancel(sessionId) }
    }

    fun cancelAllActive() {
        val ids = activeTaskSessions.values.toList()
        activeTaskSessions.clear()
        ids.forEach { sid -> runCatching { FFmpegKit.cancel(sid) } }
        runCatching { FFmpegKit.cancel() }
    }

    private suspend fun runFfmpegArgs(args: Array<String>, taskId: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val session = runCatching {
                FFmpegKit.executeWithArgumentsAsync(args) { completed ->
                    if (taskId > 0L) {
                        activeTaskSessions.remove(taskId, completed.sessionId)
                    }
                    if (cont.isActive) {
                        cont.resume(ReturnCode.isSuccess(completed.returnCode))
                    }
                }
            }.getOrNull()

            if (session == null) {
                if (cont.isActive) cont.resume(false)
                return@suspendCancellableCoroutine
            }
            if (taskId > 0L) {
                activeTaskSessions[taskId] = session.sessionId
            }
            cont.invokeOnCancellation {
                if (taskId > 0L) {
                    activeTaskSessions.remove(taskId, session.sessionId)
                }
                runCatching { FFmpegKit.cancel(session.sessionId) }
            }
        }

    private fun resolveFfmpegFormat(ext: String): String = when (ext.lowercase(Locale.US)) {
        "mp4", "m4v", "m4a", "mov" -> "mp4"
        "mkv" -> "matroska"
        "webm" -> "webm"
        "ts", "m2ts" -> "mpegts"
        "flac" -> "flac"
        "opus", "ogg" -> "ogg"
        "wav" -> "wav"
        "mp3" -> "mp3"
        "aac" -> "adts"
        "gif" -> "gif"
        else -> "mp4"
    }

    private fun muxWithAndroidNative(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        muxFormat: Int
    ): Boolean {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        return try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIdx = findTrackByPrefix(videoExtractor, "video/")
            val audioTrackIdx = findTrackByPrefix(audioExtractor, "audio/")
            if (videoTrackIdx < 0 || audioTrackIdx < 0) return false

            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, muxFormat)
            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            started = true

            copyTrackSamples(videoExtractor, muxer, outVideoTrack, videoFormat)
            copyTrackSamples(audioExtractor, muxer, outAudioTrack, audioFormat)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun remuxSingleNative(
        inputFile: File,
        outputFile: File,
        muxFormat: Int
    ): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, muxFormat)

            val trackMap = LinkedHashMap<Int, Int>()
            var maxBufferSize = 1024 * 1024
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackMap[i] = muxer.addTrack(fmt)
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufferSize = maxOf(maxBufferSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }
            if (trackMap.isEmpty()) return false

            muxer.start()
            started = true
            val buffer = ByteBuffer.allocate(maxBufferSize.coerceIn(512 * 1024, 4 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            while (true) {
                val srcTrack = extractor.sampleTrackIndex
                if (srcTrack < 0) break
                val dstTrack = trackMap[srcTrack]
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (dstTrack != null) {
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                    info.flags = mapSampleFlags(extractor.sampleFlags)
                    muxer.writeSampleData(dstTrack, buffer, info)
                }
                extractor.advance()
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun extractAudioNative(inputFile: File, outputFile: File): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            val audioTrack = findTrackByPrefix(extractor, "audio/")
            if (audioTrack < 0) return false
            extractor.selectTrack(audioTrack)
            val format = extractor.getTrackFormat(audioTrack)
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(format)
            muxer.start()
            started = true
            copyTrackSamples(extractor, muxer, outTrack, format)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun findTrackByPrefix(extractor: MediaExtractor, prefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun copyTrackSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        dstTrack: Int,
        format: MediaFormat
    ) {
        val maxInput = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else {
            1024 * 1024
        }
        val buffer = ByteBuffer.allocate(maxInput.coerceIn(512 * 1024, 4 * 1024 * 1024))
        val info = MediaCodec.BufferInfo()
        var lastPts = 0L
        while (true) {
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            val pts = extractor.sampleTime.let { if (it < 0L) lastPts else it }
            lastPts = pts
            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = pts
            info.flags = mapSampleFlags(extractor.sampleFlags)
            muxer.writeSampleData(dstTrack, buffer, info)
            extractor.advance()
        }
    }

    private fun mapSampleFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }
}
