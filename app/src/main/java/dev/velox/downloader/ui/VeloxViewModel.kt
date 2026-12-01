package dev.velox.downloader.ui

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.data.model.SortMode
import dev.velox.downloader.data.model.TaskFilter
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.data.prefs.VeloxSettings
import dev.velox.downloader.data.repository.DownloadRepository
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.UrlParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ProbeUiState {
    data object Idle : ProbeUiState
    data object Loading : ProbeUiState
    data class Success(val result: ProbeResult) : ProbeUiState
    data class Error(val message: String) : ProbeUiState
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
    val telemetry: EngineTelemetry = EngineTelemetry(),
    val localStorageBytes: Long = 0L,
    val availableStorageBytes: Long = -1L
)

class VeloxViewModel(
    private val repository: DownloadRepository
) : ViewModel() {

    private val _selectedFilter = MutableStateFlow(TaskFilter.ALL)
    private val _sortMode = MutableStateFlow(SortMode.NEWEST)
    private val _searchQuery = MutableStateFlow("")
    private val _storageMetrics = MutableStateFlow(
        repository.localStorageBytes() to repository.availableStorageBytes()
    )

    private val _probeState = MutableStateFlow<ProbeUiState>(ProbeUiState.Idle)
    val probeState: StateFlow<ProbeUiState> = _probeState.asStateFlow()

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

    private var lastDismissedClipboardUrl: String? = null

    private val filterControls = combine(_selectedFilter, _sortMode, _searchQuery, _storageMetrics) { filter, sort, query, storage ->
        FilterControls(filter, sort, query, storage.first, storage.second)
    }

    val uiState: StateFlow<VeloxUiState> = combine(
        repository.allTasks,
        repository.settings,
        repository.telemetry,
        filterControls
    ) { tasks, settings, telemetry, controls ->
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
            telemetry = telemetry,
            localStorageBytes = controls.localBytes,
            availableStorageBytes = controls.availableBytes
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VeloxUiState()
    )

    private data class FilterControls(
        val filter: TaskFilter,
        val sortMode: SortMode,
        val query: String,
        val localBytes: Long,
        val availableBytes: Long
    )

    init {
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
            return
        }
        val firstUrl = UrlParser.extractFirstUrl(rawClipboard)
        if (firstUrl != null &&
            firstUrl != lastDismissedClipboardUrl &&
            uiState.value.allTasks.none { it.task.url == firstUrl }
        ) {
            _clipboardBannerUrl.value = rawClipboard?.trim() ?: firstUrl
        }
    }

    fun dismissClipboardBanner() {
        val current = _clipboardBannerUrl.value
        if (current != null) {
            lastDismissedClipboardUrl = UrlParser.extractFirstUrl(current) ?: current
        }
        _clipboardBannerUrl.value = null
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
    fun resetProbe() { _probeState.value = ProbeUiState.Idle }

    fun probeUrl(url: String, userAgent: String, referer: String, cookieHeader: String = "") {
        val extracted = UrlParser.extractFirstUrl(url)
        if (extracted == null) {
            _probeState.value = ProbeUiState.Error("Enter a valid HTTP or HTTPS URL")
            return
        }
        viewModelScope.launch {
            _probeState.value = ProbeUiState.Loading
            repository.probeUrl(extracted, userAgent, referer, cookieHeader)
                .onSuccess { result -> _probeState.value = ProbeUiState.Success(result) }
                .onFailure { err -> _probeState.value = ProbeUiState.Error(err.message ?: "Unable to reach host") }
        }
    }

    fun enqueueFromInput(
        rawUrlInput: String,
        explicitFileName: String,
        segmentCount: Int,
        userAgent: String,
        referer: String,
        cookieHeader: String,
        expectedChecksum: String
    ): Int {
        val entries = UrlParser.parseBatchInput(rawUrlInput)
        if (entries.isEmpty()) return 0

        val probed = (_probeState.value as? ProbeUiState.Success)?.result
        viewModelScope.launch {
            entries.forEachIndexed { idx, entry ->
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
                val matchProbe = if (idx == 0 && probed != null && probed.originalUrl == entry.url) probed else null
                repository.enqueueDownload(
                    url = entry.url,
                    explicitFileName = name,
                    segmentCount = segmentCount,
                    userAgent = userAgent,
                    referer = referer,
                    cookieHeader = cookieHeader,
                    expectedChecksum = checksum,
                    preProbed = matchProbe
                )
            }
            _probeState.value = ProbeUiState.Idle
            dismissClipboardBanner()
            refreshStorageUsage()
            _statusBanner.value = if (entries.size == 1) {
                "Download started"
            } else {
                "Queued ${entries.size} downloads"
            }
        }
        return entries.size
    }

    fun importLinksFromText(rawText: String) {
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
            _statusBanner.value = "No valid links found in file"
        }
    }

    fun enqueueCapturedResource(
        resource: SniffedResource,
        overrideFileName: String = "",
        segmentCount: Int = uiState.value.settings.defaultSegments
    ) {
        viewModelScope.launch {
            val chosenName = overrideFileName.trim().ifBlank { resource.fileName }
            repository.enqueueDownload(
                url = resource.url,
                explicitFileName = chosenName,
                segmentCount = segmentCount,
                userAgent = resource.userAgent.ifBlank { uiState.value.settings.defaultUserAgentPreset.value },
                referer = resource.referer,
                cookieHeader = resource.cookies
            )
            refreshStorageUsage()
            _statusBanner.value = "Downloading $chosenName"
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

    fun pauseTask(taskId: Long) = viewModelScope.launch { repository.pauseTask(taskId) }
    fun resumeTask(taskId: Long) = viewModelScope.launch { repository.resumeTask(taskId) }
    fun retryTask(taskId: Long) = viewModelScope.launch { repository.retryTask(taskId) }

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
            val count = repository.clearTempPartFiles()
            refreshStorageUsage()
            _statusBanner.value = if (count > 0) {
                "Cleared $count incomplete temp file${if (count == 1) "" else "s"}"
            } else {
                "No orphaned temp files found"
            }
        }
    }

    fun verifySha256(taskId: Long) {
        if (taskId in _hashingTaskIds.value) return
        viewModelScope.launch {
            _hashingTaskIds.value = _hashingTaskIds.value + taskId
            repository.computeFileSha256(taskId)
                .onFailure { err -> _statusBanner.value = err.message ?: "Checksum failed" }
            _hashingTaskIds.value = _hashingTaskIds.value - taskId
        }
    }

    fun refreshStorageUsage() {
        _storageMetrics.value = repository.localStorageBytes() to repository.availableStorageBytes()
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
    fun setClipboardAutoDetect(enabled: Boolean) = viewModelScope.launch { repository.setClipboardAutoDetect(enabled) }
    fun setDefaultUserAgentPreset(preset: UserAgentPreset) = viewModelScope.launch { repository.setDefaultUserAgentPreset(preset) }
    fun toggleBookmark(title: String, url: String) = viewModelScope.launch { repository.toggleBookmark(title, url) }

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
