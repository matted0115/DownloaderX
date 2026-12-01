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
    val localStorageBytes: Long = 0L
)

class VeloxViewModel(
    private val repository: DownloadRepository
) : ViewModel() {

    private val _selectedFilter = MutableStateFlow(TaskFilter.ALL)
    private val _sortMode = MutableStateFlow(SortMode.NEWEST)
    private val _searchQuery = MutableStateFlow("")
    private val _storageBytes = MutableStateFlow(repository.localStorageBytes())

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

    private val filterControls = combine(_selectedFilter, _sortMode, _searchQuery, _storageBytes) { filter, sort, query, storage ->
        FilterControls(filter, sort, query, storage)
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
            localStorageBytes = controls.storageBytes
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
        val storageBytes: Long
    )

    fun setFilter(filter: TaskFilter) {
        _selectedFilter.value = filter
    }

    fun setSortMode(mode: SortMode) {
        _sortMode.value = mode
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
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

    fun showBanner(message: String) {
        _statusBanner.value = message
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun resetProbe() {
        _probeState.value = ProbeUiState.Idle
    }

    fun probeUrl(url: String, userAgent: String, referer: String, cookieHeader: String = "") {
        val trimmed = url.trim()
        if (!UrlParser.isSupportedHttpUrl(trimmed)) {
            _probeState.value = ProbeUiState.Error("Enter a valid HTTP or HTTPS URL")
            return
        }
        viewModelScope.launch {
            _probeState.value = ProbeUiState.Loading
            repository.probeUrl(trimmed, userAgent, referer, cookieHeader)
                .onSuccess { result ->
                    _probeState.value = ProbeUiState.Success(result)
                }
                .onFailure { err ->
                    _probeState.value = ProbeUiState.Error(err.message ?: "Unable to reach host")
                }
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
            refreshStorageUsage()
        }
        return entries.size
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
            _statusBanner.value = "Started downloading $chosenName"
        }
    }

    fun importBlobDownload(
        fileName: String,
        mimeType: String,
        sourceUrl: String,
        bytes: ByteArray
    ) {
        viewModelScope.launch {
            repository.importBlobBytes(fileName, mimeType, sourceUrl, bytes)
                .onSuccess {
                    refreshStorageUsage()
                    _statusBanner.value = "Saved $fileName"
                }
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Failed to save captured file"
                }
        }
    }

    fun pauseTask(taskId: Long) {
        viewModelScope.launch { repository.pauseTask(taskId) }
    }

    fun resumeTask(taskId: Long) {
        viewModelScope.launch { repository.resumeTask(taskId) }
    }

    fun retryTask(taskId: Long) {
        viewModelScope.launch { repository.retryTask(taskId) }
    }

    fun deleteTask(taskId: Long, deleteFileFromDisk: Boolean) {
        viewModelScope.launch {
            repository.deleteTask(taskId, deleteFileFromDisk)
            refreshStorageUsage()
        }
    }

    fun pauseAll() {
        viewModelScope.launch { repository.pauseAll() }
    }

    fun resumeAll() {
        viewModelScope.launch { repository.resumeAll() }
    }

    fun clearCompleted() {
        viewModelScope.launch {
            repository.clearCompleted()
            refreshStorageUsage()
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
                .onFailure { err ->
                    _statusBanner.value = err.message ?: "Checksum calculation failed"
                }
            _hashingTaskIds.value = _hashingTaskIds.value - taskId
        }
    }

    fun refreshStorageUsage() {
        _storageBytes.value = repository.localStorageBytes()
    }

    // Settings mutations
    fun setTurboModeEnabled(enabled: Boolean) = viewModelScope.launch { repository.setTurboModeEnabled(enabled) }
    fun setDefaultSegments(value: Int) = viewModelScope.launch { repository.setDefaultSegments(value) }
    fun setMaxConcurrentTasks(value: Int) = viewModelScope.launch { repository.setMaxConcurrentTasks(value) }
    fun setGlobalSpeedLimitKbps(value: Long) = viewModelScope.launch { repository.setGlobalSpeedLimitKbps(value) }
    fun setWifiOnly(enabled: Boolean) = viewModelScope.launch { repository.setWifiOnly(enabled) }
    fun setAutoRetry(enabled: Boolean) = viewModelScope.launch { repository.setAutoRetry(enabled) }
    fun setWorkStealingEnabled(enabled: Boolean) = viewModelScope.launch { repository.setWorkStealingEnabled(enabled) }
    fun setExportToPublicDownloads(enabled: Boolean) = viewModelScope.launch { repository.setExportToPublicDownloads(enabled) }
    fun setBufferSizeKb(value: Int) = viewModelScope.launch { repository.setBufferSizeKb(value) }
    fun setDesktopModeBrowser(enabled: Boolean) = viewModelScope.launch { repository.setDesktopModeBrowser(enabled) }
    fun setDefaultUserAgentPreset(preset: UserAgentPreset) = viewModelScope.launch { repository.setDefaultUserAgentPreset(preset) }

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
