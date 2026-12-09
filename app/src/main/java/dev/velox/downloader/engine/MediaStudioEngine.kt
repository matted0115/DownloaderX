package dev.velox.downloader.engine

import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.VideoCompressPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Modular Post-Download FFmpeg Media Studio Engine:
 * - Lossless Audio Extraction (M4A / FLAC / Opus / WAV)
 * - Lossless MP4 Remux (+faststart)
 * - Lossless Video Mute (Strip Audio)
 * - Lossless Clip Trimmer (Video & Audio)
 * - Palette-Optimized Animated GIF Export
 * - High-Resolution Video Frame PNG Snapshot Export
 * - Local Media Codec / HDR / Bitrate Inspector
 */
class MediaStudioEngine(
    private val dao: VeloxDao,
    private val storage: StorageHelper,
    private val mediaMuxer: MediaMuxerEngine,
    private val mediaInspector: MediaInspector
) {

    suspend fun inspectLocalMediaDetails(taskId: Long): MediaCodecDetails = withContext(Dispatchers.IO) {
        val task = dao.getTaskById(taskId) ?: return@withContext MediaCodecDetails()
        if (task.status != DownloadStatus.COMPLETED) return@withContext MediaCodecDetails()
        runCatching {
            storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { file ->
                mediaInspector.inspectLocalFile(file)
            }
        }.getOrDefault(MediaCodecDetails())
    }

    suspend fun extractAudioFromTask(
        taskId: Long,
        outputFormat: String = "m4a",
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before extracting audio" }

            val ext = outputFormat.lowercase(Locale.US).removePrefix(".").let {
                if (it in setOf("m4a", "mp3", "flac", "opus", "wav")) it else "m4a"
            }
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "flac" -> "audio/flac"
                "opus" -> "audio/ogg"
                "wav" -> "audio/wav"
                else -> "audio/mp4"
            }
            val stem = task.fileName.substringBeforeLast('.').ifBlank { "audio" }
            val outName = storage.resolveUniqueFileName("${stem}_audio.$ext")
            val outFile = storage.confinedTargetFile(outName)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.extractAudio(srcFile, outFile, ext, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, mime, exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = DownloadCategory.AUDIO,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = mime,
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun remuxTaskToMp4(
        taskId: Long,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before remuxing" }

            val stem = task.fileName.substringBeforeLast('.').ifBlank { "video" }
            val outName = storage.resolveUniqueFileName("${stem}_remux.mp4")
            val outFile = storage.confinedTargetFile(outName)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.remuxToContainer(srcFile, outFile, "mp4", taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, "video/mp4", exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = DownloadCategory.VIDEO,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = "video/mp4",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun muteVideoTask(
        taskId: Long,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish first" }

            val ext = task.fileName.substringAfterLast('.', "mp4").lowercase(Locale.US)
                .takeIf { it in setOf("mp4", "mkv", "webm", "mov") } ?: "mp4"
            val stem = task.fileName.substringBeforeLast('.').ifBlank { "video" }
            val outName = storage.resolveUniqueFileName("${stem}_muted.$ext")
            val outFile = storage.confinedTargetFile(outName)
            val mime = storage.resolveCleanMimeType(outName, "video/$ext")

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.stripAudioFromVideo(srcFile, outFile, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, mime, exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = DownloadCategory.VIDEO,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = mime,
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun trimMediaTask(
        taskId: Long,
        startSec: Double,
        endSec: Double,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before trimming" }
            require(endSec > startSec + 0.4) { "Select at least 0.5 seconds to trim" }

            val ext = task.fileName.substringAfterLast('.', "mp4").lowercase(Locale.US)
                .takeIf { it in setOf("mp4", "mkv", "webm", "mov", "m4a", "flac", "opus", "wav", "mp3") } ?: "mp4"
            val stem = task.fileName.substringBeforeLast('.').ifBlank { "clip" }
            val outName = storage.resolveUniqueFileName("${stem}_clip_${startSec.toInt()}s-${endSec.toInt()}s.$ext")
            val outFile = storage.confinedTargetFile(outName)
            val mime = storage.resolveCleanMimeType(outName, task.mimeType)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.trimMediaLossless(srcFile, outFile, startSec, endSec, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, mime, exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = task.category,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = mime,
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun exportAnimatedGifFromTask(
        taskId: Long,
        startSec: Double,
        durationSec: Double,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before exporting GIF" }

            val stem = task.fileName.substringBeforeLast('.').ifBlank { "clip" }
            val outName = storage.resolveUniqueFileName("${stem}_${startSec.toInt()}s.gif")
            val outFile = storage.confinedTargetFile(outName)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.exportAnimatedGif(srcFile, outFile, startSec, durationSec, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, "image/gif", exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = DownloadCategory.IMAGE,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = "image/gif",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun captureVideoFrameSnapshot(
        taskId: Long,
        timestampSec: Double,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before capturing a frame" }

            val stem = task.fileName.substringBeforeLast('.').ifBlank { "frame" }
            val outName = storage.resolveUniqueFileName("${stem}_frame_${timestampSec.toInt()}s.png")
            val outFile = storage.confinedTargetFile(outName)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.captureVideoFrame(srcFile, outFile, timestampSec, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, "image/png", exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = DownloadCategory.IMAGE,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = "image/png",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun compressVideoTask(
        taskId: Long,
        preset: VideoCompressPreset,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before compressing video" }

            val stem = task.fileName.substringBeforeLast('.').ifBlank { "video" }
            val tag = "${preset.maxHeight}p"
            val outName = storage.resolveUniqueFileName("${stem}_$tag.mp4")
            val outFile = storage.confinedTargetFile(outName)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.compressVideo(srcFile, outFile, preset, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, "video/mp4", exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = DownloadCategory.VIDEO,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = "video/mp4",
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }

    suspend fun normalizeAudioTask(
        taskId: Long,
        exportToPublicDownloads: Boolean
    ): Result<DownloadTaskEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val task = dao.getTaskById(taskId) ?: error("Task not found")
            require(task.status == DownloadStatus.COMPLETED) { "Download must finish before normalizing audio" }

            val keepVideo = task.category == DownloadCategory.VIDEO
            val ext = if (keepVideo) "mp4" else "m4a"
            val mime = if (keepVideo) "video/mp4" else "audio/mp4"
            val stem = task.fileName.substringBeforeLast('.').ifBlank { "media" }
            val outName = storage.resolveUniqueFileName("${stem}_normalized.$ext")
            val outFile = storage.confinedTargetFile(outName)

            val bytes = storage.withReadableLocalFile(task.savePath, task.mediaStoreUri, task.fileName) { srcFile ->
                mediaMuxer.normalizeAudio(srcFile, outFile, keepVideo = keepVideo, taskId = 0L)
            }
            val (finalPath, mediaUri) = storage.finalizeCompletedFile(outFile, outName, mime, exportToPublicDownloads)

            val entity = DownloadTaskEntity(
                url = task.url,
                finalUrl = task.finalUrl,
                fileName = outName,
                category = if (keepVideo) DownloadCategory.VIDEO else DownloadCategory.AUDIO,
                status = DownloadStatus.COMPLETED,
                totalBytes = bytes,
                downloadedBytes = bytes,
                segmentCount = 1,
                mimeType = mime,
                savePath = finalPath,
                mediaStoreUri = mediaUri,
                completedAt = System.currentTimeMillis()
            )
            entity.copy(id = dao.insertTask(entity))
        }
    }
}
