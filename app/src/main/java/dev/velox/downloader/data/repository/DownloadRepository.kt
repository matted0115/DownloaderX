package dev.velox.downloader.data.repository

import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.ArticleExportOptions
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.DocumentCaptureBundle
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.ExtractedArticle
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.HashAlgorithm
import dev.velox.downloader.data.model.ModelAnalysisResult
import dev.velox.downloader.data.model.ModelConnectionTestResult
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.PdfCompileOptions
import dev.velox.downloader.data.model.PdfInspectionInfo
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.StreamManifestInfo
import dev.velox.downloader.data.model.StreamSelectionSpec
import dev.velox.downloader.data.model.TaskPriority
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.data.model.VideoCompressPreset
import dev.velox.downloader.data.prefs.VeloxPreferences
import dev.velox.downloader.data.prefs.VeloxSettings
import dev.velox.downloader.engine.ArchiveExtractResult
import dev.velox.downloader.engine.ArchiveSummary
import dev.velox.downloader.engine.BatchEnqueueItem
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.MediaCodecDetails
import dev.velox.downloader.engine.NetworkBenchmarkResult
import dev.velox.downloader.engine.NetworkBenchmarkUiState
import dev.velox.downloader.engine.SiteResolutionResult
import dev.velox.downloader.engine.StorageBreakdown
import dev.velox.downloader.engine.StorageCleanupReport
import dev.velox.downloader.engine.VeloxDownloadEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.URI

class DownloadRepository(
    private val dao: VeloxDao,
    private val preferences: VeloxPreferences,
    private val engine: VeloxDownloadEngine
) {
    val allTasks: Flow<List<TaskWithSegments>> = dao.observeAllTasksWithSegments()
    val browserHistory: Flow<List<BrowserHistoryEntity>> = dao.observeBrowserHistory()
    val customModels: Flow<List<CustomModelEntity>> = dao.observeAllCustomModels()
    val settings: Flow<VeloxSettings> = preferences.settingsFlow
    val telemetry: StateFlow<EngineTelemetry> = engine.telemetry
    val webpageCaptureRequests: SharedFlow<String> = engine.webpageCaptureRequests

    suspend fun probeUrl(
        url: String,
        userAgent: String,
        referer: String,
        cookieHeader: String = ""
    ): Result<ProbeResult> = engine.probeUrl(url, userAgent, referer, cookieHeader)

    suspend fun probeBatchUrls(
        urls: List<String>,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Map<String, ProbeResult> = engine.probeBatchUrls(urls, userAgent, referer, cookieHeader)

    suspend fun resolveSmartSource(
        url: String,
        userAgent: String
    ): Result<SiteResolutionResult> = engine.resolveSmartSource(url, userAgent)

    suspend fun inspectStreamManifest(
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<StreamManifestInfo> = engine.inspectStreamManifest(url, userAgent, referer, cookieHeader)

    suspend fun enqueueStreamDownload(
        manifest: StreamManifestInfo,
        selection: StreamSelectionSpec,
        fileName: String,
        segmentCount: Int
    ): Long = engine.enqueueStreamDownload(manifest, selection, fileName, segmentCount)

    suspend fun extractArticleFromUrl(
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<ExtractedArticle> = engine.extractArticleFromUrl(url, userAgent, referer, cookieHeader)

    suspend fun extractArticleFromHtml(
        html: String,
        sourceUrl: String
    ): Result<ExtractedArticle> = engine.extractArticleFromHtml(html, sourceUrl)

    suspend fun exportArticle(
        article: ExtractedArticle,
        options: ArticleExportOptions
    ): Result<DownloadTaskEntity> = engine.exportArticle(article, options)

    suspend fun enqueueDownload(
        url: String,
        explicitFileName: String,
        segmentCount: Int,
        userAgent: String,
        referer: String,
        cookieHeader: String = "",
        expectedChecksum: String = "",
        preProbed: ProbeResult? = null
    ): Long = engine.enqueueDownload(
        url = url,
        explicitFileName = explicitFileName,
        segmentCount = segmentCount,
        userAgent = userAgent,
        referer = referer,
        cookieHeader = cookieHeader,
        expectedChecksum = expectedChecksum,
        preProbed = preProbed
    )

    suspend fun enqueueBatchDownloads(items: List<BatchEnqueueItem>): List<Long> =
        engine.enqueueBatchDownloads(items)

    suspend fun importBlobBytes(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        bytes: ByteArray
    ): Result<Long> = engine.importBlobBytes(fileName, mimeType, sourceUrl, bytes)

    suspend fun importBlobFile(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        tempFile: File
    ): Result<Long> = engine.importBlobFile(fileName, mimeType, sourceUrl, tempFile)

    suspend fun inspectLocalMedia(taskId: Long): MediaCodecDetails = engine.inspectLocalMedia(taskId)

    suspend fun recordBrowserVisit(url: String, title: String) {
        val cleanUrl = url.trim()
        val lower = cleanUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return
        val host = runCatching { URI(cleanUrl).host.orEmpty().removePrefix("www.") }.getOrDefault("")
        val cleanTitle = title.trim().ifBlank { host.ifBlank { cleanUrl } }.take(180)
        dao.recordBrowserVisitAndPrune(
            BrowserHistoryEntity(
                url = cleanUrl,
                title = cleanTitle,
                host = host,
                visitedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteBrowserHistoryEntry(id: Long) = dao.deleteBrowserHistoryEntry(id)
    suspend fun clearBrowserHistory() = dao.clearAllBrowserHistory()

    suspend fun pauseTask(taskId: Long) = engine.pauseTask(taskId)
    suspend fun resumeTask(taskId: Long) = engine.resumeTask(taskId)
    suspend fun retryTask(taskId: Long) = engine.retryTask(taskId)
    suspend fun prioritizeTask(taskId: Long) = engine.prioritizeTask(taskId)
    suspend fun setTaskPriority(taskId: Long, priority: TaskPriority) = engine.setTaskPriority(taskId, priority)
    suspend fun updateTaskMirrors(taskId: Long, mirrors: List<String>): Result<Unit> = engine.updateTaskMirrors(taskId, mirrors)
    suspend fun updateExpectedChecksum(taskId: Long, checksum: String) = engine.updateExpectedChecksum(taskId, checksum)
    suspend fun extractAudioFromTask(taskId: Long, format: String = "m4a"): Result<DownloadTaskEntity> =
        engine.extractAudioFromTask(taskId, format)
    suspend fun remuxTaskToMp4(taskId: Long): Result<DownloadTaskEntity> = engine.remuxTaskToMp4(taskId)
    suspend fun muteVideoTask(taskId: Long): Result<DownloadTaskEntity> = engine.muteVideoTask(taskId)
    suspend fun trimMediaTask(taskId: Long, startSeconds: Double, endSeconds: Double): Result<DownloadTaskEntity> =
        engine.trimMediaTask(taskId, startSeconds, endSeconds)
    suspend fun exportGifFromTask(taskId: Long, startSeconds: Double, durationSeconds: Double): Result<DownloadTaskEntity> =
        engine.exportGifFromTask(taskId, startSeconds, durationSeconds)
    suspend fun captureVideoFrame(taskId: Long, timestampSeconds: Double): Result<DownloadTaskEntity> =
        engine.captureVideoFrame(taskId, timestampSeconds)
    suspend fun compressVideoTask(taskId: Long, preset: VideoCompressPreset): Result<DownloadTaskEntity> =
        engine.compressVideoTask(taskId, preset)
    suspend fun normalizeAudioTask(taskId: Long): Result<DownloadTaskEntity> =
        engine.normalizeAudioTask(taskId)
    suspend fun mergePdfTasks(taskIds: List<Long>): Result<DownloadTaskEntity> =
        engine.mergePdfTasks(taskIds)
    suspend fun zipCompletedTasks(taskIds: List<Long>): Result<DownloadTaskEntity> =
        engine.zipCompletedTasks(taskIds)
    suspend fun runNetworkBenchmark(
        onProgress: (NetworkBenchmarkUiState.Running) -> Unit
    ): Result<NetworkBenchmarkResult> = engine.runNetworkBenchmark(onProgress)
    suspend fun inspectArchiveTask(taskId: Long): ArchiveSummary = engine.inspectArchiveTask(taskId)
    suspend fun extractArchiveTask(taskId: Long): Result<ArchiveExtractResult> = engine.extractArchiveTask(taskId)
    fun stopAndSaveLiveTask(taskId: Long): Boolean = engine.stopAndSaveLiveTask(taskId)
    suspend fun updateTaskUrl(taskId: Long, newUrl: String): Result<Unit> = engine.updateTaskUrl(taskId, newUrl)
    suspend fun renameTask(taskId: Long, newFileName: String): Result<Unit> = engine.renameTask(taskId, newFileName)
    suspend fun deleteTask(taskId: Long, deleteFileFromDisk: Boolean) = engine.deleteTask(taskId, deleteFileFromDisk)
    suspend fun deleteTasks(taskIds: Collection<Long>, deleteFilesFromDisk: Boolean) = engine.deleteTasks(taskIds, deleteFilesFromDisk)
    suspend fun pauseAll() = engine.pauseAll()
    suspend fun resumeAll() = engine.resumeAll()
    suspend fun clearCompleted() = engine.clearCompleted()
    suspend fun clearTempPartFiles(): Int = engine.clearTempPartFiles()
    suspend fun reclaimAppStorage(purgeBrowserData: Boolean = true): StorageCleanupReport =
        engine.reclaimAppStorage(purgeBrowserData)
    suspend fun purgeBrowserStorage(clearCookies: Boolean = true): Long = engine.purgeBrowserStorage(clearCookies)
    suspend fun computeFileSha256(taskId: Long): Result<String> = engine.computeFileSha256(taskId)
    suspend fun computeFileHash(taskId: Long, algorithm: HashAlgorithm? = null): Result<String> =
        engine.computeFileHash(taskId, algorithm)

    fun inspectStorageBreakdown(): StorageBreakdown = engine.inspectStorageBreakdown()
    fun localStorageBytes(): Long = engine.calculateLocalStorageBytes()
    fun availableStorageBytes(): Long = engine.calculateAvailableStorageBytes()

    // PDFBox Studio, Gallery-DL & Multi-Source Custom Models
    suspend fun extractGalleryFromUrl(
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = ""
    ): Result<DocumentCaptureBundle> = engine.extractGalleryFromUrl(url, userAgent, referer, cookieHeader)

    suspend fun buildBundleFromWebScan(
        payloadJson: String,
        htmlSnapshot: String,
        fallbackUrl: String,
        referer: String,
        cookieHeader: String,
        userAgent: String
    ): DocumentCaptureBundle = engine.buildBundleFromWebScan(
        payloadJson = payloadJson,
        htmlSnapshot = htmlSnapshot,
        fallbackUrl = fallbackUrl,
        referer = referer,
        cookieHeader = cookieHeader,
        userAgent = userAgent
    )

    suspend fun compileGalleryToPdf(
        items: List<GalleryItem>,
        options: PdfCompileOptions,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = "",
        onPageProgress: (Int, Int) -> Unit = { _, _ -> }
    ): Result<DownloadTaskEntity> = engine.compileGalleryToPdf(
        items = items,
        options = options,
        userAgent = userAgent,
        referer = referer,
        cookieHeader = cookieHeader,
        onPageProgress = onPageProgress
    )

    suspend fun inspectPdfTask(taskId: Long): PdfInspectionInfo = engine.inspectPdfTask(taskId)
    suspend fun extractPdfTextFromTask(taskId: Long): Result<DownloadTaskEntity> = engine.extractPdfTextFromTask(taskId)
    suspend fun splitPdfTask(taskId: Long, pageRangeExpression: String): Result<DownloadTaskEntity> =
        engine.splitPdfTask(taskId, pageRangeExpression)

    suspend fun saveCustomModel(model: CustomModelEntity): Long {
        val savedId = if (model.id == 0L) {
            dao.insertCustomModel(model)
        } else {
            dao.updateCustomModel(model)
            model.id
        }
        if (model.isDefault) {
            dao.setExclusiveDefaultModel(savedId, model.role)
        }
        return savedId
    }

    suspend fun deleteCustomModel(id: Long) = dao.deleteCustomModel(id)

    suspend fun toggleCustomModelEnabled(model: CustomModelEntity, enabled: Boolean) =
        dao.updateCustomModel(model.copy(isEnabled = enabled))

    suspend fun setDefaultCustomModel(id: Long, role: ModelRole) =
        dao.setExclusiveDefaultModel(id, role)

    suspend fun testCustomModel(model: CustomModelEntity): ModelConnectionTestResult =
        engine.testCustomModel(model)

    suspend fun analyzeWithModel(
        model: CustomModelEntity,
        pageUrl: String,
        pageTitle: String,
        textExcerpt: String,
        detectedSummary: String
    ): Result<ModelAnalysisResult> = engine.analyzeWithModel(
        model = model,
        pageUrl = pageUrl,
        pageTitle = pageTitle,
        textExcerpt = textExcerpt,
        detectedSummary = detectedSummary
    )

    suspend fun exportModelsJson(): String = engine.exportModelsJson()
    suspend fun importModelsJson(rawJson: String): Result<Int> = engine.importModelsJson(rawJson)

    suspend fun setTurboModeEnabled(enabled: Boolean) = preferences.setTurboModeEnabled(enabled)
    suspend fun setDefaultSegments(value: Int) = preferences.setDefaultSegments(value)
    suspend fun setMaxConcurrentTasks(value: Int) = preferences.setMaxConcurrentTasks(value)
    suspend fun setGlobalSpeedLimitKbps(value: Long) = preferences.setGlobalSpeedLimitKbps(value)
    suspend fun setWifiOnly(enabled: Boolean) = preferences.setWifiOnly(enabled)
    suspend fun setPauseOnLowBattery(enabled: Boolean) = preferences.setPauseOnLowBattery(enabled)
    suspend fun setAutoRetry(enabled: Boolean) = preferences.setAutoRetry(enabled)
    suspend fun setWorkStealingEnabled(enabled: Boolean) = preferences.setWorkStealingEnabled(enabled)
    suspend fun setExportToPublicDownloads(enabled: Boolean) = preferences.setExportToPublicDownloads(enabled)
    suspend fun setBufferSizeKb(value: Int) = preferences.setBufferSizeKb(value)
    suspend fun setDesktopModeBrowser(enabled: Boolean) = preferences.setDesktopModeBrowser(enabled)
    suspend fun setAdBlockEnabled(enabled: Boolean) = preferences.setAdBlockEnabled(enabled)
    suspend fun setEphemeralBrowserMode(enabled: Boolean) = preferences.setEphemeralBrowserMode(enabled)
    suspend fun setClipboardAutoDetect(enabled: Boolean) = preferences.setClipboardAutoDetect(enabled)
    suspend fun setDefaultUserAgentPreset(preset: UserAgentPreset) = preferences.setDefaultUserAgentPreset(preset)
    suspend fun setAutoSiteResolver(enabled: Boolean) = preferences.setAutoSiteResolver(enabled)
    suspend fun setMirrorRacingEnabled(enabled: Boolean) = preferences.setMirrorRacingEnabled(enabled)
    suspend fun setDohEnabled(enabled: Boolean) = preferences.setDohEnabled(enabled)
    suspend fun toggleBookmark(title: String, url: String) = preferences.toggleBookmark(title, url)
}
