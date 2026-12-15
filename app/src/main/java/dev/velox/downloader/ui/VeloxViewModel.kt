package dev.velox.downloader.ui

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.velox.downloader.data.model.ArticleExportOptions
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.DocumentCaptureBundle
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.ExtractedArticle
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.HashAlgorithm
import dev.velox.downloader.data.model.ModelAnalysisResult
import dev.velox.downloader.data.model.ModelConnectionTestResult
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.ParsedLinkEntry
import dev.velox.downloader.data.model.PdfCompileOptions
import dev.velox.downloader.data.model.PdfInspectionInfo
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.data.model.SortMode
import dev.velox.downloader.data.model.StreamManifestInfo
import dev.velox.downloader.data.model.StreamSelectionSpec
import dev.velox.downloader.data.model.TaskFilter
import dev.velox.downloader.data.model.TaskPriority
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.data.model.VideoCompressPreset
import dev.velox.downloader.data.prefs.VeloxSettings
import dev.velox.downloader.data.repository.DownloadRepository
import dev.velox.downloader.engine.ArchiveSummary
import dev.velox.downloader.engine.BatchEnqueueItem
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.MediaCodecDetails
import dev.velox.downloader.engine.MetalinkAria2Parser
import dev.velox.downloader.engine.NetworkBenchmarkUiState
import dev.velox.downloader.engine.ResolvedAssetItem
import dev.velox.downloader.engine.SiteResolutionResult
import dev.velox.downloader.engine.StorageBreakdown
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.engine.WebDownloadSniffer
import dev.velox.downloader.ui.components.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface ProbeUiState {
    data object Idle : ProbeUiState
    data object Loading : ProbeUiState
    data class Success(val result: ProbeResult) : ProbeUiState
    data class Error(val message: String) : ProbeUiState
}

sealed interface ArticleUiState {
    data object Idle : ArticleUiState
    data class Extracting(val label: String) : ArticleUiState
    data class Ready(val article: ExtractedArticle) : ArticleUiState
    data class Exporting(val article: ExtractedArticle, val formatLabel: String) : ArticleUiState
    data class Error(val message: String) : ArticleUiState
}

sealed interface StreamUiState {
    data object Idle : StreamUiState
    data class Inspecting(val label: String) : StreamUiState
    data class Ready(val manifest: StreamManifestInfo) : StreamUiState
    data class Error(val message: String) : StreamUiState
}

sealed interface DocumentCaptureUiState {
    data object Idle : DocumentCaptureUiState
    data class Scanning(val label: String) : DocumentCaptureUiState
    data class Ready(val bundle: DocumentCaptureBundle) : DocumentCaptureUiState
    data class CompilingPdf(val bundle: DocumentCaptureBundle, val current: Int, val total: Int) : DocumentCaptureUiState
    data class Error(val message: String) : DocumentCaptureUiState
}

sealed interface ModelAnalysisUiState {
    data object Idle : ModelAnalysisUiState
    data class Analyzing(val modelName: String) : ModelAnalysisUiState
    data class Ready(val result: ModelAnalysisResult) : ModelAnalysisUiState
    data class Error(val message: String) : ModelAnalysisUiState
}

sealed interface SiteResolveUiState {
    data object Idle : SiteResolveUiState
    data class Resolving(val label: String) : SiteResolveUiState
    data class Ready(val result: SiteResolutionResult) : SiteResolveUiState
    data class Error(val message: String) : SiteResolveUiState
}

@Immutable
data class VeloxUiState(
    val allTasks: List<TaskWithSegments> = emptyList(),
    val filteredTasks: List<TaskWithSegments> = emptyList(),
    val filterCounts: Map<TaskFilter, Int> = emptyMap(),
    val selectedFilter: TaskFilter = TaskFilter.ALL,
    val sortMode: SortMode = SortMode.NEWEST,
    val searchQuery: String = "",
    val settings: VeloxSettings = VeloxSettings(),
    val storageBreakdown: StorageBreakdown = StorageBreakdown(),
    val localStorageBytes: Long = 0L,
    val availableStorageBytes: Long = -1L
)

class VeloxViewModel(
    private val repository: DownloadRepository
) : ViewModel() {

    private val _selectedFilter = MutableStateFlow(TaskFilter.ALL)
    private val _sortMode = MutableStateFlow(SortMode.NEWEST)
    private val _searchQuery = MutableStateFlow("")
    private val _storageBreakdown = MutableStateFlow(StorageBreakdown())

    private val _probeState = MutableStateFlow<ProbeUiState>(ProbeUiState.Idle)
    val probeState: StateFlow<ProbeUiState> = _probeState.asStateFlow()

    private val _batchProbeResults = MutableStateFlow<Map<String, ProbeResult>>(emptyMap())
    val batchProbeResults: StateFlow<Map<String, ProbeResult>> = _batchProbeResults.asStateFlow()

    private val _isBatchProbing = MutableStateFlow(false)
    val isBatchProbing: StateFlow<Boolean> = _isBatchProbing.asStateFlow()

    private val _articleState = MutableStateFlow<ArticleUiState>(ArticleUiState.Idle)
    val articleState: StateFlow<ArticleUiState> = _articleState.asStateFlow()

    private val _streamState = MutableStateFlow<StreamUiState>(StreamUiState.Idle)
    val streamState: StateFlow<StreamUiState> = _streamState.asStateFlow()

    private val _documentCaptureState = MutableStateFlow<DocumentCaptureUiState>(DocumentCaptureUiState.Idle)
    val documentCaptureState: StateFlow<DocumentCaptureUiState> = _documentCaptureState.asStateFlow()

    private val _modelAnalysisState = MutableStateFlow<ModelAnalysisUiState>(ModelAnalysisUiState.Idle)
    val modelAnalysisState: StateFlow<ModelAnalysisUiState> = _modelAnalysisState.asStateFlow()

    private val _siteResolveState = MutableStateFlow<SiteResolveUiState>(SiteResolveUiState.Idle)
    val siteResolveState: StateFlow<SiteResolveUiState> = _siteResolveState.asStateFlow()

    private val _modelTestResults = MutableStateFlow<Map<Long, ModelConnectionTestResult>>(emptyMap())
    val modelTestResults: StateFlow<Map<Long, ModelConnectionTestResult>> = _modelTestResults.asStateFlow()

    private val _testingModelIds = MutableStateFlow<Set<Long>>(emptySet())
    val testingModelIds: StateFlow<Set<Long>> = _testingModelIds.asStateFlow()

    private val _extractingAudioTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val extractingAudioTaskIds: StateFlow<Set<Long>> = _extractingAudioTaskIds.asStateFlow()

    private val _remuxingTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val remuxingTaskIds: StateFlow<Set<Long>> = _remuxingTaskIds.asStateFlow()

    private val _extractingArchiveTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val extractingArchiveTaskIds: StateFlow<Set<Long>> = _extractingArchiveTaskIds.asStateFlow()

    private val _pdfProcessingTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val pdfProcessingTaskIds: StateFlow<Set<Long>> = _pdfProcessingTaskIds.asStateFlow()

    private val _hashingTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val hashingTaskIds: StateFlow<Set<Long>> = _hashingTaskIds.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _pendingIncomingUrl = MutableStateFlow<String?>(null)
    val pendingIncomingUrl: StateFlow<String?> = _pendingIncomingUrl.asStateFlow()

    private val _browserLaunchUrl = MutableStateFlow<String?>(null)
    val browserLaunchUrl: StateFlow<String?> = _browserLaunchUrl.asStateFlow()

    private val _clipboardBannerUrl = MutableStateFlow<String?>(null)
    val clipboardBannerUrl: StateFlow<String?> = _clipboardBannerUrl.asStateFlow()

    private val _clipboardProbe = MutableStateFlow<ProbeResult?>(null)
    val clipboardProbe: StateFlow<ProbeResult?> = _clipboardProbe.asStateFlow()

    private val _benchmarkState = MutableStateFlow<NetworkBenchmarkUiState>(NetworkBenchmarkUiState.Idle)
    val benchmarkState: StateFlow<NetworkBenchmarkUiState> = _benchmarkState.asStateFlow()

    private var lastDismissedClipboardUrl: String? = null
    private var singleProbeJob: Job? = null
    private var batchProbeJob: Job? = null
    private var clipboardProbeJob: Job? = null
    private var benchmarkJob: Job? = null

    private val filterControls = combine(_selectedFilter, _sortMode, _searchQuery, _storageBreakdown) { filter, sort, query, storage ->
        FilterControls(filter, sort, query, storage)
    }

    val telemetry: StateFlow<EngineTelemetry> = repository.telemetry

    val browserHistory: StateFlow<List<BrowserHistoryEntity>> = repository.browserHistory.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val customModels: StateFlow<List<CustomModelEntity>> = repository.customModels.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val uiState: StateFlow<VeloxUiState> = combine(
        repository.allTasks,
        repository.settings,
        filterControls
    ) { tasks, settings, controls ->
        val counts = computeFilterCounts(tasks)
        val filtered = applyFilterAndSort(tasks, controls.filter, controls.sortMode, controls.query)
        VeloxUiState(
            allTasks = tasks,
            filteredTasks = filtered,
            filterCounts = counts,
            selectedFilter = controls.filter,
            sortMode = controls.sortMode,
            searchQuery = controls.query,
            settings = settings,
            storageBreakdown = controls.storage,
            localStorageBytes = controls.storage.totalAppFootprintBytes,
            availableStorageBytes = controls.storage.availableDeviceBytes
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VeloxUiState()
    )

    private data class FilterControls(
        val filter: TaskFilter,
        val sortMode: SortMode,
        val query: String,
        val storage: StorageBreakdown
    )

    init {
        refreshStorageUsage()
        viewModelScope.launch {
            repository.webpageCaptureRequests.collect { webpageUrl ->
                _browserLaunchUrl.value = webpageUrl
                _statusBanner.value = "Webpage detected — opened in Browser to capture download"
            }
        }
    }

    fun setFilter(filter: TaskFilter) { _selectedFilter.value = filter }
    fun setSortMode(mode: SortMode) { _sortMode.value = mode }
    fun setSearchQuery(query: String) { _searchQuery.value = query }

    fun inspectClipboardText(rawClipboard: String?) {
        if (!uiState.value.settings.clipboardAutoDetect) {
            _clipboardBannerUrl.value = null
            _clipboardProbe.value = null
            return
        }
        val firstUrl = UrlParser.extractFirstUrl(rawClipboard)
        if (firstUrl != null &&
            firstUrl != lastDismissedClipboardUrl &&
            uiState.value.allTasks.none { it.task.url == firstUrl }
        ) {
            val trimmed = rawClipboard?.trim() ?: firstUrl
            val changed = _clipboardBannerUrl.value != trimmed
            _clipboardBannerUrl.value = trimmed
            if (changed) {
                clipboardProbeJob?.cancel()
                _clipboardProbe.value = null
                clipboardProbeJob = viewModelScope.launch {
                    val ua = uiState.value.settings.defaultUserAgentPreset.value
                    repository.probeUrl(firstUrl, ua, "", "").onSuccess { res ->
                        if (_clipboardBannerUrl.value == trimmed) {
                            _clipboardProbe.value = res
                        }
                    }
                }
            }
        }
    }

    fun dismissClipboardBanner() {
        val current = _clipboardBannerUrl.value
        if (current != null) {
            lastDismissedClipboardUrl = UrlParser.extractFirstUrl(current) ?: current
        }
        clipboardProbeJob?.cancel()
        _clipboardBannerUrl.value = null
        _clipboardProbe.value = null
    }

    fun consumeIncomingUrl(): String? {
        val current = _pendingIncomingUrl.value
        _pendingIncomingUrl.value = null
        return current
    }

    fun pushIncomingUrl(rawText: String) {
        val parsed = UrlParser.parseBatchInput(rawText)
        if (parsed.isNotEmpty()) {
            _pendingIncomingUrl.value = rawText.trim()
        } else {
            _statusBanner.value = "No valid HTTP/HTTPS links found in shared text"
        }
    }

    fun requestOpenInBrowser(url: String) {
        _browserLaunchUrl.value = url.trim()
    }

    fun consumeBrowserLaunchUrl(): String? {
        val current = _browserLaunchUrl.value
        _browserLaunchUrl.value = null
        return current
    }

    fun showBanner(message: String) { _statusBanner.value = message }
    fun clearBanner() { _statusBanner.value = null }

    fun resetProbe() {
        singleProbeJob?.cancel()
        batchProbeJob?.cancel()
        _probeState.value = ProbeUiState.Idle
        _batchProbeResults.value = emptyMap()
        _isBatchProbing.value = false
        _siteResolveState.value = SiteResolveUiState.Idle
    }

    fun probeUrl(url: String, userAgent: String, referer: String, cookieHeader: String = "") {
        val extracted = UrlParser.extractFirstUrl(url)
        if (extracted == null) {
            _probeState.value = ProbeUiState.Error("Enter a valid HTTP or HTTPS URL")
            return
        }
        singleProbeJob?.cancel()
        singleProbeJob = viewModelScope.launch {
            _probeState.value = ProbeUiState.Loading
            repository.probeUrl(extracted, userAgent, referer, cookieHeader)
                .onSuccess { result -> _probeState.value = ProbeUiState.Success(result) }
                .onFailure { err -> _probeState.value = ProbeUiState.Error(err.message ?: "Unable to reach host") }
        }
    }

    fun probeBatchUrls(
        urls: List<String>,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ) {
        val targets = urls.distinct().take(25)
        if (targets.isEmpty()) return
        batchProbeJob?.cancel()
        batchProbeJob = viewModelScope.launch {
            _isBatchProbing.value = true
            try {
                val results = repository.probeBatchUrls(targets, userAgent, referer, cookieHeader)
                _batchProbeResults.value = _batchProbeResults.value + results
            } finally {
                _isBatchProbing.value = false
            }
        }
    }

    fun resolveSmartSource(
        url: String,
        userAgent: String = uiState.value.settings.defaultUserAgentPreset.value
    ) {
        val clean = UrlParser.extractFirstUrl(url) ?: url.trim()
        if (clean.isBlank()) {
            _siteResolveState.value = SiteResolveUiState.Error("Enter a valid URL to resolve")
            return
        }
        viewModelScope.launch {
            val host = clean.substringAfter("://", "").substringBefore('/').ifBlank { "source" }
            _siteResolveState.value = SiteResolveUiState.Resolving("Resolving release / feed from $host…")
            repository.resolveSmartSource(clean, userAgent)
                .onSuccess { res -> _siteResolveState.value = SiteResolveUiState.Ready(res) }
                .onFailure { err -> _siteResolveState.value = SiteResolveUiState.Error(err.message ?: "Could not resolve source") }
        }
    }

    fun clearSiteResolveState() {
        _siteResolveState.value = SiteResolveUiState.Idle
    }

    fun enqueueResolvedAssets(
        assets: List<ResolvedAssetItem>,
        segmentCount: Int = uiState.value.settings.defaultSegments,
        priority: TaskPriority = TaskPriority.NORMAL
    ) {
        if (assets.isEmpty()) return
        viewModelScope.launch {
            val ua = uiState.value.settings.defaultUserAgentPreset.value
            val batch = assets.map { item ->
                BatchEnqueueItem(
                    url = item.url,
                    explicitFileName = item.fileName,
                    segmentCount = segmentCount,
                    userAgent = ua,
                    priority = priority.value
                )
            }
            repository.enqueueBatchDownloads(batch)
            resetProbe()
            dismissClipboardBanner()
            refreshStorageUsage()
            _statusBanner.value = "Queued ${assets.size} resolved file${if (assets.size == 1) "" else "s"}"
        }
    }

    suspend fun probeSniffedResourceSize(resource: SniffedResource): ProbeResult? {
        val ua = resource.userAgent.ifBlank { uiState.value.settings.defaultUserAgentPreset.value }
        return repository.probeUrl(resource.url, ua, resource.referer, resource.cookies).getOrNull()
    }

    // Specialized Article Isolation & PDF Conversion
    fun extractArticleFromUrl(
        url: String,
        userAgent: String = uiState.value.settings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = ""
    ) {
        val clean = UrlParser.extractFirstUrl(url) ?: url.trim()
        if (clean.isBlank()) {
            _statusBanner.value = "Enter a valid article URL"
            return
        }
        viewModelScope.launch {
            _articleState.value = ArticleUiState.Extracting("Isolating article from ${clean.substringAfter("://").substringBefore('/')}…")
            repository.extractArticleFromUrl(clean, userAgent, referer, cookieHeader)
                .onSuccess { article -> _articleState.value = ArticleUiState.Ready(article) }
                .onFailure { err -> _articleState.value = ArticleUiState.Error(err.message ?: "Could not isolate article") }
        }
    }

    fun extractArticleFromHtml(html: String, sourceUrl: String) {
        viewModelScope.launch {
            val host = sourceUrl.substringAfter("://", "").substringBefore('/').ifBlank { "HTML page" }
            _articleState.value = ArticleUiState.Extracting("Isolating article from $host…")
            repository.extractArticleFromHtml(html, sourceUrl)
                .onSuccess { article -> _articleState.value = ArticleUiState.Ready(article) }
                .onFailure { err -> _articleState.value = ArticleUiState.Error(err.message ?: "Could not isolate article") }
        }
    }

    fun exportArticle(article: ExtractedArticle, options: ArticleExportOptions) {
        viewModelScope.launch {
            _articleState.value = ArticleUiState.Exporting(article, options.format.label)
            repository.exportArticle(article, options)
                .onSuccess { savedTask ->
                    refreshStorageUsage()
                    _articleState.value = ArticleUiState.Idle
                    val sizeText = if (savedTask.totalBytes > 0L) " (${dev.velox.downloader.ui.components.FormatUtils.formatBytes(savedTask.totalBytes)})" else ""
                    _statusBanner.value = "Saved ${savedTask.fileName}$sizeText"
                }
                .onFailure { err ->
                    _articleState.value = ArticleUiState.Error(err.message ?: "Failed to convert article")
                }
        }
    }

    fun clearArticleState() {
        _articleState.value = ArticleUiState.Idle
    }

    // Stream Quality & Format Selector (HLS / DASH / Direct Media)
    fun inspectStream(
        url: String,
        userAgent: String = uiState.value.settings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = ""
    ) {
        val clean = UrlParser.extractFirstUrl(url) ?: url.trim()
        if (clean.isBlank()) {
            _statusBanner.value = "Enter a valid stream URL"
            return
        }
        viewModelScope.launch {
            val host = clean.substringAfter("://", "").substringBefore('/').ifBlank { "stream" }
            _streamState.value = StreamUiState.Inspecting("Analyzing streams from $host…")
            repository.inspectStreamManifest(clean, userAgent, referer, cookieHeader)
                .onSuccess { manifest -> _streamState.value = StreamUiState.Ready(manifest) }
                .onFailure { err -> _streamState.value = StreamUiState.Error(err.message ?: "Unable to read stream manifest") }
        }
    }

    fun enqueueStreamDownload(
        manifest: StreamManifestInfo,
        selection: StreamSelectionSpec,
        fileName: String,
        segmentCount: Int
    ) {
        viewModelScope.launch {
            repository.enqueueStreamDownload(manifest, selection, fileName, segmentCount)
            _streamState.value = StreamUiState.Idle
            resetProbe()
            dismissClipboardBanner()
            refreshStorageUsage()
            val qualityDesc = if (selection.audioOnly) {
                "Audio (${selection.outputContainer.uppercase()})"
            } else {
                listOfNotNull(
                    selection.videoLabel.takeIf { it.isNotBlank() },
                    selection.videoCodecBadge.takeIf { it.isNotBlank() }
                ).joinToString(" ").ifBlank { selection.outputContainer.uppercase() }
            }
            _statusBanner.value = "Downloading $qualityDesc"
        }
    }

    fun clearStreamState() {
        _streamState.value = StreamUiState.Idle
    }

    fun enqueueFromInput(
        rawUrlInput: String,
        explicitFileName: String,
        segmentCount: Int,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        expectedChecksum: String,
        priority: TaskPriority = TaskPriority.NORMAL,
        extraMirrorUrls: List<String> = emptyList(),
        allowRawHtml: Boolean = false
    ): Int {
        val trimmedInput = rawUrlInput.trim()
        if (trimmedInput.isBlank()) return 0

        val aria2 = if (!allowRawHtml) MetalinkAria2Parser.parseAria2Command(trimmedInput) else null
        val curl = if (!allowRawHtml && aria2 == null) UrlParser.parseCurlCommand(trimmedInput) else null
        val wget = if (!allowRawHtml && aria2 == null && curl == null) UrlParser.parseWgetCommand(trimmedInput) else null
        val metalink = if (!allowRawHtml && aria2 == null && curl == null && wget == null && MetalinkAria2Parser.looksLikeMetalink(trimmedInput)) {
            MetalinkAria2Parser.parseMetalinkXml(trimmedInput)
        } else emptyList()

        val entries: List<ParsedLinkEntry> = when {
            allowRawHtml && UrlParser.isSupportedHttpUrl(trimmedInput) -> listOf(
                ParsedLinkEntry(
                    url = trimmedInput,
                    explicitFileName = explicitFileName.trim()
                )
            )
            aria2 != null -> listOf(
                ParsedLinkEntry(
                    url = aria2.url,
                    explicitFileName = aria2.explicitFileName,
                    expectedChecksum = aria2.expectedChecksum
                )
            )
            curl != null -> listOf(
                ParsedLinkEntry(
                    url = curl.url,
                    explicitFileName = curl.explicitFileName
                )
            )
            wget != null -> listOf(
                ParsedLinkEntry(
                    url = wget.url,
                    explicitFileName = wget.explicitFileName
                )
            )
            metalink.isNotEmpty() -> MetalinkAria2Parser.toBatchLinkEntries(metalink)
            else -> UrlParser.parseBatchInput(trimmedInput)
        }
        if (entries.isEmpty()) return 0

        val effectiveUa = when {
            aria2 != null && aria2.userAgent.isNotBlank() -> aria2.userAgent
            curl != null && curl.userAgent.isNotBlank() -> curl.userAgent
            wget != null && wget.userAgent.isNotBlank() -> wget.userAgent
            else -> userAgent
        }
        val effectiveReferer = when {
            aria2 != null && aria2.referer.isNotBlank() && referer.isBlank() -> aria2.referer
            curl != null && curl.referer.isNotBlank() && referer.isBlank() -> curl.referer
            wget != null && wget.referer.isNotBlank() && referer.isBlank() -> wget.referer
            else -> referer
        }
        val effectiveCookie = when {
            aria2 != null && aria2.cookieHeader.isNotBlank() && cookieHeader.isBlank() -> aria2.cookieHeader
            curl != null && curl.cookieHeader.isNotBlank() && cookieHeader.isBlank() -> curl.cookieHeader
            wget != null && wget.cookieHeader.isNotBlank() && cookieHeader.isBlank() -> wget.cookieHeader
            else -> cookieHeader
        }
        val effectiveSegments = if (aria2 != null && aria2.splitConnections > 0) {
            aria2.splitConnections
        } else if (allowRawHtml) {
            1
        } else {
            segmentCount
        }

        val probed = (_probeState.value as? ProbeUiState.Success)?.result
        val batchProbes = _batchProbeResults.value
        viewModelScope.launch {
            val batchItems = entries.mapIndexed { idx, entry ->
                val name = if (entries.size == 1 && explicitFileName.isNotBlank()) {
                    explicitFileName.trim()
                } else {
                    entry.explicitFileName
                }
                val checksum = if (entries.size == 1 && expectedChecksum.isNotBlank()) {
                    expectedChecksum.trim()
                } else {
                    entry.expectedChecksum
                }
                val matchProbe = when {
                    idx == 0 && probed != null && (probed.originalUrl == entry.url || probed.finalUrl == entry.url) -> probed
                    else -> batchProbes[entry.url]
                }
                val combinedMirrors = if (entries.size == 1) {
                    (entry.mirrorUrls + extraMirrorUrls).distinct()
                } else {
                    entry.mirrorUrls
                }
                BatchEnqueueItem(
                    url = entry.url,
                    explicitFileName = name,
                    segmentCount = effectiveSegments,
                    userAgent = effectiveUa,
                    referer = effectiveReferer,
                    cookieHeader = effectiveCookie,
                    expectedChecksum = checksum,
                    preProbed = matchProbe,
                    priority = priority.value,
                    mirrorUrls = combinedMirrors,
                    allowRawHtml = allowRawHtml
                )
            }
            repository.enqueueBatchDownloads(batchItems)
            resetProbe()
            dismissClipboardBanner()
            refreshStorageUsage()
            _statusBanner.value = when {
                allowRawHtml -> "Downloading Raw HTML source"
                aria2 != null -> "Aria2c command queued (${effectiveSegments}× TCP)"
                wget != null -> "Wget command queued (${effectiveSegments}× TCP)"
                metalink.isNotEmpty() -> "Metalink queued with mirrors (${entries.size} file${if (entries.size == 1) "" else "s"})"
                entries.size == 1 -> "Download started"
                else -> "Queued ${entries.size} downloads"
            }
        }
        return entries.size
    }

    fun importFileText(rawText: String, fileNameHint: String = "") {
        val lowerName = fileNameHint.lowercase()
        val trimmed = rawText.trimStart()

        if (MetalinkAria2Parser.looksLikeMetalink(rawText, fileNameHint)) {
            val settings = uiState.value.settings
            val count = enqueueFromInput(
                rawUrlInput = rawText,
                explicitFileName = "",
                segmentCount = settings.defaultSegments,
                userAgent = settings.defaultUserAgentPreset.value,
                referer = "",
                cookieHeader = "",
                expectedChecksum = ""
            )
            if (count == 0) _statusBanner.value = "No valid mirror URLs found in Metalink file"
            return
        }

        val looksLikeHtml = lowerName.endsWith(".html") || lowerName.endsWith(".htm") ||
            trimmed.startsWith("<!doctype html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true) ||
            (trimmed.contains("<article", ignoreCase = true) && trimmed.contains("</p>", ignoreCase = true))

        if (looksLikeHtml) {
            extractArticleFromHtml(rawText, fileNameHint.ifBlank { "local.html" })
            return
        }

        val settings = uiState.value.settings
        val count = enqueueFromInput(
            rawUrlInput = rawText,
            explicitFileName = "",
            segmentCount = settings.defaultSegments,
            userAgent = settings.defaultUserAgentPreset.value,
            referer = "",
            cookieHeader = "",
            expectedChecksum = ""
        )
        if (count == 0) {
            _statusBanner.value = "No valid links, Metalink, Aria2c, or HTML article found in file"
        }
    }

    // ───────────────────────── Universal Document Capture, Gallery-DL & PDFBox Studio ─────────────────────────

    fun onBrowserUniversalScan(
        payloadJson: String,
        htmlSnapshot: String,
        fallbackUrl: String,
        referer: String,
        cookieHeader: String,
        userAgent: String
    ) {
        viewModelScope.launch {
            _documentCaptureState.value = DocumentCaptureUiState.Scanning("Analyzing page documents, gallery & viewer frames…")
            _modelAnalysisState.value = ModelAnalysisUiState.Idle
            val bundle = repository.buildBundleFromWebScan(
                payloadJson = payloadJson,
                htmlSnapshot = htmlSnapshot,
                fallbackUrl = fallbackUrl,
                referer = referer,
                cookieHeader = cookieHeader,
                userAgent = userAgent
            )
            _documentCaptureState.value = DocumentCaptureUiState.Ready(bundle)
        }
    }

    fun scanUrlForGalleryAndDocs(
        url: String,
        userAgent: String = uiState.value.settings.defaultUserAgentPreset.value,
        referer: String = "",
        cookieHeader: String = ""
    ) {
        val clean = UrlParser.extractFirstUrl(url) ?: url.trim()
        if (clean.isBlank()) {
            _statusBanner.value = "Enter a valid webpage URL to scan"
            return
        }
        viewModelScope.launch {
            val host = clean.substringAfter("://").substringBefore('/')
            _documentCaptureState.value = DocumentCaptureUiState.Scanning("Scanning $host with Gallery-DL & DOM Extractor…")
            _modelAnalysisState.value = ModelAnalysisUiState.Idle
            repository.extractGalleryFromUrl(clean, userAgent, referer, cookieHeader)
                .onSuccess { bundle -> _documentCaptureState.value = DocumentCaptureUiState.Ready(bundle) }
                .onFailure { err -> _documentCaptureState.value = DocumentCaptureUiState.Error(err.message ?: "Scan failed") }
        }
    }

    fun clearDocumentCaptureState() {
        _documentCaptureState.value = DocumentCaptureUiState.Idle
        _modelAnalysisState.value = ModelAnalysisUiState.Idle
    }

    fun compileGalleryItemsToPdf(
        bundle: DocumentCaptureBundle,
        selectedItems: List<GalleryItem>,
        options: PdfCompileOptions
    ) {
        if (selectedItems.isEmpty()) {
            _statusBanner.value = "Select at least one image or viewer page"
            return
        }
        viewModelScope.launch {
            _documentCaptureState.value = DocumentCaptureUiState.CompilingPdf(bundle, 0, selectedItems.size)
            val ua = bundle.userAgent.ifBlank { uiState.value.settings.defaultUserAgentPreset.value }
            repository.compileGalleryToPdf(
                items = selectedItems,
                options = options.copy(sourceUrl = bundle.pageUrl),
                userAgent = ua,
                referer = bundle.referer,
                cookieHeader = bundle.cookieHeader,
                onPageProgress = { cur, total ->
                    _documentCaptureState.value = DocumentCaptureUiState.CompilingPdf(bundle, cur, total)
                }
            ).onSuccess { savedTask ->
                refreshStorageUsage()
                _documentCaptureState.value = DocumentCaptureUiState.Idle
                _statusBanner.value = "PDFBox compiled ${savedTask.fileName} (${FormatUtils.formatBytes(savedTask.totalBytes)})"
            }.onFailure { err ->
                _documentCaptureState.value = DocumentCaptureUiState.Ready(bundle)
                _statusBanner.value = err.message ?: "PDFBox compilation failed"
            }
        }
    }

    fun downloadGalleryItems(
        bundle: DocumentCaptureBundle,
        selectedItems: List<GalleryItem>,
        segmentCount: Int = uiState.value.settings.defaultSegments
    ) {
        if (selectedItems.isEmpty()) return
        viewModelScope.launch {
            val ua = bundle.userAgent.ifBlank { uiState.value.settings.defaultUserAgentPreset.value }
            val canvasItems = selectedItems.filter { it.dataUri.startsWith("data:", ignoreCase = true) }
            val remoteItems = selectedItems.filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }

            var savedCount = 0
            for (c in canvasItems) {
                val decoded = WebDownloadSniffer.decodeDataUri(c.dataUri, c.fileName)
                if (decoded != null) {
                    val (name, mime, bytes) = decoded
                    repository.importBlobBytes(name, mime, bundle.pageUrl, bytes)
                        .onSuccess { savedCount++ }
                }
            }
            if (remoteItems.isNotEmpty()) {
                val batch = remoteItems.map { item ->
                    BatchEnqueueItem(
                        url = item.url,
                        explicitFileName = item.fileName,
                        segmentCount = segmentCount,
                        userAgent = ua,
                        referer = bundle.referer,
                        cookieHeader = bundle.cookieHeader
                    )
                }
                repository.enqueueBatchDownloads(batch)
                savedCount += remoteItems.size
            }
            refreshStorageUsage()
            _statusBanner.value = "Queued $savedCount high-resolution item${if (savedCount == 1) "" else "s"}"
        }
    }

    suspend fun inspectPdfTask(taskId: Long): PdfInspectionInfo = repository.inspectPdfTask(taskId)

    // ───────────────────────── Multi-Source Custom Models CRUD, Test & Analysis ─────────────────────────

    fun saveCustomModel(model: CustomModelEntity) {
        viewModelScope.launch {
            repository.saveCustomModel(model)
            _statusBanner.value = "Saved model ${model.name}"
        }
    }

    fun deleteCustomModel(model: CustomModelEntity) {
        viewModelScope.launch {
            repository.deleteCustomModel(model.id)
            _modelTestResults.value = _modelTestResults.value - model.id
            _statusBanner.value = "Removed ${model.name}"
        }
    }

    fun toggleCustomModelEnabled(model: CustomModelEntity, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleCustomModelEnabled(model, enabled)
        }
    }

    fun setDefaultCustomModel(model: CustomModelEntity) {
        viewModelScope.launch {
            repository.setDefaultCustomModel(model.id, model.role)
            _statusBanner.value = "${model.name} set as active default"
        }
    }

    fun testCustomModel(model: CustomModelEntity) {
        if (model.id in _testingModelIds.value) return
        viewModelScope.launch {
            _testingModelIds.value = _testingModelIds.value + model.id
            val result = repository.testCustomModel(model)
            _modelTestResults.value = _modelTestResults.value + (model.id to result)
            _testingModelIds.value = _testingModelIds.value - model.id
        }
    }

    fun analyzeCaptureWithModel(bundle: DocumentCaptureBundle, preferredModel: CustomModelEntity? = null) {
        val aiModels = customModels.value.filter { it.isEnabled && it.role == ModelRole.AI_ASSISTANT }
        val chosen = preferredModel
            ?: aiModels.firstOrNull { it.isDefault }
            ?: aiModels.firstOrNull { it.apiKey.isNotBlank() || !it.sourceType.requiresApiKey }
            ?: aiModels.firstOrNull()

        if (chosen == null) {
            _modelAnalysisState.value = ModelAnalysisUiState.Error("Add or enable an AI Model in Models Studio first")
            return
        }

        viewModelScope.launch {
            _modelAnalysisState.value = ModelAnalysisUiState.Analyzing(chosen.name)
            val excerpt = if (bundle.htmlSnapshot.isNotBlank()) {
                runCatching { org.jsoup.Jsoup.parse(bundle.htmlSnapshot).text().take(3000) }.getOrDefault("")
            } else ""
            val summary = buildString {
                append("${bundle.embeddedDocuments.size} embedded documents, ")
                append("${bundle.viewerPages.size} rendered viewer pages, ")
                append("${bundle.items.size} gallery items")
                if (bundle.detectedViewerType.isNotBlank()) append(" (${bundle.detectedViewerType})")
            }
            repository.analyzeWithModel(
                model = chosen,
                pageUrl = bundle.pageUrl,
                pageTitle = bundle.pageTitle,
                textExcerpt = excerpt,
                detectedSummary = summary
            ).onSuccess { res ->
                _modelAnalysisState.value = ModelAnalysisUiState.Ready(res)
            }.onFailure { err ->
                _modelAnalysisState.value = ModelAnalysisUiState.Error(err.message ?: "Model analysis failed")
            }
        }
    }

    fun clearModelAnalysis() {
        _modelAnalysisState.value = ModelAnalysisUiState.Idle
    }

    fun exportModelsJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val exported = repository.exportModelsJson()
            onReady(exported)
        }
    }

    fun importModelsJson(rawJson: String) {
        viewModelScope.launch {
            repository.importModelsJson(rawJson)
                .onSuccess { count ->
                    _statusBanner.value = "Imported $count custom model${if (count == 1) "" else "s"}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Invalid model JSON bundle"
                }
        }
    }

    fun enqueueCapturedResource(
        resource: SniffedResource,
        overrideFileName: String = "",
        segmentCount: Int = uiState.value.settings.defaultSegments,
        preProbed: ProbeResult? = null
    ) {
        viewModelScope.launch {
            val chosenName = overrideFileName.trim().ifBlank { resource.fileName }
            repository.enqueueDownload(
                url = resource.url,
                explicitFileName = chosenName,
                segmentCount = segmentCount,
                userAgent = resource.userAgent.ifBlank { uiState.value.settings.defaultUserAgentPreset.value },
                referer = resource.referer,
                cookieHeader = resource.cookies,
                preProbed = preProbed
            )
            refreshStorageUsage()
            _statusBanner.value = "Downloading $chosenName"
        }
    }

    fun enqueueCapturedResources(
        resources: List<SniffedResource>,
        resolvedProbes: Map<String, ProbeResult>,
        segmentCount: Int = uiState.value.settings.defaultSegments
    ) {
        if (resources.isEmpty()) return
        viewModelScope.launch {
            val defaultUa = uiState.value.settings.defaultUserAgentPreset.value
            val batchItems = resources.map { resource ->
                BatchEnqueueItem(
                    url = resource.url,
                    explicitFileName = resource.fileName,
                    segmentCount = segmentCount,
                    userAgent = resource.userAgent.ifBlank { defaultUa },
                    referer = resource.referer,
                    cookieHeader = resource.cookies,
                    preProbed = resolvedProbes[resource.url]
                )
            }
            repository.enqueueBatchDownloads(batchItems)
            refreshStorageUsage()
            _statusBanner.value = "Queued ${resources.size} file${if (resources.size == 1) "" else "s"} from Browser"
        }
    }

    fun importBlobDownload(fileName: String, mimeType: String, sourceUrl: String, bytes: ByteArray) {
        viewModelScope.launch {
            repository.importBlobBytes(fileName, mimeType, sourceUrl, bytes)
                .onSuccess {
                    refreshStorageUsage()
                    _statusBanner.value = "Saved $fileName"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Failed to save file"
                }
        }
    }

    fun importBlobFile(fileName: String, mimeType: String, sourceUrl: String, tempFile: File) {
        viewModelScope.launch {
            repository.importBlobFile(fileName, mimeType, sourceUrl, tempFile)
                .onSuccess {
                    refreshStorageUsage()
                    _statusBanner.value = "Saved $fileName"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Failed to save captured stream"
                }
        }
    }

    suspend fun inspectLocalMedia(taskId: Long): MediaCodecDetails = repository.inspectLocalMedia(taskId)

    fun recordBrowserVisit(url: String, title: String) {
        viewModelScope.launch { repository.recordBrowserVisit(url, title) }
    }

    fun deleteBrowserHistoryEntry(id: Long) {
        viewModelScope.launch { repository.deleteBrowserHistoryEntry(id) }
    }

    fun clearBrowserHistory() {
        viewModelScope.launch {
            repository.clearBrowserHistory()
            refreshStorageUsage()
            _statusBanner.value = "Browser history cleared"
        }
    }

    fun purgeBrowserData(silent: Boolean = false) {
        viewModelScope.launch {
            val bytes = repository.purgeBrowserStorage(clearCookies = true)
            refreshStorageUsage()
            if (!silent) {
                val freed = if (bytes > 0L) " (${FormatUtils.formatBytes(bytes)} freed)" else ""
                _statusBanner.value = "Browser data & cache shredded$freed"
            }
        }
    }

    fun pauseTask(taskId: Long) = viewModelScope.launch { repository.pauseTask(taskId) }
    fun resumeTask(taskId: Long) = viewModelScope.launch { repository.resumeTask(taskId) }
    fun retryTask(taskId: Long) = viewModelScope.launch { repository.retryTask(taskId) }

    fun prioritizeTask(taskId: Long) {
        viewModelScope.launch {
            repository.prioritizeTask(taskId)
            _statusBanner.value = "Set to High Priority"
        }
    }

    fun setTaskPriority(taskId: Long, priority: TaskPriority) {
        viewModelScope.launch {
            repository.setTaskPriority(taskId, priority)
            _statusBanner.value = "Priority set to ${priority.label}"
        }
    }

    fun updateTaskMirrors(taskId: Long, mirrorsRaw: String) {
        viewModelScope.launch {
            val list = mirrorsRaw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
            repository.updateTaskMirrors(taskId, list)
                .onSuccess {
                    _statusBanner.value = if (list.isEmpty()) "Backup mirrors cleared" else "Saved ${list.size} backup mirror${if (list.size == 1) "" else "s"}"
                }
                .onFailure { err -> _statusBanner.value = err.message ?: "Failed to save mirrors" }
        }
    }

    fun extractAudioFromTask(taskId: Long, format: String = "m4a") {
        if (taskId in _extractingAudioTaskIds.value) return
        viewModelScope.launch {
            _extractingAudioTaskIds.value = _extractingAudioTaskIds.value + taskId
            repository.extractAudioFromTask(taskId, format)
                .onSuccess { audioTask ->
                    refreshStorageUsage()
                    _statusBanner.value = "Extracted ${audioTask.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Audio extraction failed"
                }
            _extractingAudioTaskIds.value = _extractingAudioTaskIds.value - taskId
        }
    }

    fun remuxTaskToMp4(taskId: Long) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.remuxTaskToMp4(taskId)
                .onSuccess { mp4Task ->
                    refreshStorageUsage()
                    _statusBanner.value = "Remuxed to ${mp4Task.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "MP4 remux failed"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun muteVideoTask(taskId: Long) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.muteVideoTask(taskId)
                .onSuccess { mutedTask ->
                    refreshStorageUsage()
                    _statusBanner.value = "Created muted video ${mutedTask.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Failed to mute video"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun trimMediaTask(taskId: Long, startSeconds: Double, endSeconds: Double) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.trimMediaTask(taskId, startSeconds, endSeconds)
                .onSuccess { clipTask ->
                    refreshStorageUsage()
                    _statusBanner.value = "Saved lossless clip ${clipTask.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Clip trim failed"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun exportGifFromTask(taskId: Long, startSeconds: Double, durationSeconds: Double) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.exportGifFromTask(taskId, startSeconds, durationSeconds)
                .onSuccess { gifTask ->
                    refreshStorageUsage()
                    _statusBanner.value = "Created animated GIF ${gifTask.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "GIF export failed"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun captureVideoFrame(taskId: Long, timestampSeconds: Double) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.captureVideoFrame(taskId, timestampSeconds)
                .onSuccess { frameTask ->
                    refreshStorageUsage()
                    _statusBanner.value = "Captured frame ${frameTask.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Frame capture failed"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun compressVideoTask(taskId: Long, preset: VideoCompressPreset) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.compressVideoTask(taskId, preset)
                .onSuccess { compressed ->
                    refreshStorageUsage()
                    _statusBanner.value = "Compressed to ${compressed.fileName} (${FormatUtils.formatBytes(compressed.totalBytes)})"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Video compression failed"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun normalizeAudioTask(taskId: Long) {
        if (taskId in _remuxingTaskIds.value) return
        viewModelScope.launch {
            _remuxingTaskIds.value = _remuxingTaskIds.value + taskId
            repository.normalizeAudioTask(taskId)
                .onSuccess { norm ->
                    refreshStorageUsage()
                    _statusBanner.value = "Normalized audio: ${norm.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Audio normalization failed"
                }
            _remuxingTaskIds.value = _remuxingTaskIds.value - taskId
        }
    }

    fun mergeSelectedPdfs(taskIds: Collection<Long>) {
        val list = taskIds.toList()
        if (list.size < 2) return
        viewModelScope.launch {
            _statusBanner.value = "Merging ${list.size} PDF files…"
            repository.mergePdfTasks(list)
                .onSuccess { merged ->
                    refreshStorageUsage()
                    _statusBanner.value = "Merged PDF saved: ${merged.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "PDF merge failed"
                }
        }
    }

    fun zipSelectedTasks(taskIds: Collection<Long>) {
        val list = taskIds.toList()
        if (list.size < 2) return
        viewModelScope.launch {
            _statusBanner.value = "Packing ${list.size} downloads into ZIP…"
            repository.zipCompletedTasks(list)
                .onSuccess { archive ->
                    refreshStorageUsage()
                    _statusBanner.value = "Created ${archive.fileName} (${FormatUtils.formatBytes(archive.totalBytes)})"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "ZIP archive creation failed"
                }
        }
    }

    fun runNetworkBenchmark() {
        benchmarkJob?.cancel()
        benchmarkJob = viewModelScope.launch {
            _benchmarkState.value = NetworkBenchmarkUiState.Running("Initializing multi-socket probe…", 0.05f)
            repository.runNetworkBenchmark { running ->
                _benchmarkState.value = running
            }.onSuccess { result ->
                _benchmarkState.value = NetworkBenchmarkUiState.Completed(result)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) {
                    _benchmarkState.value = NetworkBenchmarkUiState.Idle
                } else {
                    _benchmarkState.value = NetworkBenchmarkUiState.Error(
                        err.message ?: "Network benchmark failed — check your connection"
                    )
                }
            }
        }
    }

    fun cancelNetworkBenchmark() {
        benchmarkJob?.cancel()
        benchmarkJob = null
        if (_benchmarkState.value is NetworkBenchmarkUiState.Running) {
            _benchmarkState.value = NetworkBenchmarkUiState.Idle
        }
    }

    fun applyBenchmarkRecommendation(recommendedThreads: Int, enableDoh: Boolean) {
        setDefaultSegments(recommendedThreads)
        if (enableDoh) {
            setDohEnabled(true)
        }
        _statusBanner.value = buildString {
            append("Applied optimal ${recommendedThreads}x TCP threads")
            if (enableDoh) append(" & Cloudflare DoH")
        }
    }

    suspend fun inspectArchiveTask(taskId: Long): ArchiveSummary = repository.inspectArchiveTask(taskId)

    fun extractArchiveTask(taskId: Long) {
        if (taskId in _extractingArchiveTaskIds.value) return
        viewModelScope.launch {
            _extractingArchiveTaskIds.value = _extractingArchiveTaskIds.value + taskId
            repository.extractArchiveTask(taskId)
                .onSuccess { res ->
                    refreshStorageUsage()
                    val dest = if (res.exportedToPublic) "Downloads/DownloaderX/${res.outputFolderName}" else res.outputFolderName
                    _statusBanner.value = "Extracted ${res.extractedCount} file${if (res.extractedCount == 1) "" else "s"} to $dest"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Archive extraction failed"
                }
            _extractingArchiveTaskIds.value = _extractingArchiveTaskIds.value - taskId
        }
    }

    fun stopAndSaveLiveTask(taskId: Long) {
        if (repository.stopAndSaveLiveTask(taskId)) {
            _statusBanner.value = "Finalizing and saving live recording…"
        }
    }

    fun updateTaskUrl(taskId: Long, newUrl: String) {
        viewModelScope.launch {
            repository.updateTaskUrl(taskId, newUrl)
                .onSuccess { _statusBanner.value = "Link updated — resuming download" }
                .onFailure { err -> _statusBanner.value = err.message ?: "Invalid URL" }
        }
    }

    fun renameTask(taskId: Long, newName: String) {
        viewModelScope.launch {
            repository.renameTask(taskId, newName)
                .onSuccess { _statusBanner.value = "Renamed successfully" }
                .onFailure { err -> _statusBanner.value = err.message ?: "Rename failed" }
        }
    }

    fun deleteTask(taskId: Long, deleteFileFromDisk: Boolean) {
        viewModelScope.launch {
            repository.deleteTask(taskId, deleteFileFromDisk)
            refreshStorageUsage()
        }
    }

    fun deleteTasks(taskIds: Collection<Long>, deleteFilesFromDisk: Boolean) {
        if (taskIds.isEmpty()) return
        viewModelScope.launch {
            repository.deleteTasks(taskIds, deleteFilesFromDisk)
            refreshStorageUsage()
            _statusBanner.value = "Removed ${taskIds.size} item${if (taskIds.size == 1) "" else "s"}"
        }
    }

    fun pauseTasks(taskIds: Collection<Long>) {
        viewModelScope.launch { taskIds.forEach { repository.pauseTask(it) } }
    }

    fun resumeTasks(taskIds: Collection<Long>) {
        viewModelScope.launch { taskIds.forEach { repository.resumeTask(it) } }
    }

    fun pauseAll() = viewModelScope.launch { repository.pauseAll() }
    fun resumeAll() = viewModelScope.launch { repository.resumeAll() }

    fun clearCompleted() {
        viewModelScope.launch {
            repository.clearCompleted()
            refreshStorageUsage()
            _statusBanner.value = "Cleared completed entries"
        }
    }

    fun clearTempFiles() {
        viewModelScope.launch {
            val report = repository.reclaimAppStorage(purgeBrowserData = true)
            refreshStorageUsage()
            _statusBanner.value = if (report.reclaimedBytes > 0L || report.deletedFilesCount > 0 || report.deduplicatedTasksCount > 0) {
                "Reclaimed ${FormatUtils.formatBytes(report.reclaimedBytes)} (${report.deletedFilesCount} cached/duplicate items removed)"
            } else {
                "App Data & Cache are already clean"
            }
        }
    }

    fun verifySha256(taskId: Long) = verifyFileHash(taskId, null, null)

    fun verifyFileHash(taskId: Long, algorithm: HashAlgorithm? = null, expectedChecksumOverride: String? = null) {
        if (taskId in _hashingTaskIds.value) return
        viewModelScope.launch {
            _hashingTaskIds.value = _hashingTaskIds.value + taskId
            if (expectedChecksumOverride != null) {
                repository.updateExpectedChecksum(taskId, expectedChecksumOverride)
            }
            repository.computeFileHash(taskId, algorithm)
                .onSuccess {
                    val label = algorithm?.label ?: "Checksum"
                    _statusBanner.value = "$label computed"
                }
                .onFailure { err -> _statusBanner.value = err.message ?: "Checksum failed" }
            _hashingTaskIds.value = _hashingTaskIds.value - taskId
        }
    }

    fun refreshStorageUsage() {
        viewModelScope.launch {
            val breakdown = withContext(Dispatchers.IO) { repository.inspectStorageBreakdown() }
            _storageBreakdown.value = breakdown
        }
    }

    // Settings
    fun setTurboModeEnabled(enabled: Boolean) = viewModelScope.launch { repository.setTurboModeEnabled(enabled) }
    fun setDefaultSegments(value: Int) = viewModelScope.launch { repository.setDefaultSegments(value) }
    fun setMaxConcurrentTasks(value: Int) = viewModelScope.launch { repository.setMaxConcurrentTasks(value) }
    fun setGlobalSpeedLimitKbps(value: Long) = viewModelScope.launch { repository.setGlobalSpeedLimitKbps(value) }
    fun setWifiOnly(enabled: Boolean) = viewModelScope.launch { repository.setWifiOnly(enabled) }
    fun setPauseOnLowBattery(enabled: Boolean) = viewModelScope.launch { repository.setPauseOnLowBattery(enabled) }
    fun setAutoRetry(enabled: Boolean) = viewModelScope.launch { repository.setAutoRetry(enabled) }
    fun setWorkStealingEnabled(enabled: Boolean) = viewModelScope.launch { repository.setWorkStealingEnabled(enabled) }
    fun setExportToPublicDownloads(enabled: Boolean) = viewModelScope.launch { repository.setExportToPublicDownloads(enabled) }
    fun setBufferSizeKb(value: Int) = viewModelScope.launch { repository.setBufferSizeKb(value) }
    fun setDesktopModeBrowser(enabled: Boolean) = viewModelScope.launch { repository.setDesktopModeBrowser(enabled) }
    fun setAdBlockEnabled(enabled: Boolean) = viewModelScope.launch { repository.setAdBlockEnabled(enabled) }
    fun setEphemeralBrowserMode(enabled: Boolean) {
        viewModelScope.launch {
            repository.setEphemeralBrowserMode(enabled)
            if (enabled) {
                repository.purgeBrowserStorage(clearCookies = true)
                refreshStorageUsage()
            }
        }
    }
    fun setClipboardAutoDetect(enabled: Boolean) = viewModelScope.launch { repository.setClipboardAutoDetect(enabled) }
    fun setDefaultUserAgentPreset(preset: UserAgentPreset) = viewModelScope.launch { repository.setDefaultUserAgentPreset(preset) }
    fun setAutoSiteResolver(enabled: Boolean) = viewModelScope.launch { repository.setAutoSiteResolver(enabled) }
    fun setMirrorRacingEnabled(enabled: Boolean) = viewModelScope.launch { repository.setMirrorRacingEnabled(enabled) }
    fun setDohEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setDohEnabled(enabled)
        _statusBanner.value = if (enabled) "DNS-over-HTTPS (1.1.1.1 / 8.8.8.8) enabled" else "Switched back to system DNS"
    }
    fun toggleBookmark(title: String, url: String) = viewModelScope.launch { repository.toggleBookmark(title, url) }

    fun extractPdfTextFromTask(taskId: Long) {
        if (taskId in _pdfProcessingTaskIds.value) return
        viewModelScope.launch {
            _pdfProcessingTaskIds.value = _pdfProcessingTaskIds.value + taskId
            repository.extractPdfTextFromTask(taskId)
                .onSuccess { created ->
                    refreshStorageUsage()
                    _statusBanner.value = "Extracted PDF text -> ${created.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "PDF text extraction failed"
                }
            _pdfProcessingTaskIds.value = _pdfProcessingTaskIds.value - taskId
        }
    }

    fun splitPdfTask(taskId: Long, pageRangeExpression: String) {
        if (taskId in _pdfProcessingTaskIds.value) return
        viewModelScope.launch {
            _pdfProcessingTaskIds.value = _pdfProcessingTaskIds.value + taskId
            repository.splitPdfTask(taskId, pageRangeExpression)
                .onSuccess { created ->
                    refreshStorageUsage()
                    _statusBanner.value = "Created split PDF -> ${created.fileName}"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "PDF split failed"
                }
            _pdfProcessingTaskIds.value = _pdfProcessingTaskIds.value - taskId
        }
    }

    private fun computeFilterCounts(tasks: List<TaskWithSegments>): Map<TaskFilter, Int> {
        val counts = HashMap<TaskFilter, Int>(TaskFilter.entries.size)
        counts[TaskFilter.ALL] = tasks.size
        counts[TaskFilter.ACTIVE] = tasks.count { it.task.status.isActive || it.task.status == DownloadStatus.PAUSED }
        counts[TaskFilter.COMPLETED] = tasks.count { it.task.status == DownloadStatus.COMPLETED }
        counts[TaskFilter.VIDEO] = tasks.count { it.task.category == DownloadCategory.VIDEO }
        counts[TaskFilter.ARCHIVE] = tasks.count { it.task.category == DownloadCategory.ARCHIVE }
        counts[TaskFilter.APP] = tasks.count { it.task.category == DownloadCategory.APP }
        counts[TaskFilter.DOCUMENT] = tasks.count { it.task.category == DownloadCategory.DOCUMENT }
        counts[TaskFilter.AUDIO] = tasks.count { it.task.category == DownloadCategory.AUDIO }
        counts[TaskFilter.IMAGE] = tasks.count { it.task.category == DownloadCategory.IMAGE }
        counts[TaskFilter.OTHER] = tasks.count { it.task.category == DownloadCategory.OTHER }
        return counts
    }

    private fun applyFilterAndSort(
        tasks: List<TaskWithSegments>,
        filter: TaskFilter,
        sortMode: SortMode,
        query: String
    ): List<TaskWithSegments> {
        val q = query.trim().lowercase()
        val filtered = tasks.filter { item ->
            val task = item.task
            val matchesFilter = when (filter) {
                TaskFilter.ALL -> true
                TaskFilter.ACTIVE -> task.status.isActive || task.status == DownloadStatus.PAUSED
                TaskFilter.COMPLETED -> task.status == DownloadStatus.COMPLETED
                TaskFilter.VIDEO -> task.category == DownloadCategory.VIDEO
                TaskFilter.ARCHIVE -> task.category == DownloadCategory.ARCHIVE
                TaskFilter.APP -> task.category == DownloadCategory.APP
                TaskFilter.DOCUMENT -> task.category == DownloadCategory.DOCUMENT
                TaskFilter.AUDIO -> task.category == DownloadCategory.AUDIO
                TaskFilter.IMAGE -> task.category == DownloadCategory.IMAGE
                TaskFilter.OTHER -> task.category == DownloadCategory.OTHER
            }
            val matchesQuery = q.isEmpty() ||
                task.fileName.lowercase().contains(q) ||
                task.url.lowercase().contains(q)
            matchesFilter && matchesQuery
        }

        return when (sortMode) {
            SortMode.NEWEST -> filtered.sortedByDescending { it.task.createdAt }
            SortMode.NAME -> filtered.sortedBy { it.task.fileName.lowercase() }
            SortMode.SIZE -> filtered.sortedByDescending { it.task.totalBytes }
            SortMode.PROGRESS -> filtered.sortedByDescending {
                val total = it.task.totalBytes
                if (total > 0L) it.task.downloadedBytes.toDouble() / total.toDouble() else 0.0
            }
        }
    }

    class Factory(private val repository: DownloadRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return VeloxViewModel(repository) as T
        }
    }
}
