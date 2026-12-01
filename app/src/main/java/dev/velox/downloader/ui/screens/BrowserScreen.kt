package dev.velox.downloader.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import dev.velox.downloader.data.model.ProbeResult
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.engine.WebDownloadSniffer
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.theme.VeloxColors
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.UUID

/**
 * Universal Capture AMOLED Browser engineered for direct AND non-direct download websites:
 * - Interactive in-app Pop-up Window resolver for countdowns, multi-hop redirects, file hosts & JS buttons
 * - Tracker-Safe Passive Shield: NEVER blocks main-frame navigations, pop-up redirects, or download-gating scripts
 * - Deep JS capture bridge catching URL.createObjectURL(blob), <a download>.click(), <video>/<audio>/<source>, HLS & signed CDN URLs
 * - Lazy WebView allocation + full native destroy() cleanup + seamless auto-rotation preservation
 */
@Composable
fun BrowserScreen(
    initialUrl: String?,
    isWideScreen: Boolean,
    defaultSegments: Int,
    desktopMode: Boolean,
    adBlockEnabled: Boolean,
    availableStorageBytes: Long,
    bookmarks: List<BrowserBookmark>,
    onUrlChanged: (String?) -> Unit,
    onToggleDesktopMode: (Boolean) -> Unit,
    onToggleBookmark: (title: String, url: String) -> Unit,
    onProbeResourceSize: suspend (SniffedResource) -> ProbeResult?,
    onDownloadCaptured: (resource: SniffedResource, fileName: String, segments: Int, preProbed: ProbeResult?) -> Unit,
    onBatchDownloadCaptured: (resources: List<SniffedResource>, resolvedProbes: Map<String, ProbeResult>, segments: Int) -> Unit,
    onInspectStream: (SniffedResource) -> Unit,
    onCaptureArticleHtml: (html: String, sourceUrl: String) -> Unit,
    onBlobDownloaded: (fileName: String, mimeType: String, sourceUrl: String, bytes: ByteArray) -> Unit,
    onBannerMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val bridgeToken = remember { UUID.randomUUID().toString() }
    val latestAdBlock by rememberUpdatedState(adBlockEnabled)

    var addressText by remember { mutableStateOf(initialUrl.orEmpty()) }
    var currentUrl by remember { mutableStateOf(initialUrl.orEmpty()) }
    var pageTitle by remember { mutableStateOf("") }
    var pageProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // Interactive Pop-up Window state (allows completing countdowns/redirects/buttons in pop-up sites)
    var activePopupView by remember { mutableStateOf<WebView?>(null) }
    var popupUrlDisplay by remember { mutableStateOf("") }
    var popupVisible by remember { mutableStateOf(false) }

    val sniffedList = remember { mutableStateListOf<SniffedResource>() }
    var showDetectedSheet by remember { mutableStateOf(false) }
    var pendingCapture by remember { mutableStateOf<Pair<SniffedResource, ProbeResult?>?>(null) }

    val isBookmarked = currentUrl.isNotBlank() && bookmarks.any { it.url.equals(currentUrl, ignoreCase = true) }

    fun addSniffedUnique(resource: SniffedResource) {
        if (sniffedList.none { it.url == resource.url }) {
            sniffedList.add(0, resource)
            if (sniffedList.size > 50) sniffedList.removeAt(sniffedList.lastIndex)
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
        addressText = target
        currentUrl = target
        onUrlChanged(target)
        sniffedList.clear()
        webViewRef?.loadUrl(target)
        focusManager.clearFocus()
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
                        if (blob.size > 67108864) { return; }
                        var reader = new FileReader();
                        reader.onloadend = function() {
                            if (typeof reader.result === 'string' && window.DownloaderXBridge) {
                                window.DownloaderXBridge.onBlobData($safeToken, $safeName, $safeMime, reader.result);
                            }
                        };
                        reader.readAsDataURL(blob);
                    }).catch(function() {});
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
            onBannerMessage("Capturing embedded blob file…")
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
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return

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
            fun onLinkDetected(token: String, url: String, suggestedName: String, mimeType: String) {
                if (token != bridgeToken) return
                if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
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
                        isPopupCapture = isPopup
                    )
                    addSniffedUnique(res)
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
                    onBannerMessage("No direct media found yet — tap the site's download or play button")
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

    BackHandler(enabled = popupVisible || canGoBack || currentUrl.isNotBlank()) {
        if (popupVisible) {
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
            onUrlChanged(null)
            sniffedList.clear()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            closeActivePopup()
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.removeJavascriptInterface("DownloaderXBridge")
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .statusBarsPadding()
    ) {
        // Compact AMOLED Browser Toolbar (auto-scales smoothly in portrait & landscape)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = if (isWideScreen) 5.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = {
                    if (popupVisible) {
                        closeActivePopup()
                    } else if (canGoBack) {
                        webViewRef?.goBack()
                    } else if (currentUrl.isNotBlank()) {
                        currentUrl = ""
                        addressText = ""
                        onUrlChanged(null)
                    }
                },
                enabled = popupVisible || canGoBack || currentUrl.isNotBlank(),
                modifier = Modifier.size(40.dp).testTag("browser_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = if (popupVisible || canGoBack || currentUrl.isNotBlank()) VeloxColors.TextPrimary else VeloxColors.TextTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Pill Address Bar
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(if (isWideScreen) 40.dp else 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(VeloxColors.ObsidianCard)
                    .border(1.dp, VeloxColors.HairlineBorder, RoundedCornerShape(22.dp))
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
                        modifier = Modifier.fillMaxWidth().testTag("browser_url_input")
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

            if (currentUrl.isNotBlank()) {
                IconButton(
                    onClick = { scanActivePage() },
                    modifier = Modifier.size(40.dp).testTag("browser_scan_page_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Radar,
                        contentDescription = stringResource(R.string.browser_scan_page),
                        tint = if (sniffedList.isNotEmpty()) VeloxColors.CyanPrimary else VeloxColors.TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = { onToggleBookmark(pageTitle, currentUrl) },
                    modifier = Modifier.size(40.dp).testTag("browser_bookmark_toggle")
                ) {
                    Icon(
                        imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        contentDescription = stringResource(R.string.cd_bookmark),
                        tint = if (isBookmarked) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            IconButton(
                onClick = { onToggleDesktopMode(!desktopMode) },
                modifier = Modifier.size(40.dp).testTag("browser_desktop_toggle")
            ) {
                Icon(
                    imageVector = if (desktopMode) Icons.Rounded.DesktopWindows else Icons.Rounded.Smartphone,
                    contentDescription = stringResource(R.string.browser_desktop_mode),
                    tint = if (desktopMode) VeloxColors.CyanPrimary else VeloxColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = {
                    val wv = webViewRef
                    if (isLoading) wv?.stopLoading()
                    else if (currentUrl.isNotBlank()) wv?.reload()
                    else navigateToInput(addressText)
                },
                modifier = Modifier.size(40.dp).testTag("browser_reload_button")
            ) {
                Icon(
                    imageVector = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.cd_reload),
                    tint = VeloxColors.TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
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

        // Viewport (Lazy WebView + Interactive Pop-up Window Resolver)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (currentUrl.isBlank()) {
                BrowserStartPage(
                    bookmarks = bookmarks,
                    isWideScreen = isWideScreen,
                    onOpenUrl = { navigateToInput(it) },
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
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        addressText = url
                                        onUrlChanged(url)
                                    }
                                    canGoBack = view?.canGoBack() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        addressText = url
                                        onUrlChanged(url)
                                    }
                                    pageTitle = view?.title.orEmpty()
                                    canGoBack = view?.canGoBack() == true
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
                                    val referer = request.requestHeaders?.get("Referer").orEmpty().ifBlank { currentUrl }
                                    val ua = request.requestHeaders?.get("User-Agent").orEmpty()
                                    val cookies = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull().orEmpty()
                                    val sniffed = WebDownloadSniffer.sniffRequestUrl(reqUrl, referer, cookies, ua)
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
                                    if (!title.isNullOrBlank()) pageTitle = title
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
                                                val referer = request.requestHeaders?.get("Referer").orEmpty().ifBlank { popupUrlDisplay.ifBlank { currentUrl } }
                                                val ua = request.requestHeaders?.get("User-Agent").orEmpty()
                                                val cookies = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull().orEmpty()
                                                val sniffed = WebDownloadSniffer.sniffRequestUrl(reqUrl, referer, cookies, ua)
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
                            loadUrl(currentUrl)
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
                            modifier = Modifier.size(40.dp).testTag("popup_scan_button")
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = "Scan pop-up", tint = VeloxColors.CyanPrimary, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = { closeActivePopup() },
                            modifier = Modifier.size(40.dp).testTag("popup_close_button")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close pop-up", tint = VeloxColors.TextPrimary, modifier = Modifier.size(20.dp))
                        }
                    }
                    AndroidView(
                        factory = {
                            (popupView.parent as? ViewGroup)?.removeView(popupView)
                            popupView
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                }
            }

            // Floating Thumb-Zone Action Dock (Article -> PDF + Caught Files Pill)
            androidx.compose.animation.AnimatedVisibility(
                visible = currentUrl.isNotBlank() && !isLoading,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp, vertical = 14.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Article -> PDF Isolation Pill
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(VeloxColors.ObsidianElevated.copy(alpha = 0.96f))
                            .border(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.55f), RoundedCornerShape(percent = 50))
                            .clickable { captureArticleFromActivePage() }
                            .testTag("browser_article_pdf_pill")
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PictureAsPdf,
                            contentDescription = stringResource(R.string.browser_article_pdf),
                            tint = VeloxColors.VioletAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Article → PDF",
                            style = MaterialTheme.typography.labelLarge,
                            color = VeloxColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    // Caught Files / Media / Images Pill
                    if (sniffedList.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(VeloxColors.CyanPrimary)
                                .clickable { showDetectedSheet = true }
                                .testTag("browser_detected_pill")
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, tint = VeloxColors.PitchBlack, modifier = Modifier.size(18.dp))
                            Text(
                                text = if (sniffedList.size == 1) stringResource(R.string.browser_detected_single)
                                else stringResource(R.string.browser_detected_plural, sniffedList.size),
                                style = MaterialTheme.typography.labelLarge,
                                color = VeloxColors.PitchBlack,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDetectedSheet) {
        DetectedResourcesSheet(
            sniffedList = sniffedList,
            defaultSegments = defaultSegments,
            onProbeResourceSize = onProbeResourceSize,
            onSelectResource = { res, probed ->
                showDetectedSheet = false
                if (res.isStream) {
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
