package dev.velox.downloader.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.TaskWithSegments
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.engine.EngineTelemetry
import dev.velox.downloader.engine.PdfBoxStudioEngine
import dev.velox.downloader.ui.DocumentCaptureUiState
import dev.velox.downloader.ui.VeloxViewModel
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OpenFileOutcome
import dev.velox.downloader.ui.components.VeloxBottomNavBar
import dev.velox.downloader.ui.components.VeloxNavigationRail
import dev.velox.downloader.ui.components.VeloxTab
import dev.velox.downloader.ui.screens.AddDownloadSheet
import dev.velox.downloader.ui.screens.ArticleExportSheet
import dev.velox.downloader.ui.screens.BrowserScreen
import dev.velox.downloader.ui.screens.DocumentCaptureSheet
import dev.velox.downloader.ui.screens.DownloadsScreen
import dev.velox.downloader.ui.screens.InAppFileViewerOverlay
import dev.velox.downloader.ui.screens.ModelsStudioSheet
import dev.velox.downloader.ui.screens.SettingsScreen
import dev.velox.downloader.ui.screens.SpeedControlSheet
import dev.velox.downloader.ui.screens.StreamQualitySheet
import dev.velox.downloader.ui.screens.TaskDetailSheet
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
data object DownloadsRoute

@Serializable
data object BrowserRoute

@Serializable
data object SettingsRoute

@Composable
fun VeloxApp(
    viewModel: VeloxViewModel
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val pendingIncomingUrl by viewModel.pendingIncomingUrl.collectAsStateWithLifecycle()
    val browserLaunchUrl by viewModel.browserLaunchUrl.collectAsStateWithLifecycle()
    val clipboardBannerUrl by viewModel.clipboardBannerUrl.collectAsStateWithLifecycle()
    val clipboardProbe by viewModel.clipboardProbe.collectAsStateWithLifecycle()
    val browserHistory by viewModel.browserHistory.collectAsStateWithLifecycle()
    val customModels by viewModel.customModels.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var showSpeedSheet by rememberSaveable { mutableStateOf(false) }
    var showModelsStudio by rememberSaveable { mutableStateOf(false) }
    var addSheetInitialUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTaskId by rememberSaveable { mutableStateOf<Long?>(null) }
    var previewTaskId by rememberSaveable { mutableStateOf<Long?>(null) }
    var activeBrowserUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var activeBrowserWebView by remember { mutableStateOf<WebView?>(null) }

    val importMimeTypes = remember {
        arrayOf(
            "text/plain",
            "text/html",
            "application/xhtml+xml",
            "application/xml",
            "text/xml",
            "application/metalink4+xml",
            "application/metalink+xml",
            "text/*"
        )
    }

    fun openTaskFile(task: DownloadTaskEntity) {
        when (FormatUtils.openDownloadedFile(context, task)) {
            OpenFileOutcome.OPENED -> Unit
            OpenFileOutcome.NO_APP_FOUND -> {
                if (FormatUtils.detectPreviewKind(task) != null) {
                    previewTaskId = task.id
                } else {
                    viewModel.showBanner("No app installed to open ${task.fileName}")
                }
            }
            OpenFileOutcome.FILE_MISSING -> {
                viewModel.showBanner("File missing on storage — tap Retry to re-download")
            }
        }
    }

    fun shareTaskFile(task: DownloadTaskEntity) {
        if (!FormatUtils.shareDownloadedFile(context, task)) {
            viewModel.showBanner("Unable to share file — check if file still exists")
        }
    }

    var notificationsGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = FormatUtils.readTextFromUri(context, uri)
            val fileName = FormatUtils.resolveFileNameFromUri(context, uri)
            if (!text.isNullOrBlank()) {
                viewModel.importFileText(text, fileName)
            } else {
                viewModel.showBanner("Could not read selected file")
            }
        }
    }

    fun navigateToTab(tab: VeloxTab) {
        val targetRoute: Any = when (tab) {
            VeloxTab.DOWNLOADS -> DownloadsRoute
            VeloxTab.BROWSER -> BrowserRoute
            VeloxTab.SETTINGS -> SettingsRoute
        }
        navController.navigate(targetRoute) {
            popUpTo(navController.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(Unit) {
        if (!notificationsGranted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(pendingIncomingUrl) {
        if (!pendingIncomingUrl.isNullOrBlank()) {
            addSheetInitialUrl = viewModel.consumeIncomingUrl()
            showAddSheet = true
        }
    }

    // Safely dismiss active modal sheets before routing to Browser to prevent Window/Sheet teardown races
    LaunchedEffect(browserLaunchUrl) {
        val url = viewModel.consumeBrowserLaunchUrl()
        if (!url.isNullOrBlank()) {
            showAddSheet = false
            addSheetInitialUrl = null
            showSpeedSheet = false
            showModelsStudio = false
            selectedTaskId = null
            activeBrowserUrl = url
            navigateToTab(VeloxTab.BROWSER)
        }
    }

    LaunchedEffect(statusBanner) {
        statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = navBackStackEntry?.destination
    val currentTab = when {
        currentDest?.hasRoute<BrowserRoute>() == true -> VeloxTab.BROWSER
        currentDest?.hasRoute<SettingsRoute>() == true -> VeloxTab.SETTINGS
        else -> VeloxTab.DOWNLOADS
    }

    LaunchedEffect(currentTab) {
        if (currentTab == VeloxTab.SETTINGS || currentTab == VeloxTab.BROWSER) {
            viewModel.refreshStorageUsage()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
    ) {
        val isWideScreen = maxWidth >= 600.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (isWideScreen) {
                ScopedNavigationRail(
                    selectedTab = currentTab,
                    telemetryFlow = viewModel.telemetry,
                    onSelectTab = ::navigateToTab,
                    onQuickAdd = {
                        addSheetInitialUrl = null
                        showAddSheet = true
                    }
                )
            }

            Scaffold(
                modifier = Modifier.weight(1f),
                containerColor = VeloxColors.PitchBlack,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = if (isWideScreen) Modifier.navigationBarsPadding() else Modifier
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = VeloxColors.ObsidianElevated,
                            contentColor = VeloxColors.TextPrimary,
                            actionColor = VeloxColors.CyanPrimary,
                            shape = RoundedCornerShape(16.dp)
                        )
                    }
                },
                bottomBar = {
                    if (!isWideScreen) {
                        ScopedBottomNavBar(
                            selectedTab = currentTab,
                            telemetryFlow = viewModel.telemetry,
                            onSelectTab = ::navigateToTab
                        )
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(VeloxColors.PitchBlack)
                        .padding(bottom = innerPadding.calculateBottomPadding())
                        .then(if (isWideScreen) Modifier.displayCutoutPadding() else Modifier)
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = DownloadsRoute,
                        enterTransition = { fadeIn(animationSpec = tween(140)) },
                        exitTransition = { fadeOut(animationSpec = tween(100)) }
                    ) {
                        composable<DownloadsRoute> {
                            DownloadsScreen(
                                uiState = uiState,
                                telemetryFlow = viewModel.telemetry,
                                isWideScreen = isWideScreen,
                                clipboardUrl = clipboardBannerUrl,
                                clipboardProbe = clipboardProbe,
                                onDismissClipboard = viewModel::dismissClipboardBanner,
                                onSaveClipboardArticleAsPdf = { url -> viewModel.extractArticleFromUrl(url) },
                                onInspectClipboardStream = { url -> viewModel.inspectStream(url) },
                                onFilterSelected = viewModel::setFilter,
                                onSortSelected = viewModel::setSortMode,
                                onSearchQueryChanged = viewModel::setSearchQuery,
                                onOpenAddSheet = { initial ->
                                    addSheetInitialUrl = initial
                                    showAddSheet = true
                                },
                                onOpenSpeedSheet = { showSpeedSheet = true },
                                onOpenBrowser = { navigateToTab(VeloxTab.BROWSER) },
                                onImportTxtFile = { importFileLauncher.launch(importMimeTypes) },
                                onOpenTaskDetail = { taskId -> selectedTaskId = taskId },
                                onOpenFile = ::openTaskFile,
                                onPauseTask = viewModel::pauseTask,
                                onStopAndSaveLiveTask = viewModel::stopAndSaveLiveTask,
                                onResumeTask = viewModel::resumeTask,
                                onRetryTask = viewModel::retryTask,
                                onPauseAll = viewModel::pauseAll,
                                onResumeAll = viewModel::resumeAll,
                                onClearCompleted = viewModel::clearCompleted,
                                onBatchPause = viewModel::pauseTasks,
                                onBatchResume = viewModel::resumeTasks,
                                onBatchDelete = viewModel::deleteTasks,
                                onMergePdfs = viewModel::mergeSelectedPdfs,
                                onZipSelected = viewModel::zipSelectedTasks
                            )
                        }

                        composable<BrowserRoute> {
                            BrowserScreen(
                                initialUrl = activeBrowserUrl,
                                isWideScreen = isWideScreen,
                                defaultSegments = uiState.settings.defaultSegments,
                                desktopMode = uiState.settings.desktopModeBrowser,
                                adBlockEnabled = uiState.settings.adBlockEnabled,
                                ephemeralMode = uiState.settings.ephemeralBrowserMode,
                                browserDataBytes = uiState.storageBreakdown.browserDataBytes,
                                availableStorageBytes = uiState.availableStorageBytes,
                                bookmarks = uiState.settings.bookmarks,
                                browserHistory = browserHistory,
                                onUrlChanged = { activeBrowserUrl = it },
                                onRecordHistory = viewModel::recordBrowserVisit,
                                onDeleteHistoryEntry = viewModel::deleteBrowserHistoryEntry,
                                onClearHistory = viewModel::clearBrowserHistory,
                                onShredBrowserData = viewModel::purgeBrowserData,
                                onToggleDesktopMode = viewModel::setDesktopModeBrowser,
                                onToggleBookmark = viewModel::toggleBookmark,
                                onProbeResourceSize = viewModel::probeSniffedResourceSize,
                                onDownloadCaptured = { resource, fileName, segments, preProbed ->
                                    viewModel.enqueueCapturedResource(resource, fileName, segments, preProbed)
                                },
                                onInspectStream = { resource ->
                                    viewModel.inspectStream(
                                        url = resource.url,
                                        userAgent = resource.userAgent,
                                        referer = resource.referer,
                                        cookieHeader = resource.cookies
                                    )
                                },
                                onBatchDownloadCaptured = { resources, probes, segments ->
                                    viewModel.enqueueCapturedResources(resources, probes, segments)
                                },
                                onCaptureArticleHtml = { html, url ->
                                    viewModel.extractArticleFromHtml(html, url)
                                },
                                onUniversalPageScanned = { payload, html, url, ref, cookies, ua ->
                                    viewModel.onBrowserUniversalScan(payload, html, url, ref, cookies, ua)
                                },
                                onWebViewReady = { wv -> activeBrowserWebView = wv },
                                onOpenModelsStudio = { showModelsStudio = true },
                                onBlobDownloaded = { fileName, mimeType, sourceUrl, bytes ->
                                    viewModel.importBlobDownload(fileName, mimeType, sourceUrl, bytes)
                                },
                                onBlobFileDownloaded = { fileName, mimeType, sourceUrl, tempFile ->
                                    viewModel.importBlobFile(fileName, mimeType, sourceUrl, tempFile)
                                },
                                onBannerMessage = viewModel::showBanner
                            )
                        }

                        composable<SettingsRoute> {
                            SettingsScreen(
                                uiState = uiState,
                                customModels = customModels,
                                isWideScreen = isWideScreen,
                                notificationsGranted = notificationsGranted,
                                onRequestNotifications = {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                                onOpenModelsStudio = { showModelsStudio = true },
                                onSetTurboMode = viewModel::setTurboModeEnabled,
                                onSetDefaultSegments = viewModel::setDefaultSegments,
                                onSetMaxConcurrent = viewModel::setMaxConcurrentTasks,
                                onSetSpeedLimitKbps = viewModel::setGlobalSpeedLimitKbps,
                                onSetWorkStealing = viewModel::setWorkStealingEnabled,
                                onSetAutoSiteResolver = viewModel::setAutoSiteResolver,
                                onSetMirrorRacing = viewModel::setMirrorRacingEnabled,
                                onSetDohEnabled = viewModel::setDohEnabled,
                                onSetBufferSizeKb = viewModel::setBufferSizeKb,
                                onSetWifiOnly = viewModel::setWifiOnly,
                                onSetPauseOnLowBattery = viewModel::setPauseOnLowBattery,
                                onSetAutoRetry = viewModel::setAutoRetry,
                                onSetClipboardAutoDetect = viewModel::setClipboardAutoDetect,
                                onSetAdBlock = viewModel::setAdBlockEnabled,
                                onSetEphemeralBrowser = viewModel::setEphemeralBrowserMode,
                                onSetDesktopBrowser = viewModel::setDesktopModeBrowser,
                                onSetPublicExport = viewModel::setExportToPublicDownloads,
                                onSetDefaultUserAgent = viewModel::setDefaultUserAgentPreset,
                                onImportTxtFile = { importFileLauncher.launch(importMimeTypes) },
                                onClearTempFiles = viewModel::clearTempFiles,
                                onPurgeBrowserData = { viewModel.purgeBrowserData(silent = false) },
                                onClearHistory = viewModel::clearBrowserHistory
                            )
                        }
                    }
                }
            }
        }

        val previewItem = previewTaskId?.let { id ->
            uiState.allTasks.firstOrNull { it.task.id == id }?.task
        }
        val previewKind = previewItem?.let { FormatUtils.detectPreviewKind(it) }
        LaunchedEffect(previewTaskId, previewItem, previewKind) {
            if (previewTaskId != null && (previewItem == null || previewKind == null)) {
                previewTaskId = null
            }
        }
        if (previewItem != null && previewKind != null) {
            InAppFileViewerOverlay(
                task = previewItem,
                previewKind = previewKind,
                onOpenExternally = {
                    val outcome = FormatUtils.openDownloadedFile(context, previewItem)
                    if (outcome == OpenFileOutcome.NO_APP_FOUND) {
                        viewModel.showBanner("No external app installed for ${previewItem.fileName}")
                    } else if (outcome == OpenFileOutcome.FILE_MISSING) {
                        viewModel.showBanner("File missing on storage")
                    }
                },
                onShare = { shareTaskFile(previewItem) },
                onDismiss = { previewTaskId = null }
            )
        }
    }

    if (showSpeedSheet) {
        ScopedSpeedControlSheet(
            viewModel = viewModel,
            uiState = uiState,
            onDismiss = { showSpeedSheet = false }
        )
    }

    if (showAddSheet) {
        ScopedAddDownloadSheet(
            viewModel = viewModel,
            initialUrl = addSheetInitialUrl,
            defaultSegments = uiState.settings.defaultSegments,
            defaultUserAgent = uiState.settings.defaultUserAgentPreset,
            availableStorageBytes = uiState.availableStorageBytes,
            onImportFile = {
                showAddSheet = false
                importFileLauncher.launch(importMimeTypes)
            },
            onDismiss = {
                showAddSheet = false
                addSheetInitialUrl = null
            }
        )
    }

    ScopedArticleExportSheet(viewModel = viewModel)

    ScopedStreamQualitySheet(
        viewModel = viewModel,
        defaultSegments = uiState.settings.defaultSegments
    )

    ScopedDocumentCaptureSheet(
        viewModel = viewModel,
        defaultSegments = uiState.settings.defaultSegments,
        defaultUserAgentValue = uiState.settings.defaultUserAgentPreset.value,
        activeBrowserWebView = activeBrowserWebView,
        activeBrowserUrl = activeBrowserUrl,
        isOnBrowserTab = currentTab == VeloxTab.BROWSER,
        onOpenModelsStudio = { showModelsStudio = true }
    )

    if (showModelsStudio) {
        ScopedModelsStudioSheet(
            viewModel = viewModel,
            onDismiss = { showModelsStudio = false }
        )
    }

    val detailItem = selectedTaskId?.let { id ->
        uiState.allTasks.firstOrNull { it.task.id == id }
    }
    if (detailItem != null) {
        ScopedTaskDetailSheet(
            viewModel = viewModel,
            item = detailItem,
            onOpenFile = { openTaskFile(detailItem.task) },
            onPreviewInApp = {
                selectedTaskId = null
                previewTaskId = detailItem.task.id
            },
            onShareFile = { shareTaskFile(detailItem.task) },
            onDelete = { deleteFile ->
                val id = detailItem.task.id
                selectedTaskId = null
                viewModel.deleteTask(id, deleteFile)
            },
            onDismiss = { selectedTaskId = null }
        )
    }
}

@Composable
private fun ScopedSpeedControlSheet(
    viewModel: VeloxViewModel,
    uiState: dev.velox.downloader.ui.VeloxUiState,
    onDismiss: () -> Unit
) {
    val benchmarkState by viewModel.benchmarkState.collectAsStateWithLifecycle()
    SpeedControlSheet(
        uiState = uiState,
        telemetryFlow = viewModel.telemetry,
        benchmarkState = benchmarkState,
        onSetSpeedLimitKbps = viewModel::setGlobalSpeedLimitKbps,
        onRunBenchmark = viewModel::runNetworkBenchmark,
        onCancelBenchmark = viewModel::cancelNetworkBenchmark,
        onApplyRecommendation = viewModel::applyBenchmarkRecommendation,
        onDismiss = onDismiss
    )
}

@Composable
private fun ScopedAddDownloadSheet(
    viewModel: VeloxViewModel,
    initialUrl: String?,
    defaultSegments: Int,
    defaultUserAgent: UserAgentPreset,
    availableStorageBytes: Long,
    onImportFile: () -> Unit,
    onDismiss: () -> Unit
) {
    val probeState by viewModel.probeState.collectAsStateWithLifecycle()
    val siteResolveState by viewModel.siteResolveState.collectAsStateWithLifecycle()
    val batchProbeResults by viewModel.batchProbeResults.collectAsStateWithLifecycle()
    val isBatchProbing by viewModel.isBatchProbing.collectAsStateWithLifecycle()

    AddDownloadSheet(
        initialUrl = initialUrl,
        defaultSegments = defaultSegments,
        defaultUserAgent = defaultUserAgent,
        availableStorageBytes = availableStorageBytes,
        probeState = probeState,
        siteResolveState = siteResolveState,
        batchProbeResults = batchProbeResults,
        isBatchProbing = isBatchProbing,
        onProbeUrl = viewModel::probeUrl,
        onProbeBatch = viewModel::probeBatchUrls,
        onResetProbe = viewModel::resetProbe,
        onResolveSmartSource = viewModel::resolveSmartSource,
        onClearSiteResolve = viewModel::clearSiteResolveState,
        onEnqueueResolvedAssets = { assets, segments, priority ->
            viewModel.enqueueResolvedAssets(assets, segments, priority)
            onDismiss()
        },
        onImportFile = onImportFile,
        onSaveArticleAsPdf = { url, ua, referer, cookie ->
            onDismiss()
            viewModel.resetProbe()
            viewModel.clearSiteResolveState()
            viewModel.extractArticleFromUrl(url, ua, referer, cookie)
        },
        onScanGalleryAndDocs = { url, ua, referer, cookie ->
            onDismiss()
            viewModel.resetProbe()
            viewModel.clearSiteResolveState()
            viewModel.scanUrlForGalleryAndDocs(url, ua, referer, cookie)
        },
        onInspectStream = { url, ua, referer, cookie ->
            onDismiss()
            viewModel.resetProbe()
            viewModel.clearSiteResolveState()
            viewModel.inspectStream(url, ua, referer, cookie)
        },
        onOpenInBrowser = { targetUrl ->
            onDismiss()
            viewModel.requestOpenInBrowser(targetUrl)
        },
        onSubmit = { rawInput, fileName, segments, userAgent, referer, cookieHeader, checksum, priority, mirrorUrls, allowRawHtml ->
            val count = viewModel.enqueueFromInput(
                rawUrlInput = rawInput,
                explicitFileName = fileName,
                segmentCount = segments,
                userAgent = userAgent,
                referer = referer,
                cookieHeader = cookieHeader,
                expectedChecksum = checksum,
                priority = priority,
                extraMirrorUrls = mirrorUrls,
                allowRawHtml = allowRawHtml
            )
            if (count > 0) {
                onDismiss()
            }
        },
        onDismiss = onDismiss
    )
}

@Composable
private fun ScopedArticleExportSheet(viewModel: VeloxViewModel) {
    val articleState by viewModel.articleState.collectAsStateWithLifecycle()
    ArticleExportSheet(
        state = articleState,
        onExport = viewModel::exportArticle,
        onDismiss = viewModel::clearArticleState
    )
}

@Composable
private fun ScopedStreamQualitySheet(
    viewModel: VeloxViewModel,
    defaultSegments: Int
) {
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    StreamQualitySheet(
        state = streamState,
        defaultSegments = defaultSegments,
        onConfirmDownload = viewModel::enqueueStreamDownload,
        onDismiss = viewModel::clearStreamState
    )
}

@Composable
private fun ScopedDocumentCaptureSheet(
    viewModel: VeloxViewModel,
    defaultSegments: Int,
    defaultUserAgentValue: String,
    activeBrowserWebView: WebView?,
    activeBrowserUrl: String?,
    isOnBrowserTab: Boolean,
    onOpenModelsStudio: () -> Unit
) {
    val context = LocalContext.current
    val documentCaptureState by viewModel.documentCaptureState.collectAsStateWithLifecycle()
    if (documentCaptureState is DocumentCaptureUiState.Idle) return

    val modelAnalysisState by viewModel.modelAnalysisState.collectAsStateWithLifecycle()
    val customModels by viewModel.customModels.collectAsStateWithLifecycle()

    DocumentCaptureSheet(
        captureState = documentCaptureState,
        analysisState = modelAnalysisState,
        aiModels = customModels,
        canPrintWebView = activeBrowserWebView != null && isOnBrowserTab,
        onPrintWebView = {
            if (activeBrowserWebView != null) {
                val title = activeBrowserWebView.title?.ifBlank { activeBrowserUrl.orEmpty() }
                    ?: "DownloaderX_Document"
                val ok = PdfBoxStudioEngine.launchWebViewPrintToPdf(context, activeBrowserWebView, title)
                if (ok) viewModel.clearDocumentCaptureState()
                else viewModel.showBanner("Print-to-PDF service unavailable")
            }
        },
        onIsolateArticle = { bundle ->
            viewModel.clearDocumentCaptureState()
            if (bundle.htmlSnapshot.isNotBlank()) {
                viewModel.extractArticleFromHtml(bundle.htmlSnapshot, bundle.pageUrl)
            } else {
                viewModel.extractArticleFromUrl(
                    url = bundle.pageUrl,
                    userAgent = bundle.userAgent.ifBlank { defaultUserAgentValue },
                    referer = bundle.referer,
                    cookieHeader = bundle.cookieHeader
                )
            }
        },
        onCompileGalleryToPdf = { bundle, items, options ->
            viewModel.compileGalleryItemsToPdf(bundle, items, options)
        },
        onDownloadGalleryItems = { bundle, items ->
            viewModel.downloadGalleryItems(bundle, items)
            viewModel.clearDocumentCaptureState()
        },
        onRunAiAnalysis = { bundle, model ->
            viewModel.analyzeCaptureWithModel(bundle, model)
        },
        onDownloadExtractedLinks = { links ->
            if (links.isNotEmpty()) {
                viewModel.enqueueFromInput(
                    rawUrlInput = links.joinToString("\n"),
                    explicitFileName = "",
                    segmentCount = defaultSegments,
                    userAgent = defaultUserAgentValue,
                    referer = "",
                    cookieHeader = "",
                    expectedChecksum = ""
                )
            }
        },
        onOpenModelsStudio = onOpenModelsStudio,
        onDismiss = viewModel::clearDocumentCaptureState
    )
}

@Composable
private fun ScopedModelsStudioSheet(
    viewModel: VeloxViewModel,
    onDismiss: () -> Unit
) {
    val customModels by viewModel.customModels.collectAsStateWithLifecycle()
    val modelTestResults by viewModel.modelTestResults.collectAsStateWithLifecycle()
    val testingModelIds by viewModel.testingModelIds.collectAsStateWithLifecycle()

    ModelsStudioSheet(
        models = customModels,
        testResults = modelTestResults,
        testingIds = testingModelIds,
        onSaveModel = viewModel::saveCustomModel,
        onDeleteModel = viewModel::deleteCustomModel,
        onToggleEnabled = viewModel::toggleCustomModelEnabled,
        onSetDefault = viewModel::setDefaultCustomModel,
        onTestModel = viewModel::testCustomModel,
        onExportJson = viewModel::exportModelsJson,
        onImportJson = viewModel::importModelsJson,
        onShowToast = viewModel::showBanner,
        onDismiss = onDismiss
    )
}

@Composable
private fun ScopedTaskDetailSheet(
    viewModel: VeloxViewModel,
    item: TaskWithSegments,
    onOpenFile: () -> Unit,
    onPreviewInApp: () -> Unit,
    onShareFile: () -> Unit,
    onDelete: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val hashingTaskIds by viewModel.hashingTaskIds.collectAsStateWithLifecycle()
    val extractingAudioTaskIds by viewModel.extractingAudioTaskIds.collectAsStateWithLifecycle()
    val remuxingTaskIds by viewModel.remuxingTaskIds.collectAsStateWithLifecycle()
    val extractingArchiveTaskIds by viewModel.extractingArchiveTaskIds.collectAsStateWithLifecycle()
    val pdfProcessingTaskIds by viewModel.pdfProcessingTaskIds.collectAsStateWithLifecycle()

    val taskId = item.task.id
    TaskDetailSheet(
        item = item,
        telemetryFlow = viewModel.telemetry,
        isHashing = taskId in hashingTaskIds,
        isExtractingAudio = taskId in extractingAudioTaskIds,
        isRemuxing = taskId in remuxingTaskIds,
        isExtractingArchive = taskId in extractingArchiveTaskIds,
        isProcessingPdf = taskId in pdfProcessingTaskIds,
        onOpenFile = onOpenFile,
        onPreviewInApp = onPreviewInApp,
        onShareFile = onShareFile,
        onPause = { viewModel.pauseTask(taskId) },
        onStopAndSaveLive = { viewModel.stopAndSaveLiveTask(taskId) },
        onResume = { viewModel.resumeTask(taskId) },
        onRetry = { viewModel.retryTask(taskId) },
        onPrioritize = { viewModel.prioritizeTask(taskId) },
        onSetPriority = { priority -> viewModel.setTaskPriority(taskId, priority) },
        onUpdateMirrors = { raw -> viewModel.updateTaskMirrors(taskId, raw) },
        onExtractAudio = { fmt -> viewModel.extractAudioFromTask(taskId, fmt) },
        onRemuxToMp4 = { viewModel.remuxTaskToMp4(taskId) },
        onMuteVideo = { viewModel.muteVideoTask(taskId) },
        onCompressVideo = { preset -> viewModel.compressVideoTask(taskId, preset) },
        onNormalizeAudio = { viewModel.normalizeAudioTask(taskId) },
        onTrimMedia = { start, end -> viewModel.trimMediaTask(taskId, start, end) },
        onExportGif = { start, dur -> viewModel.exportGifFromTask(taskId, start, dur) },
        onCaptureVideoFrame = { ts -> viewModel.captureVideoFrame(taskId, ts) },
        onInspectArchive = viewModel::inspectArchiveTask,
        onExtractArchive = { viewModel.extractArchiveTask(taskId) },
        onInspectPdf = viewModel::inspectPdfTask,
        onExtractPdfText = { viewModel.extractPdfTextFromTask(taskId) },
        onSplitPdfPages = { range -> viewModel.splitPdfTask(taskId, range) },
        onUpdateUrl = { newUrl -> viewModel.updateTaskUrl(taskId, newUrl) },
        onRename = { newName -> viewModel.renameTask(taskId, newName) },
        onVerifyHash = { algo, expected -> viewModel.verifyFileHash(taskId, algo, expected) },
        onInspectLocalMedia = viewModel::inspectLocalMedia,
        onCopySuccess = viewModel::showBanner,
        onDelete = onDelete,
        onDismiss = onDismiss
    )
}

@Composable
private fun ScopedBottomNavBar(
    selectedTab: VeloxTab,
    telemetryFlow: StateFlow<EngineTelemetry>,
    onSelectTab: (VeloxTab) -> Unit
) {
    val activeCount by remember(telemetryFlow) {
        telemetryFlow.map { it.activeTaskCount }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = telemetryFlow.value.activeTaskCount)

    VeloxBottomNavBar(
        selectedTab = selectedTab,
        activeCount = activeCount,
        onSelectTab = onSelectTab
    )
}

@Composable
private fun ScopedNavigationRail(
    selectedTab: VeloxTab,
    telemetryFlow: StateFlow<EngineTelemetry>,
    onSelectTab: (VeloxTab) -> Unit,
    onQuickAdd: () -> Unit
) {
    val railMetrics by remember(telemetryFlow) {
        telemetryFlow.map { it.activeTaskCount to it.aggregateSpeedBytesPerSec }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = telemetryFlow.value.activeTaskCount to telemetryFlow.value.aggregateSpeedBytesPerSec
    )

    VeloxNavigationRail(
        selectedTab = selectedTab,
        activeCount = railMetrics.first,
        aggregateSpeedBytesPerSec = railMetrics.second,
        onSelectTab = onSelectTab,
        onQuickAdd = onQuickAdd
    )
}
