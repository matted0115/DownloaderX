package dev.velox.downloader.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Message
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.velox.downloader.R
import dev.velox.downloader.data.model.BrowserBookmark
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.engine.PdfBoxStudioEngine
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.engine.WebDownloadSniffer
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.theme.VeloxColors
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private const val MAX_STAGED_BLOB_BYTES = 134_217_728L // 128 MB hard safety cap

private class StagedBlobTransfer(
    val fileName: String,
    val mimeType: String,
    val tempFile: File,
    val outStream: BufferedOutputStream,
    val bytesWritten: AtomicLong = AtomicLong(0L)
)

private fun headerIgnoreCase(headers: Map<String, String>?, name: String): String {
    if (headers.isNullOrEmpty()) return ""
    headers[name]?.let { return it }
    for ((k, v) in headers) {
        if (k.equals(name, ignoreCase = true)) return v
    }
    return ""
}

/**
 * Unobstructed AMOLED Capture Browser:
 * - Zero floating overlays inside the webpage viewport so reading & watching remain 100% clean
 * - Sleek non-overlapping bottom browser action bar (Back, Forward, History, Article -> PDF, Caught Media, Tools)
 * - Automatic browsing history persisted in Room with oldest-entry auto-pruning (latest 250)
 * - Deep JS capture: chunked Blob transfer (up to 128 MB), WebRTC/MSE MediaRecorder, full-res Gallery scanner,
 *   LL-HLS/DASH/RTMP/RTSP detection, and interactive Pop-up Download resolver
 */
@Composable
fun BrowserScreen(
    initialUrl: String?,
    isWideScreen: Boolean,
    defaultSegments: Int,
    desktopMode: Boolean,
    adBlockEnabled: Boolean,
    ephemeralMode: Boolean,
    browserDataBytes: Long,
    availableStorageBytes: Long,
    bookmarks: List<BrowserBookmark>,
    browserHistory: List<BrowserHistoryEntity>,
    onUrlChanged: (String?) -> Unit,
    onRecordHistory: (url: String, title: String) -> Unit,
    onDeleteHistoryEntry: (Long) -> Unit,
    onClearHistory: () -> Unit,
    onShredBrowserData: (silent: Boolean) -> Unit,
    onToggleDesktopMode: (Boolean) -> Unit,
    onToggleBookmark: (title: String, url: String) -> Unit,
    onProbeResourceSize: suspend (SniffedResource) -> ProbeResult?,
    onDownloadCaptured: (resource: SniffedResource, fileName: String, segments: Int, preProbed: ProbeResult?) -> Unit,
    onBatchDownloadCaptured: (resources: List<SniffedResource>, resolvedProbes: Map<String, ProbeResult>, segments: Int) -> Unit,
    onInspectStream: (SniffedResource) -> Unit,
    onCaptureArticleHtml: (html: String, sourceUrl: String) -> Unit,
    onUniversalPageScanned: (
        payloadJson: String,
        htmlSnapshot: String,
        pageUrl: String,
        referer: String,
        cookies: String,
        userAgent: String
    ) -> Unit,
    onWebViewReady: (WebView?) -> Unit,
    onOpenModelsStudio: () -> Unit,
    onBlobDownloaded: (fileName: String, mimeType: String, sourceUrl: String, bytes: ByteArray) -> Unit,
    onBlobFileDownloaded: (fileName: String, mimeType: String, sourceUrl: String, tempFile: File) -> Unit,
    onBannerMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val bridgeToken = remember { UUID.randomUUID().toString() }
    val latestAdBlock by rememberUpdatedState(adBlockEnabled)
    val latestEphemeralMode by rememberUpdatedState(ephemeralMode)

    var addressText by remember { mutableStateOf(initialUrl.orEmpty()) }
    var currentUrl by remember { mutableStateOf(initialUrl.orEmpty()) }
    var pageTitle by remember { mutableStateOf("") }
    var pageProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // Multi-Tab Lightweight State (single active WebView for near-zero background RAM & battery drain)
    val tabs = remember {
        mutableStateListOf(
            BrowserTabState(
                id = UUID.randomUUID().toString(),
                url = initialUrl.orEmpty(),
                title = if (initialUrl.isNullOrBlank()) "New Tab" else FormatUtils.hostFromUrl(initialUrl)
            )
        )
    }
    var activeTabId by remember { mutableStateOf(tabs.first().id) }
    var showTabsSheet by remember { mutableStateOf(false) }

    // Find-in-Page state
    var findBarVisible by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findActiveMatch by remember { mutableIntStateOf(0) }
    var findTotalMatches by remember { mutableIntStateOf(0) }

    // Fullscreen HTML5 Video state
    var customVideoView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    // Long-press Link / Image context sheet state (url to isImage)
    var longPressTarget by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    // Interactive Pop-up Window state
    var activePopupView by remember { mutableStateOf<WebView?>(null) }
    var popupUrlDisplay by remember { mutableStateOf("") }
    var popupVisible by remember { mutableStateOf(false) }

    val sniffedList = remember { mutableStateListOf<SniffedResource>() }
    var showDetectedSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showToolsMenu by remember { mutableStateOf(false) }
    var isRecordingVideo by remember { mutableStateOf(false) }
    var readerModeActive by remember { mutableStateOf(false) }
    var addressBarFocused by remember { mutableStateOf(false) }
    var pendingCapture by remember { mutableStateOf<Pair<SniffedResource, ProbeResult?>?>(null) }

    // Active chunked Blob transfers staged on disk in cacheDir
    val stagedBlobs = remember { ConcurrentHashMap<String, StagedBlobTransfer>() }

    val isBookmarked = currentUrl.isNotBlank() && bookmarks.any { it.url.equals(currentUrl, ignoreCase = true) }

    val urlSuggestions = remember(addressText, currentUrl, addressBarFocused, bookmarks, browserHistory) {
        val q = addressText.trim().lowercase()
        if (!addressBarFocused || q.length < 2 || addressText.equals(currentUrl, ignoreCase = true)) {
            emptyList()
        } else {
            val seen = LinkedHashSet<String>()
            val matches = mutableListOf<Triple<String, String, Boolean>>() // title, url, isBookmark
            for (bm in bookmarks) {
                if (bm.title.lowercase().contains(q) || bm.url.lowercase().contains(q)) {
                    if (seen.add(bm.url)) matches.add(Triple(bm.title, bm.url, true))
                }
                if (matches.size >= 5) break
            }
            if (matches.size < 5) {
                for (item in browserHistory) {
                    if (item.title.lowercase().contains(q) || item.url.lowercase().contains(q) || item.host.lowercase().contains(q)) {
                        if (seen.add(item.url)) matches.add(Triple(item.title, item.url, false))
                    }
                    if (matches.size >= 5) break
                }
            }
            matches
        }
    }

    fun syncActiveTab(url: String, title: String) {
        val idx = tabs.indexOfFirst { it.id == activeTabId }
        if (idx >= 0) {
            val existing = tabs[idx]
            val resolvedTitle = title.ifBlank {
                if (url.isBlank()) "New Tab" else FormatUtils.hostFromUrl(url)
            }
            if (existing.url != url || existing.title != resolvedTitle) {
                tabs[idx] = existing.copy(url = url, title = resolvedTitle)
            }
        }
    }

    fun closeFindBar() {
        findBarVisible = false
        findQuery = ""
        findActiveMatch = 0
        findTotalMatches = 0
        runCatching { webViewRef?.clearMatches() }
    }

    fun exitFullscreenVideo() {
        val cb = customViewCallback
        customVideoView = null
        customViewCallback = null
        runCatching { cb?.onCustomViewHidden() }
    }

    fun addSniffedUnique(resource: SniffedResource) {
        if (sniffedList.none { it.url == resource.url }) {
            sniffedList.add(0, resource)
            if (sniffedList.size > 60) sniffedList.removeAt(sniffedList.lastIndex)
        }
    }

    fun closeActivePopup() {
        val popup = activePopupView
        activePopupView = null
        popupVisible = false
        popupUrlDisplay = ""
        popup?.let {
            runCatching {
                it.stopLoading()
                it.removeJavascriptInterface("DownloaderXBridge")
                it.destroy()
            }
        }
    }

    fun navigateToInput(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> "https://duckduckgo.com/?q=${URLEncoder.encode(trimmed, "UTF-8")}"
        }
        closeActivePopup()
        closeFindBar()
        readerModeActive = false
        addressBarFocused = false
        addressText = target
        currentUrl = target
        pageTitle = FormatUtils.hostFromUrl(target)
        syncActiveTab(target, pageTitle)
        onUrlChanged(target)
        sniffedList.clear()
        webViewRef?.loadUrl(target)
        focusManager.clearFocus()
    }

    fun selectTab(tabId: String) {
        val targetTab = tabs.firstOrNull { it.id == tabId } ?: return
        activeTabId = targetTab.id
        showTabsSheet = false
        closeActivePopup()
        closeFindBar()
        exitFullscreenVideo()
        sniffedList.clear()
        currentUrl = targetTab.url
        addressText = targetTab.url
        pageTitle = targetTab.title
        canGoBack = false
        canGoForward = false
        onUrlChanged(targetTab.url.ifBlank { null })
        if (targetTab.url.isNotBlank()) {
            webViewRef?.loadUrl(targetTab.url)
        }
    }

    fun openNewTab(url: String = "") {
        val cleanUrl = url.trim()
        val newTab = BrowserTabState(
            id = UUID.randomUUID().toString(),
            url = cleanUrl,
            title = if (cleanUrl.isBlank()) "New Tab" else FormatUtils.hostFromUrl(cleanUrl)
        )
        tabs.add(0, newTab)
        if (tabs.size > 20) tabs.removeAt(tabs.lastIndex)
        selectTab(newTab.id)
    }

    fun closeTab(tabId: String) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        tabs.removeAt(idx)
        if (tabs.isEmpty()) {
            val fresh = BrowserTabState(id = UUID.randomUUID().toString())
            tabs.add(fresh)
            selectTab(fresh.id)
        } else if (tabId == activeTabId) {
            val next = tabs[idx.coerceAtMost(tabs.lastIndex)]
            selectTab(next.id)
        }
    }

    fun shredSessionData(silent: Boolean = false, resetToStartPage: Boolean = false) {
        closeActivePopup()
        closeFindBar()
        exitFullscreenVideo()
        sniffedList.clear()
        runCatching {
            webViewRef?.apply {
                clearCache(true)
                clearHistory()
                clearFormData()
            }
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        if (resetToStartPage) {
            tabs.clear()
            val fresh = BrowserTabState(id = UUID.randomUUID().toString())
            tabs.add(fresh)
            activeTabId = fresh.id
            currentUrl = ""
            addressText = ""
            pageTitle = "New Tab"
            canGoBack = false
            canGoForward = false
            onUrlChanged(null)
        }
        onShredBrowserData(silent)
    }

    fun closeAllTabs() {
        tabs.clear()
        val fresh = BrowserTabState(id = UUID.randomUUID().toString())
        tabs.add(fresh)
        selectTab(fresh.id)
        if (latestEphemeralMode) {
            shredSessionData(silent = true, resetToStartPage = false)
        }
    }

    fun handleBlobOrDataDownload(webView: WebView?, url: String, contentDisposition: String?, mimeType: String?) {
        if (url.startsWith("data:", ignoreCase = true)) {
            val suggested = contentDisposition?.let { UrlParser.extractFileName("https://local/file", it, mimeType) }
            val decoded = WebDownloadSniffer.decodeDataUri(url, suggested)
            if (decoded != null) {
                onBlobDownloaded(decoded.first, decoded.second, currentUrl.ifBlank { "data:" }, decoded.third)
            } else {
                onBannerMessage("Could not decode embedded data file")
            }
            return
        }

        if (url.startsWith("blob:", ignoreCase = true) && webView != null) {
            val safeName = org.json.JSONObject.quote(UrlParser.extractFileName("https://local/download", contentDisposition, mimeType))
            val safeMime = org.json.JSONObject.quote(mimeType ?: "application/octet-stream")
            val safeUrl = org.json.JSONObject.quote(url)
            val safeToken = org.json.JSONObject.quote(bridgeToken)
            val js = """
                (function() {
                    fetch($safeUrl).then(function(r) { return r.blob(); }).then(function(blob) {
                        var maxBytes = 134217728;
                        if (!blob || blob.size <= 0 || blob.size > maxBytes) { return; }
                        if (!window.DownloaderXBridge) return;
                        var chunkSize = 393216;
                        if (blob.size <= chunkSize) {
                            var reader = new FileReader();
                            reader.onloadend = function() {
                                if (typeof reader.result === 'string' && window.DownloaderXBridge) {
                                    window.DownloaderXBridge.onBlobData($safeToken, $safeName, $safeMime, reader.result);
                                }
                            };
                            reader.readAsDataURL(blob);
                            return;
                        }
                        var tid = 'b_' + Date.now() + '_' + Math.floor(Math.random() * 100000);
                        window.DownloaderXBridge.onBlobChunkStart($safeToken, tid, $safeName, blob.type || $safeMime, blob.size);
                        var offset = 0;
                        function nextChunk() {
                            if (offset >= blob.size) {
                                window.DownloaderXBridge.onBlobChunkFinish($safeToken, tid);
                                return;
                            }
                            var slice = blob.slice(offset, Math.min(offset + chunkSize, blob.size));
                            offset += chunkSize;
                            var fr = new FileReader();
                            fr.onloadend = function() {
                                if (typeof fr.result === 'string') {
                                    var comma = fr.result.indexOf(',');
                                    var b64 = comma >= 0 ? fr.result.substring(comma + 1) : fr.result;
                                    window.DownloaderXBridge.onBlobChunkData($safeToken, tid, b64);
                                }
                                setTimeout(nextChunk, 0);
                            };
                            fr.readAsDataURL(slice);
                        }
                        nextChunk();
                    }).catch(function() {});
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
            onBannerMessage("Capturing Blob file…")
        }
    }

    fun handleCapturedHttpDownload(
        sourceWebView: WebView?,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
        refererOverride: String,
        isPopup: Boolean
    ) {
        val lower = url.lowercase()
        if (lower.startsWith("blob:") || lower.startsWith("data:")) {
            handleBlobOrDataDownload(sourceWebView ?: webViewRef, url, contentDisposition, mimeType)
            if (isPopup) closeActivePopup()
            return
        }
        val isHttpOrLive = lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            CategoryClassifier.isLiveStreamProtocolUrl(url)
        if (!isHttpOrLive) return

        val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
        val captured = WebDownloadSniffer.buildCapturedDownload(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            contentLength = contentLength,
            referer = refererOverride.ifBlank { currentUrl },
            cookies = cookies,
            userAgent = userAgent.orEmpty(),
            isPopupCapture = isPopup
        )
        addSniffedUnique(captured)
        pendingCapture = captured to null
        if (isPopup) closeActivePopup()
    }

    fun createCaptureBridge(hostWebView: WebView, isPopup: Boolean): Any {
        return object {
            @JavascriptInterface
            fun onBlobData(token: String, fileName: String, mimeType: String, dataUrl: String) {
                if (token != bridgeToken) return
                val decoded = WebDownloadSniffer.decodeDataUri(dataUrl, fileName) ?: return
                hostWebView.post {
                    onBlobDownloaded(
                        decoded.first,
                        decoded.second.ifBlank { mimeType },
                        currentUrl.ifBlank { "blob:" },
                        decoded.third
                    )
                    if (isPopup) closeActivePopup()
                }
            }

            @JavascriptInterface
            fun onBlobChunkStart(token: String, transferId: String, fileName: String, mimeType: String, totalBytes: Long) {
                if (token != bridgeToken || transferId.isBlank() || totalBytes <= 0L || totalBytes > MAX_STAGED_BLOB_BYTES) return
                if (stagedBlobs.size >= 4) return
                runCatching {
                    val tempFile = File.createTempFile("blob_", ".tmp", context.cacheDir)
                    val out = BufferedOutputStream(FileOutputStream(tempFile), 64 * 1024)
                    stagedBlobs[transferId] = StagedBlobTransfer(
                        fileName = fileName.ifBlank { "captured_media.bin" },
                        mimeType = mimeType.ifBlank { "application/octet-stream" },
                        tempFile = tempFile,
                        outStream = out
                    )
                }
            }

            @JavascriptInterface
            fun onBlobChunkData(token: String, transferId: String, base64Chunk: String) {
                if (token != bridgeToken || base64Chunk.isEmpty()) return
                val transfer = stagedBlobs[transferId] ?: return
                runCatching {
                    val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
                    val written = transfer.bytesWritten.addAndGet(bytes.size.toLong())
                    if (written > MAX_STAGED_BLOB_BYTES) {
                        stagedBlobs.remove(transferId)?.let { aborted ->
                            runCatching { aborted.outStream.close() }
                            runCatching { aborted.tempFile.delete() }
                        }
                        hostWebView.post {
                            onBannerMessage("Blob capture exceeded 128 MB limit and was aborted")
                        }
                        return
                    }
                    transfer.outStream.write(bytes)
                }.onFailure {
                    stagedBlobs.remove(transferId)?.let { failed ->
                        runCatching { failed.outStream.close() }
                        runCatching { failed.tempFile.delete() }
                    }
                }
            }

            @JavascriptInterface
            fun onBlobChunkFinish(token: String, transferId: String) {
                if (token != bridgeToken) return
                val transfer = stagedBlobs.remove(transferId) ?: return
                runCatching {
                    transfer.outStream.flush()
                    transfer.outStream.close()
                }
                hostWebView.post {
                    onBlobFileDownloaded(
                        transfer.fileName,
                        transfer.mimeType,
                        currentUrl.ifBlank { "blob:" },
                        transfer.tempFile
                    )
                    if (isPopup) closeActivePopup()
                }
            }

            @JavascriptInterface
            fun onLinkDetected(token: String, url: String, suggestedName: String, mimeType: String, mediaHint: String) {
                if (token != bridgeToken) return
                val lower = url.lowercase()
                val valid = lower.startsWith("http://") ||
                    lower.startsWith("https://") ||
                    CategoryClassifier.isLiveStreamProtocolUrl(url)
                if (!valid) return
                hostWebView.post {
                    val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
                    val ua = runCatching { hostWebView.settings.userAgentString }.getOrNull().orEmpty()
                    val disp = if (suggestedName.isNotBlank()) "attachment; filename=\"$suggestedName\"" else null
                    val res = WebDownloadSniffer.buildCapturedDownload(
                        url = url,
                        contentDisposition = disp,
                        mimeType = mimeType.ifBlank { null },
                        contentLength = -1L,
                        referer = if (isPopup) popupUrlDisplay.ifBlank { currentUrl } else currentUrl,
                        cookies = cookies,
                        userAgent = ua,
                        isPopupCapture = isPopup,
                        mediaHint = mediaHint
                    )
                    addSniffedUnique(res)
                }
            }

            @JavascriptInterface
            fun onRecorderState(token: String, recording: Boolean, message: String) {
                if (token != bridgeToken) return
                hostWebView.post {
                    isRecordingVideo = recording
                    if (message.isNotBlank()) onBannerMessage(message)
                }
            }

            @JavascriptInterface
            fun onPageHtmlCaptured(token: String, url: String, html: String) {
                if (token != bridgeToken) return
                val boundedHtml = if (html.length > 5_000_000) html.take(5_000_000) else html
                val candidateUrl = url.ifBlank { currentUrl }
                val safeUrl = if (candidateUrl.startsWith("http://", true) || candidateUrl.startsWith("https://", true)) {
                    candidateUrl
                } else ""
                hostWebView.post {
                    onCaptureArticleHtml(boundedHtml, safeUrl)
                }
            }

            @JavascriptInterface
            fun onUniversalScanResult(token: String, payloadJson: String, html: String) {
                if (token != bridgeToken) return
                val boundedHtml = if (html.length > 3_000_000) html.take(3_000_000) else html
                hostWebView.post {
                    val activeUrl = if (isPopup) popupUrlDisplay.ifBlank { currentUrl } else currentUrl
                    val cookies = runCatching { CookieManager.getInstance().getCookie(activeUrl) }.getOrNull().orEmpty()
                    val ua = runCatching { hostWebView.settings.userAgentString }.getOrNull().orEmpty()
                    onUniversalPageScanned(payloadJson, boundedHtml, activeUrl, activeUrl, cookies, ua)
                }
            }
        }
    }

    fun captureArticleFromActivePage() {
        val targetView = if (popupVisible && activePopupView != null) activePopupView else webViewRef
        if (targetView == null || currentUrl.isBlank()) {
            onBannerMessage("Open an article webpage first")
            return
        }
        targetView.evaluateJavascript(WebDownloadSniffer.buildHtmlDumpScript(bridgeToken), null)
    }

    fun launchUniversalCaptureStudio() {
        val targetView = if (popupVisible && activePopupView != null) activePopupView else webViewRef
        if (targetView == null || currentUrl.isBlank()) {
            onBannerMessage("Open a webpage or document viewer first")
            return
        }
        onWebViewReady(targetView)
        targetView.evaluateJavascript(
            PdfBoxStudioEngine.buildUniversalPageInspectorScript(bridgeToken),
            null
        )
    }

    fun launchPrintToPdf() {
        val targetView = if (popupVisible && activePopupView != null) activePopupView else webViewRef
        if (targetView == null || currentUrl.isBlank()) {
            onBannerMessage("Open a webpage or document viewer first")
            return
        }
        val launched = PdfBoxStudioEngine.launchWebViewPrintToPdf(
            context = context,
            webView = targetView,
            documentTitle = pageTitle.ifBlank { FormatUtils.hostFromUrl(currentUrl) }
        )
        if (!launched) {
            onBannerMessage("Print-to-PDF service unavailable on this device")
        }
    }

    fun toggleReaderMode() {
        val wv = webViewRef
        if (wv == null || currentUrl.isBlank()) {
            onBannerMessage("Open an article webpage first")
            return
        }
        val enable = !readerModeActive
        readerModeActive = enable
        val js = if (enable) {
            """
            (function() {
                var id = 'dx_reader_style';
                if (document.getElementById(id)) return;
                var style = document.createElement('style');
                style.id = id;
                style.textContent =
                    'header, footer, nav, aside, [role="banner"], [role="navigation"], [role="complementary"], ' +
                    '[class*="cookie"], [id*="cookie"], [class*="popup"], [class*="modal"], [class*="banner"], ' +
                    '[class*="subscribe"], [class*="newsletter"], [class*="sidebar"], [class*="advert"], [id*="ad-"] { display: none !important; }' +
                    'html, body { background: #FAF9F6 !important; color: #1A1A1A !important; margin: 0 auto !important; padding: 14px 16px !important; max-width: 720px !important; font-family: Georgia, serif !important; font-size: 19px !important; line-height: 1.72 !important; }' +
                    'article, main { max-width: 100% !important; width: 100% !important; margin: 0 !important; padding: 0 !important; }' +
                    'img, video, figure { max-width: 100% !important; height: auto !important; border-radius: 10px !important; }' +
                    'pre, code { overflow-x: auto !important; max-width: 100% !important; }';
                document.head.appendChild(style);
            })();
            """.trimIndent()
        } else {
            "(function(){ var el = document.getElementById('dx_reader_style'); if (el) el.remove(); })();"
        }
        wv.evaluateJavascript(js, null)
        onBannerMessage(if (enable) "Clean Reader View enabled" else "Restored original page layout")
    }

    fun startOrStopVideoRecorder() {
        val targetView = if (popupVisible && activePopupView != null) activePopupView else webViewRef
        if (targetView == null || currentUrl.isBlank()) {
            onBannerMessage("Open a page with a playing video or WebRTC stream first")
            return
        }
        if (isRecordingVideo) {
            targetView.evaluateJavascript(WebDownloadSniffer.buildVideoRecorderStopScript(), null)
        } else {
            targetView.evaluateJavascript(WebDownloadSniffer.buildVideoRecorderStartScript(bridgeToken), null)
        }
    }

    fun scanActivePage() {
        val targetView = if (popupVisible && activePopupView != null) activePopupView else webViewRef
        if (targetView == null) {
            onBannerMessage("Open a website first to scan for files")
            return
        }
        val beforeCount = sniffedList.size
        targetView.evaluateJavascript(
            WebDownloadSniffer.buildPageCaptureScript(bridgeToken, triggerDomScan = true)
        ) {
            targetView.postDelayed({
                if (sniffedList.isNotEmpty()) {
                    showDetectedSheet = true
                } else if (sniffedList.size == beforeCount) {
                    onBannerMessage("No direct media found yet — tap Play/Download or use Record Live Video")
                }
            }, 250L)
        }
    }

    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank() && initialUrl != currentUrl) {
            navigateToInput(initialUrl)
        }
    }

    LaunchedEffect(desktopMode, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        val ua = if (desktopMode) UserAgentPreset.DESKTOP_CHROME.value else UserAgentPreset.CHROME_ANDROID_15.value
        if (wv.settings.userAgentString != ua) {
            wv.settings.userAgentString = ua
            if (currentUrl.isNotBlank()) wv.reload()
        }
    }

    LaunchedEffect(ephemeralMode, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.settings.cacheMode = if (ephemeralMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
    }

    BackHandler(enabled = customVideoView != null || findBarVisible || popupVisible || canGoBack || currentUrl.isNotBlank()) {
        if (customVideoView != null) {
            exitFullscreenVideo()
        } else if (findBarVisible) {
            closeFindBar()
        } else if (popupVisible) {
            val pop = activePopupView
            if (pop != null && pop.canGoBack()) {
                pop.goBack()
            } else {
                closeActivePopup()
            }
        } else if (canGoBack) {
            webViewRef?.goBack()
        } else {
            currentUrl = ""
            addressText = ""
            pageTitle = "New Tab"
            syncActiveTab("", "New Tab")
            onUrlChanged(null)
            sniffedList.clear()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            exitFullscreenVideo()
            stagedBlobs.values.forEach {
                runCatching { it.outStream.close() }
                runCatching { it.tempFile.delete() }
            }
            stagedBlobs.clear()
            closeActivePopup()
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    if (latestEphemeralMode) {
                        wv.clearCache(true)
                        wv.clearHistory()
                        wv.clearFormData()
                    }
                    wv.removeJavascriptInterface("DownloaderXBridge")
                    wv.destroy()
                }
            }
            webViewRef = null
            onWebViewReady(null)
            if (latestEphemeralMode) {
                runCatching {
                    WebStorage.getInstance().deleteAllData()
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                }
                onShredBrowserData(true)
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(VeloxColors.PitchBlack)
                .statusBarsPadding()
        ) {
        // Clean Slim Top Address Bar (gives maximum space to webpage reading)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = if (isWideScreen) 5.dp else 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Pill Address Bar
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(if (isWideScreen) 40.dp else 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(VeloxColors.ObsidianCard)
                    .border(
                        0.75.dp,
                        if (addressBarFocused) VeloxColors.CyanPrimary.copy(alpha = 0.7f) else VeloxColors.HairlineBorder,
                        RoundedCornerShape(22.dp)
                    )
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (currentUrl.startsWith("https://")) Icons.Rounded.Lock else Icons.Rounded.Public,
                    contentDescription = null,
                    tint = if (currentUrl.startsWith("https://")) VeloxColors.EmeraldSuccess else VeloxColors.TextTertiary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (addressText.isEmpty()) {
                        Text(
                            text = stringResource(R.string.browser_url_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = VeloxColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = addressText,
                        onValueChange = { addressText = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = VeloxColors.TextPrimary),
                        cursorBrush = SolidColor(VeloxColors.CyanPrimary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { navigateToInput(addressText) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { addressBarFocused = it.isFocused }
                            .testTag("browser_url_input")
                    )
                }
                if (addressText.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = VeloxColors.TextTertiary,
                        modifier = Modifier.size(18.dp).clickable { addressText = "" }
                    )
                }
            }

            // Tab Switcher Counter Pill (48dp touch target)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showTabsSheet = true }
                    .testTag("browser_tabs_button"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(VeloxColors.ObsidianCard)
                        .border(
                            1.25.dp,
                            if (tabs.size > 1) VeloxColors.CyanPrimary.copy(alpha = 0.72f) else VeloxColors.HairlineBorder,
                            RoundedCornerShape(10.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (tabs.size > 99) "99" else tabs.size.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (tabs.size > 1) VeloxColors.CyanPrimary else VeloxColors.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            IconButton(
                onClick = {
                    val wv = webViewRef
                    if (isLoading) wv?.stopLoading()
                    else if (currentUrl.isNotBlank()) wv?.reload()
                    else navigateToInput(addressText)
                },
                modifier = Modifier.size(48.dp).testTag("browser_reload_button")
            ) {
                Icon(
                    imageVector = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.cd_reload),
                    tint = VeloxColors.TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            Box {
                IconButton(
                    onClick = { showToolsMenu = true },
                    modifier = Modifier.size(48.dp).testTag("browser_tools_menu_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.cd_more_options),
                        tint = VeloxColors.TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = showToolsMenu,
                    onDismissRequest = { showToolsMenu = false },
                    containerColor = VeloxColors.ObsidianElevated
                ) {
                    DropdownMenuItem(
                        text = { Text("New Tab", color = VeloxColors.TextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, tint = VeloxColors.CyanPrimary) },
                        onClick = {
                            showToolsMenu = false
                            openNewTab()
                        }
                    )
                    if (currentUrl.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text("Find in Page", color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.FindInPage, contentDescription = null, tint = VeloxColors.CyanPrimary) },
                            onClick = {
                                showToolsMenu = false
                                findBarVisible = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Document & Gallery Studio", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Rounded.Collections, contentDescription = null, tint = VeloxColors.CyanPrimary) },
                            onClick = {
                                showToolsMenu = false
                                launchUniversalCaptureStudio()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Print / Save Vector PDF", color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Print, contentDescription = null, tint = VeloxColors.VioletAccent) },
                            onClick = {
                                showToolsMenu = false
                                launchPrintToPdf()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Clean Article → PDF", color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = VeloxColors.EmeraldSuccess) },
                            onClick = {
                                showToolsMenu = false
                                captureArticleFromActivePage()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Scan Direct Media", color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Radar, contentDescription = null, tint = VeloxColors.CyanPrimary) },
                            onClick = {
                                showToolsMenu = false
                                scanActivePage()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (isRecordingVideo) "Stop & Save Recording" else stringResource(R.string.browser_record_video),
                                    color = if (isRecordingVideo) VeloxColors.CoralError else VeloxColors.TextPrimary
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isRecordingVideo) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
                                    contentDescription = null,
                                    tint = VeloxColors.CoralError
                                )
                            },
                            onClick = {
                                showToolsMenu = false
                                startOrStopVideoRecorder()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (isBookmarked) "Remove Bookmark" else "Bookmark Page", color = VeloxColors.TextPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                    contentDescription = null,
                                    tint = if (isBookmarked) VeloxColors.CyanPrimary else VeloxColors.TextSecondary
                                )
                            },
                            onClick = {
                                showToolsMenu = false
                                onToggleBookmark(pageTitle, currentUrl)
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (readerModeActive) "Exit Clean Reader View" else "Clean Reader View",
                                    color = if (readerModeActive) VeloxColors.CyanPrimary else VeloxColors.TextPrimary
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.AutoStories,
                                    contentDescription = null,
                                    tint = if (readerModeActive) VeloxColors.CyanPrimary else VeloxColors.VioletAccent
                                )
                            },
                            onClick = {
                                showToolsMenu = false
                                toggleReaderMode()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Share Clean Link", color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null, tint = VeloxColors.TextSecondary) },
                            onClick = {
                                showToolsMenu = false
                                val cleanUrl = UrlParser.stripTrackingParameters(currentUrl)
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, pageTitle.ifBlank { cleanUrl })
                                    putExtra(Intent.EXTRA_TEXT, cleanUrl)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, "Share webpage"))
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Copy Clean URL", color = VeloxColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = VeloxColors.TextSecondary) },
                            onClick = {
                                showToolsMenu = false
                                val cleanUrl = UrlParser.stripTrackingParameters(currentUrl)
                                FormatUtils.copyToClipboard(context, "Website URL", cleanUrl)
                                onBannerMessage(if (cleanUrl != currentUrl) "Clean URL copied (trackers stripped)" else "URL copied")
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (desktopMode) "Mobile Site" else "Desktop Site", color = VeloxColors.TextPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (desktopMode) Icons.Rounded.Smartphone else Icons.Rounded.DesktopWindows,
                                contentDescription = null,
                                tint = if (desktopMode) VeloxColors.CyanPrimary else VeloxColors.TextSecondary
                            )
                        },
                        onClick = {
                            showToolsMenu = false
                            onToggleDesktopMode(!desktopMode)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Multi-Source Models Studio", color = VeloxColors.VioletAccent) },
                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = VeloxColors.VioletAccent) },
                        onClick = {
                            showToolsMenu = false
                            onOpenModelsStudio()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Browsing History (${browserHistory.size})", color = VeloxColors.TextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null, tint = VeloxColors.CyanPrimary) },
                        onClick = {
                            showToolsMenu = false
                            showHistorySheet = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_shred_session), color = VeloxColors.CoralError) },
                        leadingIcon = { Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = VeloxColors.CoralError) },
                        onClick = {
                            showToolsMenu = false
                            shredSessionData(silent = false, resetToStartPage = true)
                        }
                    )
                }
            }
        }

        // Smart Address Bar Autocomplete (Bookmarks + History, shown strictly while editing URL)
        if (urlSuggestions.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VeloxColors.ObsidianSurface)
                    .border(0.5.dp, VeloxColors.HairlineBorder)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                urlSuggestions.forEach { (title, url, isBm) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { navigateToInput(url) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (isBm) Icons.Rounded.Bookmark else Icons.Rounded.History,
                            contentDescription = null,
                            tint = if (isBm) VeloxColors.CyanPrimary else VeloxColors.TextTertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title.ifBlank { FormatUtils.hostFromUrl(url) },
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = url,
                                style = MaterialTheme.typography.labelSmall,
                                color = VeloxColors.TextTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Inline Find-in-Page Bar (docked strictly outside webpage viewport)
        if (findBarVisible && currentUrl.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VeloxColors.ObsidianSurface)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(VeloxColors.ObsidianCard)
                        .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.FindInPage, contentDescription = null, tint = VeloxColors.CyanPrimary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (findQuery.isEmpty()) {
                            Text("Find in page…", style = MaterialTheme.typography.bodySmall, color = VeloxColors.TextTertiary)
                        }
                        BasicTextField(
                            value = findQuery,
                            onValueChange = { q ->
                                findQuery = q
                                if (q.isBlank()) {
                                    findActiveMatch = 0
                                    findTotalMatches = 0
                                    webViewRef?.clearMatches()
                                } else {
                                    webViewRef?.findAllAsync(q)
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = VeloxColors.TextPrimary),
                            cursorBrush = SolidColor(VeloxColors.CyanPrimary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (findQuery.isNotBlank()) webViewRef?.findNext(true)
                            }),
                            modifier = Modifier.fillMaxWidth().testTag("browser_find_input")
                        )
                    }
                    if (findQuery.isNotBlank()) {
                        Text(
                            text = "$findActiveMatch/$findTotalMatches",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (findTotalMatches > 0) VeloxColors.CyanPrimary else VeloxColors.TextTertiary
                        )
                    }
                }
                IconButton(
                    onClick = { webViewRef?.findNext(false) },
                    enabled = findTotalMatches > 0,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous match", tint = if (findTotalMatches > 0) VeloxColors.TextPrimary else VeloxColors.TextTertiary, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = { webViewRef?.findNext(true) },
                    enabled = findTotalMatches > 0,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next match", tint = if (findTotalMatches > 0) VeloxColors.TextPrimary else VeloxColors.TextTertiary, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = { closeFindBar() },
                    modifier = Modifier.size(48.dp).testTag("browser_find_close")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close find", tint = VeloxColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                progress = { (pageProgress / 100f).coerceIn(0.05f, 1f) },
                color = VeloxColors.CyanPrimary,
                trackColor = VeloxColors.PitchBlack,
                modifier = Modifier.fillMaxWidth().height(2.dp)
            )
        } else {
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VeloxColors.SubtleDivider))
        }

        // Unobstructed Viewport (ZERO floating buttons ever drawn over website content!)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (currentUrl.isBlank()) {
                BrowserStartPage(
                    bookmarks = bookmarks,
                    recentHistory = browserHistory,
                    ephemeralMode = ephemeralMode,
                    browserDataBytes = browserDataBytes,
                    isWideScreen = isWideScreen,
                    onOpenUrl = { navigateToInput(it) },
                    onOpenHistorySheet = { showHistorySheet = true },
                    onShredBrowserData = { shredSessionData(silent = false, resetToStartPage = false) },
                    onPasteAndGo = {
                        val clip = FormatUtils.readClipboardText(context)
                        if (!clip.isNullOrBlank()) navigateToInput(clip)
                        else onBannerMessage("Clipboard is empty")
                    }
                )
            } else {
                @SuppressLint("SetJavaScriptEnabled")
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply main@{
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.WHITE)
                            isForceDarkAllowed = false

                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(this@main, true)
                            }

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                cacheMode = if (latestEphemeralMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                                setGeolocationEnabled(false)
                                javaScriptCanOpenWindowsAutomatically = true
                                setSupportMultipleWindows(true)
                                loadWithOverviewMode = true
                                useWideViewPort = true
                                builtInZoomControls = true
                                displayZoomControls = false
                                mediaPlaybackRequiresUserGesture = false
                                isAlgorithmicDarkeningAllowed = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                allowFileAccess = false
                                allowContentAccess = false
                                userAgentString = if (desktopMode) {
                                    UserAgentPreset.DESKTOP_CHROME.value
                                } else {
                                    UserAgentPreset.CHROME_ANDROID_15.value
                                }
                            }

                            addJavascriptInterface(createCaptureBridge(this@main, isPopup = false), "DownloaderXBridge")

                            setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
                                post {
                                    findActiveMatch = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0
                                    findTotalMatches = numberOfMatches
                                }
                            }

                            setOnLongClickListener {
                                val result = hitTestResult
                                val extra = result.extra
                                if (!extra.isNullOrBlank() && (extra.startsWith("http://", true) || extra.startsWith("https://", true))) {
                                    val isImg = result.type == WebView.HitTestResult.IMAGE_TYPE ||
                                        result.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                                    val isLink = result.type == WebView.HitTestResult.SRC_ANCHOR_TYPE || isImg
                                    if (isLink) {
                                        longPressTarget = extra to isImg
                                        return@setOnLongClickListener true
                                    }
                                }
                                false
                            }

                            setDownloadListener(
                                DownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                                    post {
                                        handleCapturedHttpDownload(
                                            sourceWebView = this@main,
                                            url = url,
                                            userAgent = userAgent,
                                            contentDisposition = contentDisposition,
                                            mimeType = mimetype,
                                            contentLength = contentLength,
                                            refererOverride = currentUrl,
                                            isPopup = false
                                        )
                                    }
                                }
                            )

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val reqUrl = request?.url?.toString().orEmpty()
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    if (scheme == "blob" || scheme == "data") {
                                        post { handleBlobOrDataDownload(view, reqUrl, null, null) }
                                        return true
                                    }
                                    if (CategoryClassifier.isLiveStreamProtocolUrl(reqUrl)) {
                                        post {
                                            handleCapturedHttpDownload(
                                                sourceWebView = view,
                                                url = reqUrl,
                                                userAgent = view?.settings?.userAgentString,
                                                contentDisposition = null,
                                                mimeType = "video/mp2t",
                                                contentLength = -1L,
                                                refererOverride = currentUrl,
                                                isPopup = false
                                            )
                                        }
                                        return true
                                    }
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    readerModeActive = false
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        if (!addressBarFocused) {
                                            addressText = url
                                        }
                                        val fallbackTitle = pageTitle.ifBlank { FormatUtils.hostFromUrl(url) }
                                        syncActiveTab(url, fallbackTitle)
                                        onUrlChanged(url)
                                        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                                            onRecordHistory(url, fallbackTitle)
                                        }
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    if (!url.isNullOrBlank() && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
                                        currentUrl = url
                                        if (!addressBarFocused) {
                                            addressText = url
                                        }
                                        val resolvedTitle = view?.title.orEmpty().ifBlank { FormatUtils.hostFromUrl(url) }
                                        pageTitle = resolvedTitle
                                        syncActiveTab(url, resolvedTitle)
                                        onUrlChanged(url)
                                        canGoBack = view?.canGoBack() == true
                                        canGoForward = view?.canGoForward() == true
                                        if (!isReload) {
                                            onRecordHistory(url, resolvedTitle)
                                        }
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        if (!addressBarFocused) {
                                            addressText = url
                                        }
                                        onUrlChanged(url)
                                    }
                                    val resolvedTitle = view?.title.orEmpty()
                                    pageTitle = resolvedTitle
                                    syncActiveTab(url.orEmpty().ifBlank { currentUrl }, resolvedTitle)
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                    if (!url.isNullOrBlank() && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
                                        onRecordHistory(url, resolvedTitle)
                                    }
                                    if (latestEphemeralMode) {
                                        runCatching { view?.clearCache(true) }
                                    }
                                    view?.evaluateJavascript(
                                        WebDownloadSniffer.buildPageCaptureScript(bridgeToken, triggerDomScan = true),
                                        null
                                    )
                                }

                                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString() ?: return null
                                    // Tracker-Safe Shield: NEVER blocks main-frame navigations, redirect chains, or download URLs
                                    if (latestAdBlock && WebDownloadSniffer.isPassiveTrackerSubresource(reqUrl, request.isForMainFrame)) {
                                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                    }
                                    val referer = headerIgnoreCase(request.requestHeaders, "Referer").ifBlank { currentUrl }
                                    val ua = headerIgnoreCase(request.requestHeaders, "User-Agent")
                                    val accept = headerIgnoreCase(request.requestHeaders, "Accept")
                                    val cookies = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull().orEmpty()
                                    val sniffed = WebDownloadSniffer.sniffRequestUrl(reqUrl, referer, cookies, ua, accept)
                                    if (sniffed != null) {
                                        post { addSniffedUnique(sniffed) }
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    pageProgress = newProgress
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (!title.isNullOrBlank()) {
                                        pageTitle = title
                                        syncActiveTab(currentUrl, title)
                                        if (currentUrl.startsWith("http://", true) || currentUrl.startsWith("https://", true)) {
                                            onRecordHistory(currentUrl, title)
                                        }
                                    }
                                }

                                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                                    if (customVideoView != null) {
                                        callback?.onCustomViewHidden()
                                        return
                                    }
                                    customVideoView = view
                                    customViewCallback = callback
                                }

                                override fun onHideCustomView() {
                                    exitFullscreenVideo()
                                }

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?
                                ): Boolean {
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                    closeActivePopup()

                                    val popupWebView = WebView(ctx).apply popup@{
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        setBackgroundColor(android.graphics.Color.WHITE)
                                        isForceDarkAllowed = false
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this@popup, true)

                                        settings.apply {
                                            javaScriptEnabled = true
                                            domStorageEnabled = true
                                            cacheMode = if (latestEphemeralMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                                            setGeolocationEnabled(false)
                                            javaScriptCanOpenWindowsAutomatically = true
                                            loadWithOverviewMode = true
                                            useWideViewPort = true
                                            builtInZoomControls = true
                                            displayZoomControls = false
                                            isAlgorithmicDarkeningAllowed = false
                                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                            allowFileAccess = false
                                            allowContentAccess = false
                                            userAgentString = view?.settings?.userAgentString
                                        }

                                        addJavascriptInterface(createCaptureBridge(this@popup, isPopup = true), "DownloaderXBridge")

                                        setDownloadListener { dlUrl, ua, disp, mime, len ->
                                            post {
                                                handleCapturedHttpDownload(
                                                    sourceWebView = this@popup,
                                                    url = dlUrl,
                                                    userAgent = ua,
                                                    contentDisposition = disp,
                                                    mimeType = mime,
                                                    contentLength = len,
                                                    refererOverride = popupUrlDisplay.ifBlank { currentUrl },
                                                    isPopup = true
                                                )
                                            }
                                        }

                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(popup: WebView?, request: WebResourceRequest?): Boolean {
                                                val popupUrl = request?.url?.toString() ?: return false
                                                val scheme = request.url?.scheme?.lowercase().orEmpty()
                                                if (scheme == "blob" || scheme == "data") {
                                                    post {
                                                        handleBlobOrDataDownload(popup, popupUrl, null, null)
                                                        closeActivePopup()
                                                    }
                                                    return true
                                                }
                                                if (CategoryClassifier.isLiveStreamProtocolUrl(popupUrl)) {
                                                    post {
                                                        handleCapturedHttpDownload(
                                                            sourceWebView = popup,
                                                            url = popupUrl,
                                                            userAgent = settings.userAgentString,
                                                            contentDisposition = null,
                                                            mimeType = "video/mp2t",
                                                            contentLength = -1L,
                                                            refererOverride = popupUrlDisplay.ifBlank { currentUrl },
                                                            isPopup = true
                                                        )
                                                    }
                                                    return true
                                                }
                                                if (scheme != "http" && scheme != "https") return true

                                                val cookies = runCatching { CookieManager.getInstance().getCookie(popupUrl) }.getOrNull().orEmpty()
                                                val sniffed = WebDownloadSniffer.sniffRequestUrl(
                                                    url = popupUrl,
                                                    referer = popupUrlDisplay.ifBlank { currentUrl },
                                                    cookies = cookies,
                                                    userAgent = settings.userAgentString.orEmpty()
                                                )
                                                if (sniffed != null) {
                                                    post {
                                                        val flagged = sniffed.copy(isPopupCapture = true)
                                                        addSniffedUnique(flagged)
                                                        pendingCapture = flagged to null
                                                        closeActivePopup()
                                                    }
                                                    return true
                                                }
                                                // NEVER block redirector/interstitial hops in pop-ups — let them resolve!
                                                post {
                                                    popupUrlDisplay = popupUrl
                                                    popupVisible = true
                                                }
                                                return false
                                            }

                                            override fun onPageStarted(popup: WebView?, url: String?, favicon: Bitmap?) {
                                                if (!url.isNullOrBlank()) {
                                                    post {
                                                        popupUrlDisplay = url
                                                        popupVisible = true
                                                    }
                                                }
                                            }

                                            override fun onPageFinished(popup: WebView?, url: String?) {
                                                if (!url.isNullOrBlank()) {
                                                    post { popupUrlDisplay = url }
                                                }
                                                if (latestEphemeralMode) {
                                                    runCatching { popup?.clearCache(true) }
                                                }
                                                popup?.evaluateJavascript(
                                                    WebDownloadSniffer.buildPageCaptureScript(bridgeToken, triggerDomScan = true),
                                                    null
                                                )
                                            }

                                            override fun shouldInterceptRequest(popup: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                                val reqUrl = request?.url?.toString() ?: return null
                                                if (latestAdBlock && WebDownloadSniffer.isPassiveTrackerSubresource(reqUrl, request.isForMainFrame)) {
                                                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                                }
                                                val referer = headerIgnoreCase(request.requestHeaders, "Referer").ifBlank { popupUrlDisplay.ifBlank { currentUrl } }
                                                val ua = headerIgnoreCase(request.requestHeaders, "User-Agent")
                                                val accept = headerIgnoreCase(request.requestHeaders, "Accept")
                                                val cookies = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull().orEmpty()
                                                val sniffed = WebDownloadSniffer.sniffRequestUrl(reqUrl, referer, cookies, ua, accept)
                                                if (sniffed != null) {
                                                    post { addSniffedUnique(sniffed.copy(isPopupCapture = true)) }
                                                }
                                                return super.shouldInterceptRequest(popup, request)
                                            }
                                        }
                                    }

                                    activePopupView = popupWebView
                                    popupVisible = true
                                    transport.webView = popupWebView
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }

                            webViewRef = this@main
                            onWebViewReady(this@main)
                            loadUrl(currentUrl)
                        }
                    },
                    onRelease = { wv ->
                        runCatching {
                            wv.stopLoading()
                            if (latestEphemeralMode) {
                                wv.clearCache(true)
                                wv.clearHistory()
                                wv.clearFormData()
                            }
                            wv.removeJavascriptInterface("DownloaderXBridge")
                            wv.destroy()
                        }
                        if (webViewRef === wv) {
                            webViewRef = null
                            onWebViewReady(null)
                        }
                    }
                )
            }

            // Interactive In-App Pop-up Window Overlay (for countdowns, captchas, redirects & file hosts)
            val popupView = activePopupView
            if (popupVisible && popupView != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(VeloxColors.PitchBlack)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VeloxColors.ObsidianElevated)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.browser_popup_active),
                                style = MaterialTheme.typography.labelMedium,
                                color = VeloxColors.CyanPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            if (popupUrlDisplay.isNotBlank()) {
                                Text(
                                    text = FormatUtils.hostFromUrl(popupUrlDisplay),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VeloxColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(
                            onClick = { scanActivePage() },
                            modifier = Modifier.size(48.dp).testTag("popup_scan_button")
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = "Scan pop-up", tint = VeloxColors.CyanPrimary, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = { closeActivePopup() },
                            modifier = Modifier.size(48.dp).testTag("popup_close_button")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close pop-up", tint = VeloxColors.TextPrimary, modifier = Modifier.size(20.dp))
                        }
                    }
                    key(popupView) {
                        AndroidView(
                            factory = {
                                (popupView.parent as? ViewGroup)?.removeView(popupView)
                                popupView
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                    }
                }
            }

        }

        // Non-Overlapping Live Video / WebRTC Recording Bar (shown strictly below viewport)
        if (isRecordingVideo && currentUrl.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VeloxColors.CoralContainer)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(VeloxColors.CoralError)
                    )
                    Text(
                        text = "Recording WebRTC / Live Video…",
                        style = MaterialTheme.typography.labelMedium,
                        color = VeloxColors.CoralError,
                        fontWeight = FontWeight.Bold
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(VeloxColors.CoralError)
                        .clickable { startOrStopVideoRecorder() }
                        .testTag("browser_stop_recording_button")
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop recording", tint = VeloxColors.PitchBlack, modifier = Modifier.size(14.dp))
                    Text("Stop & Save", style = MaterialTheme.typography.labelSmall, color = VeloxColors.PitchBlack, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Sleek Non-Overlapping Bottom Browser Action Bar (NEVER covers webpage reading!)
        if (currentUrl.isNotBlank()) {
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VeloxColors.SubtleDivider))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VeloxColors.PitchBlack)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(
                        onClick = {
                            if (popupVisible) {
                                closeActivePopup()
                            } else if (canGoBack) {
                                webViewRef?.goBack()
                            } else {
                                currentUrl = ""
                                addressText = ""
                                pageTitle = "New Tab"
                                syncActiveTab("", "New Tab")
                                onUrlChanged(null)
                                sniffedList.clear()
                            }
                        },
                        modifier = Modifier.size(48.dp).testTag("browser_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = VeloxColors.TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { webViewRef?.goForward() },
                        enabled = canGoForward,
                        modifier = Modifier.size(48.dp).testTag("browser_forward_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = stringResource(R.string.cd_forward),
                            tint = if (canGoForward) VeloxColors.TextPrimary else VeloxColors.TextTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { showHistorySheet = true },
                        modifier = Modifier.size(48.dp).testTag("browser_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = stringResource(R.string.browser_history_title),
                            tint = VeloxColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Compact Universal Document / PDF / Gallery Capture Hub button docked outside the webpage
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(VeloxColors.ObsidianCard)
                            .border(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.45f), RoundedCornerShape(percent = 50))
                            .clickable { launchUniversalCaptureStudio() }
                            .testTag("browser_article_pdf_pill")
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PictureAsPdf,
                            contentDescription = stringResource(R.string.browser_article_pdf),
                            tint = VeloxColors.VioletAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Docs / PDF",
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    // Caught Media / Gallery Pill (shows badge count or triggers deep page scan)
                    val hasCaught = sniffedList.isNotEmpty()
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(if (hasCaught) VeloxColors.CyanPrimary else VeloxColors.ObsidianCard)
                            .border(
                                1.dp,
                                if (hasCaught) VeloxColors.CyanPrimary else VeloxColors.HairlineBorder,
                                RoundedCornerShape(percent = 50)
                            )
                            .clickable {
                                if (hasCaught) showDetectedSheet = true else scanActivePage()
                            }
                            .testTag("browser_detected_pill")
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (hasCaught) Icons.Rounded.Download else Icons.Rounded.Radar,
                            contentDescription = stringResource(R.string.browser_scan_page),
                            tint = if (hasCaught) VeloxColors.PitchBlack else VeloxColors.CyanPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (hasCaught) "${sniffedList.size} Caught" else "Scan",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hasCaught) VeloxColors.PitchBlack else VeloxColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
        }

        // Fullscreen HTML5 Video Overlay
        val fsVideo = customVideoView
        if (fsVideo != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(VeloxColors.PitchBlack)
            ) {
                AndroidView(
                    factory = {
                        (fsVideo.parent as? ViewGroup)?.removeView(fsVideo)
                        fsVideo
                    },
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = { exitFullscreenVideo() },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(12.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(VeloxColors.PitchBlack.copy(alpha = 0.65f))
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Exit fullscreen video", tint = VeloxColors.TextPrimary)
                }
            }
        }
    }

    if (showTabsSheet) {
        BrowserTabsSheet(
            tabs = tabs.toList(),
            activeTabId = activeTabId,
            onSelectTab = { selectTab(it) },
            onNewTab = { openNewTab() },
            onCloseTab = { closeTab(it) },
            onCloseAllTabs = { closeAllTabs() },
            onDismiss = { showTabsSheet = false }
        )
    }

    longPressTarget?.let { (targetUrl, isImg) ->
        BrowserLongPressSheet(
            targetUrl = targetUrl,
            isImage = isImg,
            onDownload = {
                longPressTarget = null
                val ua = runCatching { webViewRef?.settings?.userAgentString }.getOrNull()
                handleCapturedHttpDownload(
                    sourceWebView = webViewRef,
                    url = targetUrl,
                    userAgent = ua,
                    contentDisposition = null,
                    mimeType = if (isImg) "image/*" else null,
                    contentLength = -1L,
                    refererOverride = currentUrl,
                    isPopup = false
                )
            },
            onOpenInNewTab = {
                longPressTarget = null
                openNewTab(targetUrl)
            },
            onCopyUrl = {
                longPressTarget = null
                FormatUtils.copyToClipboard(context, "Link URL", targetUrl)
                onBannerMessage("Link copied")
            },
            onDismiss = { longPressTarget = null }
        )
    }

    if (showHistorySheet) {
        BrowserHistorySheet(
            history = browserHistory,
            onOpenUrl = { url -> navigateToInput(url) },
            onCopyUrl = { url ->
                val cleanUrl = UrlParser.stripTrackingParameters(url)
                FormatUtils.copyToClipboard(context, "Website URL", cleanUrl)
                onBannerMessage("URL copied")
            },
            onDeleteEntry = onDeleteHistoryEntry,
            onClearAll = onClearHistory,
            onDismiss = { showHistorySheet = false }
        )
    }

    if (showDetectedSheet) {
        DetectedResourcesSheet(
            sniffedList = sniffedList,
            defaultSegments = defaultSegments,
            onProbeResourceSize = onProbeResourceSize,
            onSelectResource = { res, probed ->
                showDetectedSheet = false
                if (res.isStream || res.isLiveProtocol) {
                    onInspectStream(res)
                } else {
                    pendingCapture = res to probed
                }
            },
            onInspectStream = { res ->
                showDetectedSheet = false
                onInspectStream(res)
            },
            onQuickDownload = { res, segs, probed ->
                onDownloadCaptured(res, res.fileName, segs, probed)
                showDetectedSheet = false
            },
            onBatchDownload = { resources, probes, segs ->
                onBatchDownloadCaptured(resources, probes, segs)
                showDetectedSheet = false
            },
            onClearAll = {
                sniffedList.clear()
                showDetectedSheet = false
            },
            onDismiss = { showDetectedSheet = false }
        )
    }

    pendingCapture?.let { (captured, preProbe) ->
        CapturedDownloadSheet(
            captured = captured,
            initialProbe = preProbe,
            availableStorageBytes = availableStorageBytes,
            defaultSegments = defaultSegments,
            onProbeResourceSize = onProbeResourceSize,
            onInspectStream = {
                pendingCapture = null
                onInspectStream(captured)
            },
            onConfirm = { customName, segs, resolvedProbe ->
                onDownloadCaptured(captured, customName, segs, resolvedProbe)
                pendingCapture = null
            },
            onDismiss = { pendingCapture = null }
        )
    }
}
