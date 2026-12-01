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
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.Public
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
 * Memory-safe, lazy-initialized AMOLED Smart Download Browser:
 * - Only allocates Chromium WebView once a URL is opened (zero RAM waste on start page)
 * - Cleanly destroys main & popup WebViews on dispose (zero native leaks)
 * - Built-in ad/tracker host blocker, bookmarks, popup download capture, HLS & blob capture
 */
@Composable
fun BrowserScreen(
    initialUrl: String?,
    defaultSegments: Int,
    desktopMode: Boolean,
    adBlockEnabled: Boolean,
    bookmarks: List<BrowserBookmark>,
    onUrlChanged: (String?) -> Unit,
    onToggleDesktopMode: (Boolean) -> Unit,
    onToggleBookmark: (title: String, url: String) -> Unit,
    onDownloadCaptured: (resource: SniffedResource, fileName: String, segments: Int) -> Unit,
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

    val sniffedList = remember { mutableStateListOf<SniffedResource>() }
    var showDetectedSheet by remember { mutableStateOf(false) }
    var pendingCapture by remember { mutableStateOf<SniffedResource?>(null) }
    val activePopups = remember { mutableListOf<WebView>() }

    val isBookmarked = currentUrl.isNotBlank() && bookmarks.any { it.url.equals(currentUrl, ignoreCase = true) }

    fun addSniffedUnique(resource: SniffedResource) {
        if (sniffedList.none { it.url == resource.url }) {
            sniffedList.add(0, resource)
            if (sniffedList.size > 40) sniffedList.removeAt(sniffedList.lastIndex)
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
                            if (typeof reader.result === 'string' && window.VeloxBlobBridge) {
                                window.VeloxBlobBridge.onBlobData($safeToken, $safeName, $safeMime, reader.result);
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
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
        isPopup: Boolean
    ) {
        val lower = url.lowercase()
        if (lower.startsWith("blob:") || lower.startsWith("data:")) {
            handleBlobOrDataDownload(webViewRef, url, contentDisposition, mimeType)
            return
        }
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return

        val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
        val captured = WebDownloadSniffer.buildCapturedDownload(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            contentLength = contentLength,
            referer = currentUrl,
            cookies = cookies,
            userAgent = userAgent.orEmpty(),
            isPopupCapture = isPopup
        )
        addSniffedUnique(captured)
        pendingCapture = captured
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

    BackHandler(enabled = canGoBack || currentUrl.isNotBlank()) {
        if (canGoBack) {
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
            activePopups.forEach { runCatching { it.stopLoading(); it.destroy() } }
            activePopups.clear()
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.removeJavascriptInterface("VeloxBlobBridge")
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
        // Compact One UI 7 AMOLED Browser Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(
                onClick = {
                    if (canGoBack) {
                        webViewRef?.goBack()
                    } else if (currentUrl.isNotBlank()) {
                        currentUrl = ""
                        addressText = ""
                        onUrlChanged(null)
                    }
                },
                enabled = canGoBack || currentUrl.isNotBlank(),
                modifier = Modifier.size(40.dp).testTag("browser_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = if (canGoBack || currentUrl.isNotBlank()) VeloxColors.TextPrimary else VeloxColors.TextTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Pill Address Input
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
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

        // Viewport (Lazy WebView only instantiated when a URL is active)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (currentUrl.isBlank()) {
                BrowserStartPage(
                    bookmarks = bookmarks,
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
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.BLACK)

                            val mainWebView = this
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(mainWebView, true)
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
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                allowFileAccess = false
                                allowContentAccess = false
                                userAgentString = if (desktopMode) {
                                    UserAgentPreset.DESKTOP_CHROME.value
                                } else {
                                    UserAgentPreset.CHROME_ANDROID_15.value
                                }
                            }

                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onBlobData(token: String, fileName: String, mimeType: String, dataUrl: String) {
                                        if (token != bridgeToken) return
                                        val decoded = WebDownloadSniffer.decodeDataUri(dataUrl, fileName) ?: return
                                        post {
                                            onBlobDownloaded(
                                                decoded.first,
                                                decoded.second.ifBlank { mimeType },
                                                currentUrl.ifBlank { "blob:" },
                                                decoded.third
                                            )
                                        }
                                    }
                                },
                                "VeloxBlobBridge"
                            )

                            setDownloadListener(
                                DownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                                    post {
                                        handleCapturedHttpDownload(url, userAgent, contentDisposition, mimetype, contentLength, false)
                                    }
                                }
                            )

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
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
                                }

                                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString() ?: return null
                                    if (latestAdBlock && WebDownloadSniffer.isAdOrTrackerRequest(reqUrl)) {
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
                                    val popupWebView = WebView(ctx).apply popup@{
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                        settings.apply {
                                            javaScriptEnabled = true
                                            domStorageEnabled = true
                                            allowFileAccess = false
                                            allowContentAccess = false
                                            userAgentString = view?.settings?.userAgentString
                                        }
                                        setDownloadListener { dlUrl, ua, disp, mime, len ->
                                            post {
                                                handleCapturedHttpDownload(dlUrl, ua, disp, mime, len, true)
                                                activePopups.remove(this@popup)
                                                destroy()
                                            }
                                        }
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(popup: WebView?, request: WebResourceRequest?): Boolean {
                                                val popupUrl = request?.url?.toString() ?: return false
                                                val scheme = request.url?.scheme?.lowercase().orEmpty()
                                                if (scheme != "http" && scheme != "https") return true
                                                if (latestAdBlock && WebDownloadSniffer.isAdOrTrackerRequest(popupUrl)) {
                                                    post { activePopups.remove(this@popup); destroy() }
                                                    return true
                                                }

                                                val cookies = runCatching { CookieManager.getInstance().getCookie(popupUrl) }.getOrNull().orEmpty()
                                                val sniffed = WebDownloadSniffer.sniffRequestUrl(
                                                    url = popupUrl,
                                                    referer = currentUrl,
                                                    cookies = cookies,
                                                    userAgent = settings.userAgentString.orEmpty()
                                                )
                                                if (sniffed != null) {
                                                    post {
                                                        val flagged = sniffed.copy(isPopupCapture = true)
                                                        addSniffedUnique(flagged)
                                                        pendingCapture = flagged
                                                        activePopups.remove(this@popup)
                                                        destroy()
                                                    }
                                                    return true
                                                }
                                                if (isUserGesture) {
                                                    post {
                                                        view?.loadUrl(popupUrl)
                                                        activePopups.remove(this@popup)
                                                        destroy()
                                                    }
                                                    return true
                                                }
                                                return false
                                            }
                                        }
                                    }
                                    activePopups.add(popupWebView)
                                    popupWebView.postDelayed({
                                        if (activePopups.remove(popupWebView)) runCatching { popupWebView.destroy() }
                                    }, 15_000L)

                                    transport.webView = popupWebView
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }

                            webViewRef = this
                            loadUrl(currentUrl)
                        }
                    }
                )
            }

            // Floating Thumb-Zone Detected Resources Pill
            androidx.compose.animation.AnimatedVisibility(
                visible = sniffedList.isNotEmpty(),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(VeloxColors.CyanPrimary)
                        .clickable { showDetectedSheet = true }
                        .testTag("browser_detected_pill")
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, tint = VeloxColors.PitchBlack, modifier = Modifier.size(19.dp))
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

    if (showDetectedSheet) {
        DetectedResourcesSheet(
            sniffedList = sniffedList,
            defaultSegments = defaultSegments,
            onSelectResource = { resource ->
                showDetectedSheet = false
                pendingCapture = resource
            },
            onQuickDownload = { resource, segs ->
                onDownloadCaptured(resource, resource.fileName, segs)
                showDetectedSheet = false
            },
            onClearAll = {
                sniffedList.clear()
                showDetectedSheet = false
            },
            onDismiss = { showDetectedSheet = false }
        )
    }

    pendingCapture?.let { captured ->
        CapturedDownloadSheet(
            captured = captured,
            defaultSegments = defaultSegments,
            onConfirm = { fileName, segs ->
                pendingCapture = null
                onDownloadCaptured(captured, fileName, segs)
            },
            onDismiss = { pendingCapture = null }
        )
    }
}
