package dev.velox.downloader.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * High-Speed Lossless Media Muxer Engine (FFmpeg + Android 15 Native MediaMuxer Fallback):
 * - Combines separate DASH/HLS video + audio streams with zero re-encoding (-c copy -movflags +faststart)
 * - Remuxes raw MPEG-TS (.ts) and fragmented MP4 (.m4s) streams into clean, fully seekable MP4/MKV/WebM files
 * - Extracts audio tracks losslessly into M4A / Opus / MP3
 * - Always passes explicit argument arrays (never shell string interpolation) for safety
 */
class MediaMuxerEngine {

    /**
     * Combines separate video and audio files into a single high-quality container file.
     * Returns the final file size in bytes.
     */
    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        outputContainer: String = "mp4"
    ): Long = withContext(Dispatchers.IO) {
        require(videoFile.exists() && videoFile.length() > 0L) { "Video stream file is empty" }
        require(audioFile.exists() && audioFile.length() > 0L) { "Audio stream file is empty" }
        outputFile.parentFile?.mkdirs()

        val ext = outputContainer.lowercase().removePrefix(".")
        val videoPath = videoFile.absolutePath
        val audioPath = audioFile.absolutePath
        val outPath = outputFile.absolutePath

        // 1) Primary FFmpeg lossless stream-copy muxing
        val primaryArgs = when (ext) {
            "webm", "mkv" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", videoPath,
                "-i", audioPath,
                "-map", "0:v:0", "-map", "1:a:0",
                "-c", "copy",
                outPath
            )
            else -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", videoPath,
                "-i", audioPath,
                "-map", "0:v:0", "-map", "1:a:0",
                "-c", "copy",
                "-strict", "experimental",
                "-movflags", "+faststart",
                outPath
            )
        }

        if (runFfmpegArgs(primaryArgs) && outputFile.exists() && outputFile.length() > 0L) {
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
                outPath
            )
            if (runFfmpegArgs(transcodeAudioArgs) && outputFile.exists() && outputFile.length() > 0L) {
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
        outputContainer: String = "mp4"
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        outputFile.parentFile?.mkdirs()

        val ext = outputContainer.lowercase().removePrefix(".")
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
                outPath
            )
            if (runFfmpegArgs(tsToMp4Args) && outputFile.exists() && outputFile.length() > 0L) {
                return@withContext outputFile.length()
            }
        }

        // 2) Standard FFmpeg stream-copy remux (ideal for fMP4 / WebM / MKV)
        val genericCopyArgs = if (ext == "mp4") {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-map", "0:v?", "-map", "0:a?",
                "-c", "copy",
                "-strict", "experimental",
                "-movflags", "+faststart",
                outPath
            )
        } else {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-map", "0:v?", "-map", "0:a?",
                "-c", "copy",
                outPath
            )
        }
        if (runFfmpegArgs(genericCopyArgs) && outputFile.exists() && outputFile.length() > 0L) {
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
        outputFormat: String = "m4a"
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        outputFile.parentFile?.mkdirs()

        val ext = outputFormat.lowercase().removePrefix(".")
        val inPath = inputFile.absolutePath
        val outPath = outputFile.absolutePath

        // 1) Try zero-loss stream-copy first when container supports the original codec
        if (ext in setOf("m4a", "opus", "aac", "mp3", "flac")) {
            val copyArgs = if (ext == "m4a") {
                arrayOf(
                    "-y", "-hide_banner", "-loglevel", "error",
                    "-i", inPath,
                    "-vn", "-c:a", "copy",
                    "-movflags", "+faststart",
                    outPath
                )
            } else {
                arrayOf(
                    "-y", "-hide_banner", "-loglevel", "error",
                    "-i", inPath,
                    "-vn", "-c:a", "copy",
                    outPath
                )
            }
            if (runFfmpegArgs(copyArgs) && outputFile.exists() && outputFile.length() > 0L) {
                return@withContext outputFile.length()
            }
        }

        // 2) Built-in FFmpeg encoder (100% bundled in ffmpeg-kit-min)
        val encodeArgs = when (ext) {
            "flac" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "flac", "-compression_level", "5",
                outPath
            )
            "wav" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "pcm_s16le",
                outPath
            )
            "opus" -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "opus", "-strict", "-2", "-b:a", "192k",
                outPath
            )
            else -> arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", inPath,
                "-vn", "-c:a", "aac", "-b:a", "256k",
                "-movflags", "+faststart",
                outPath
            )
        }
        if (runFfmpegArgs(encodeArgs) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        // 3) Native Android MediaMuxer audio-track extraction fallback (for M4A/AAC)
        if (ext == "m4a" && extractAudioNative(inputFile, outputFile) && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }

        throw IllegalStateException("Could not extract $ext audio track from this media file")
    }

    /**
     * Losslessly removes the audio track from any video (-an -c:v copy -movflags +faststart)
     * in milliseconds with zero video quality loss.
     */
    suspend fun stripAudioFromVideo(
        inputFile: File,
        outputFile: File
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input video file is empty" }
        outputFile.parentFile?.mkdirs()

        val args = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-i", inputFile.absolutePath,
            "-an", "-c:v", "copy",
            "-movflags", "+faststart",
            outputFile.absolutePath
        )
        if (runFfmpegArgs(args) && outputFile.exists() && outputFile.length() > 0L) {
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
        endSeconds: Double
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input media file is empty" }
        val safeStart = startSeconds.coerceAtLeast(0.0)
        val duration = (endSeconds - safeStart).coerceAtLeast(0.5)
        outputFile.parentFile?.mkdirs()

        val ext = outputFile.extension.lowercase()
        val startStr = String.format(java.util.Locale.US, "%.2f", safeStart)
        val durStr = String.format(java.util.Locale.US, "%.2f", duration)

        val fastArgs = if (ext in setOf("mp4", "m4a", "m4v", "mov")) {
            arrayOf(
                "-y", "-hide_banner", "-loglevel", "error",
                "-ss", startStr,
                "-i", inputFile.absolutePath,
                "-t", durStr,
                "-c", "copy",
                "-avoid_negative_ts", "make_zero",
                "-movflags", "+faststart",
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
                outputFile.absolutePath
            )
        }
        if (runFfmpegArgs(fastArgs) && outputFile.exists() && outputFile.length() > 0L) {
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
        durationSeconds: Double
    ): Long = withContext(Dispatchers.IO) {
        require(inputFile.exists() && inputFile.length() > 0L) { "Input video file is empty" }
        val safeStart = startSeconds.coerceAtLeast(0.0)
        val safeDuration = durationSeconds.coerceIn(0.5, 15.0)
        outputFile.parentFile?.mkdirs()

        val startStr = String.format(java.util.Locale.US, "%.2f", safeStart)
        val durStr = String.format(java.util.Locale.US, "%.2f", safeDuration)
        val filterGraph = "fps=14,scale=480:-1:flags=lanczos,split[s0][s1];[s0]palettegen=max_colors=128[p];[s1][p]paletteuse=dither=bayer"

        val args = arrayOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-ss", startStr,
            "-t", durStr,
            "-i", inputFile.absolutePath,
            "-vf", filterGraph,
            "-loop", "0",
            outputFile.absolutePath
        )
        if (runFfmpegArgs(args) && outputFile.exists() && outputFile.length() > 0L) {
            return@withContext outputFile.length()
        }
        throw IllegalStateException("Could not render animated GIF from this video")
    }

    fun cancelAllActive() {
        runCatching { FFmpegKit.cancel() }
    }

    private fun runFfmpegArgs(args: Array<String>): Boolean {
        return runCatching {
            val session = FFmpegKit.executeWithArguments(args)
            ReturnCode.isSuccess(session.returnCode)
        }.getOrDefault(false)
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
