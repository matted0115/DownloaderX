package dev.velox.downloader.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Message
import android.util.Base64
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import dev.velox.downloader.data.model.SniffedResource
import dev.velox.downloader.data.model.UserAgentPreset
import dev.velox.downloader.engine.UrlParser
import dev.velox.downloader.engine.WebDownloadSniffer
import dev.velox.downloader.ui.components.CategoryIconBadge
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors
import java.net.URLEncoder
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Built-in AMOLED Smart Download Browser:
 * - Intercepts embedded website downloads, countdown redirects, and window.open() pop-up downloads
 * - Automatically carries page Cookies, Referer, and User-Agent into Velox's multi-threaded engine
 * - Passively sniffs videos, HLS (.m3u8), DASH, archives, APKs, documents, and binary streams
 * - Captures JavaScript blob: and data: URI downloads natively
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    initialUrl: String?,
    defaultSegments: Int,
    desktopMode: Boolean,
    onToggleDesktopMode: (Boolean) -> Unit,
    onDownloadCaptured: (resource: SniffedResource, fileName: String, segments: Int) -> Unit,
    onBlobDownloaded: (fileName: String, mimeType: String, sourceUrl: String, bytes: ByteArray) -> Unit,
    onBannerMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val bridgeToken = remember { UUID.randomUUID().toString() }

    var addressText by remember { mutableStateOf(initialUrl ?: "") }
    var currentUrl by remember { mutableStateOf(initialUrl ?: "") }
    var pageProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val sniffedList = remember { mutableStateListOf<SniffedResource>() }
    var showDetectedSheet by remember { mutableStateOf(false) }
    var pendingCapture by remember { mutableStateOf<SniffedResource?>(null) }

    // Ephemeral popup WebView reference cleaned up automatically
    val activePopups = remember { mutableListOf<WebView>() }

    fun addSniffedUnique(resource: SniffedResource) {
        if (sniffedList.none { it.url == resource.url }) {
            sniffedList.add(0, resource)
            if (sniffedList.size > 40) {
                sniffedList.removeAt(sniffedList.lastIndex)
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
        addressText = target
        currentUrl = target
        sniffedList.clear()
        webViewRef?.loadUrl(target)
        focusManager.clearFocus()
    }

    fun handleBlobOrDataDownload(
        webView: WebView?,
        url: String,
        contentDisposition: String?,
        mimeType: String?
    ) {
        if (url.startsWith("data:", ignoreCase = true)) {
            val suggested = contentDisposition?.let {
                UrlParser.extractFileName("https://local/file", it, mimeType)
            }
            val decoded = WebDownloadSniffer.decodeDataUri(url, suggested)
            if (decoded != null) {
                onBlobDownloaded(decoded.first, decoded.second, currentUrl.ifBlank { "data:" }, decoded.third)
            } else {
                onBannerMessage("Could not decode embedded data file")
            }
            return
        }

        if (url.startsWith("blob:", ignoreCase = true) && webView != null) {
            val safeName = org.json.JSONObject.quote(
                UrlParser.extractFileName("https://local/download", contentDisposition, mimeType)
            )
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

    // Load initialUrl when handed off from Add Sheet or Transfers
    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank() && initialUrl != currentUrl) {
            navigateToInput(initialUrl)
        }
    }

    // Apply Desktop / Mobile UA dynamically
    LaunchedEffect(desktopMode, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        val ua = if (desktopMode) {
            UserAgentPreset.DESKTOP_CHROME.value
        } else {
            UserAgentPreset.CHROME_ANDROID_15.value
        }
        if (wv.settings.userAgentString != ua) {
            wv.settings.userAgentString = ua
            if (currentUrl.isNotBlank()) wv.reload()
        }
    }

    BackHandler(enabled = canGoBack) {
        webViewRef?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            activePopups.forEach { runCatching { it.destroy() } }
            activePopups.clear()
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
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = { webViewRef?.goBack() },
                enabled = canGoBack,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("browser_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = if (canGoBack) VeloxColors.TextPrimary else VeloxColors.TextTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = { webViewRef?.goForward() },
                enabled = canGoForward,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("browser_forward_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = stringResource(R.string.cd_forward),
                    tint = if (canGoForward) VeloxColors.TextPrimary else VeloxColors.TextTertiary,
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
                    .padding(horizontal = 14.dp),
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
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { navigateToInput(addressText) }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("browser_url_input")
                    )
                }
                if (addressText.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = VeloxColors.TextTertiary,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { addressText = "" }
                    )
                }
            }

            IconButton(
                onClick = { onToggleDesktopMode(!desktopMode) },
                modifier = Modifier
                    .size(40.dp)
                    .testTag("browser_desktop_toggle")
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
                modifier = Modifier
                    .size(40.dp)
                    .testTag("browser_reload_button")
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
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(VeloxColors.SubtleDivider)
            )
        }

        // Main Browser Viewport + Floating Sniffed Files Pill
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (currentUrl.isBlank()) {
                BrowserStartPage(
                    onOpenUrl = { navigateToInput(it) },
                    onPasteAndGo = {
                        val clip = FormatUtils.readClipboardText(context)
                        if (!clip.isNullOrBlank()) navigateToInput(clip)
                        else onBannerMessage("Clipboard is empty")
                    }
                )
            }

            @SuppressLint("SetJavaScriptEnabled")
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (currentUrl.isBlank()) Modifier.size(0.dp) else Modifier),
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
                            databaseEnabled = true
                            javaScriptCanOpenWindowsAutomatically = true
                            setSupportMultipleWindows(true)
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            builtInZoomControls = true
                            displayZoomControls = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            // Hardened file/content isolation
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
                                    handleCapturedHttpDownload(
                                        url = url,
                                        userAgent = userAgent,
                                        contentDisposition = contentDisposition,
                                        mimeType = mimetype,
                                        contentLength = contentLength,
                                        isPopup = false
                                    )
                                }
                            }
                        )

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                // Block non-web schemes like file:// or intent://
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                isLoading = true
                                if (!url.isNullOrBlank()) {
                                    currentUrl = url
                                    addressText = url
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                if (!url.isNullOrBlank()) {
                                    currentUrl = url
                                    addressText = url
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString() ?: return null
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

                            /**
                             * Intercepts website pop-up windows (`window.open` / `target="_blank"`):
                             * Attaches a hidden popup transport WebView that follows redirects and catches
                             * DownloadListener triggers automatically, carrying cookies & referer into Velox.
                             */
                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?
                            ): Boolean {
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                val popupWebView = WebView(ctx).apply {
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
                                            handleCapturedHttpDownload(
                                                url = dlUrl,
                                                userAgent = ua,
                                                contentDisposition = disp,
                                                mimeType = mime,
                                                contentLength = len,
                                                isPopup = true
                                            )
                                            activePopups.remove(this)
                                            destroy()
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            popup: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val popupUrl = request?.url?.toString() ?: return false
                                            val scheme = request.url?.scheme?.lowercase().orEmpty()
                                            if (scheme != "http" && scheme != "https") return true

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
                                                    activePopups.remove(this@apply)
                                                    destroy()
                                                }
                                                return true
                                            }
                                            // If the popup is a regular webpage (not a direct file), navigate the main view if user-initiated
                                            if (isUserGesture) {
                                                post {
                                                    view?.loadUrl(popupUrl)
                                                    activePopups.remove(this@apply)
                                                    destroy()
                                                }
                                                return true
                                            }
                                            return false
                                        }
                                    }
                                }
                                activePopups.add(popupWebView)
                                // Safety cleanup if popup never triggers a download
                                popupWebView.postDelayed({
                                    if (activePopups.remove(popupWebView)) {
                                        runCatching { popupWebView.destroy() }
                                    }
                                }, 15_000L)

                                transport.webView = popupWebView
                                resultMsg.sendToTarget()
                                return true
                            }
                        }

                        webViewRef = this
                        if (currentUrl.isNotBlank()) {
                            loadUrl(currentUrl)
                        }
                    }
                }
            )

            // Floating Thumb-Zone Detected Resources Pill
            androidx.compose.animation.AnimatedVisibility(
                visible = sniffedList.isNotEmpty(),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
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
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = VeloxColors.PitchBlack,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = if (sniffedList.size == 1) {
                            stringResource(R.string.browser_detected_single)
                        } else {
                            stringResource(R.string.browser_detected_plural, sniffedList.size)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = VeloxColors.PitchBlack,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    // Detected Resources Sheet
    if (showDetectedSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDetectedSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = VeloxColors.ObsidianSurface,
            contentColor = VeloxColors.TextPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.browser_detected_sheet_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = VeloxColors.TextPrimary
                    )
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelLarge,
                        color = VeloxColors.TextSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                sniffedList.clear()
                                showDetectedSheet = false
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(sniffedList, key = { it.url }) { resource ->
                        OneUiSurfaceCard(
                            containerColor = VeloxColors.ObsidianCard,
                            cornerRadius = 20.dp,
                            onClick = {
                                showDetectedSheet = false
                                pendingCapture = resource
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CategoryIconBadge(category = resource.category)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = resource.fileName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = VeloxColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.MiddleEllipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    val subtitle = buildString {
                                        if (resource.isStream) append("HLS Stream • ")
                                        if (resource.isPopupCapture) append("Pop-up • ")
                                        if (resource.contentLength > 0L) {
                                            append(FormatUtils.formatBytes(resource.contentLength))
                                            append(" • ")
                                        }
                                        append(FormatUtils.hostFromUrl(resource.url))
                                    }
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = VeloxColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(VeloxColors.CyanPrimary)
                                        .clickable {
                                            onDownloadCaptured(resource, resource.fileName, defaultSegments)
                                            showDetectedSheet = false
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Download,
                                        contentDescription = "Download ${resource.fileName}",
                                        tint = VeloxColors.PitchBlack,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Immediate Pop-Up / Click Captured Download Sheet
    pendingCapture?.let { captured ->
        var editableName by remember(captured.url) { mutableStateOf(captured.fileName) }
        var segments by remember(captured.url) { mutableIntStateOf(defaultSegments.coerceIn(1, 24)) }

        ModalBottomSheet(
            onDismissRequest = { pendingCapture = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = VeloxColors.ObsidianSurface,
            contentColor = VeloxColors.TextPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CategoryIconBadge(category = captured.category)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (captured.isPopupCapture) "Pop-up Download Captured" else stringResource(R.string.browser_captured_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = VeloxColors.TextPrimary
                        )
                        Text(
                            text = buildString {
                                if (captured.contentLength > 0L) {
                                    append(FormatUtils.formatBytes(captured.contentLength))
                                    append(" • ")
                                }
                                if (captured.isStream) append("HLS Stream • ")
                                append(FormatUtils.hostFromUrl(captured.url))
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary
                        )
                    }
                }

                OutlinedTextField(
                    value = editableName,
                    onValueChange = { editableName = it },
                    label = { Text("File Name", color = VeloxColors.TextSecondary) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VeloxColors.CyanPrimary,
                        unfocusedBorderColor = VeloxColors.HairlineBorder,
                        focusedContainerColor = VeloxColors.ObsidianCard,
                        unfocusedContainerColor = VeloxColors.ObsidianCard,
                        focusedTextColor = VeloxColors.TextPrimary,
                        unfocusedTextColor = VeloxColors.TextPrimary,
                        cursorColor = VeloxColors.CyanPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.add_threads_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = VeloxColors.TextSecondary
                        )
                        Text(
                            text = "$segments threads",
                            style = MaterialTheme.typography.labelMedium,
                            color = VeloxColors.CyanPrimary
                        )
                    }
                    Slider(
                        value = segments.toFloat(),
                        onValueChange = { segments = it.roundToInt().coerceIn(1, 24) },
                        valueRange = 1f..24f,
                        steps = 22,
                        colors = SliderDefaults.colors(
                            thumbColor = VeloxColors.CyanPrimary,
                            activeTrackColor = VeloxColors.CyanPrimary,
                            inactiveTrackColor = VeloxColors.ObsidianElevated
                        )
                    )
                }

                if (captured.cookies.isNotBlank()) {
                    Text(
                        text = "Session cookies & referer attached automatically for authenticated download.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.EmeraldSuccess
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { pendingCapture = null },
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, VeloxColors.HairlineBorder),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text("Dismiss", color = VeloxColors.TextSecondary)
                    }
                    Button(
                        onClick = {
                            val res = captured
                            val name = editableName.trim().ifBlank { res.fileName }
                            pendingCapture = null
                            onDownloadCaptured(res, name, segments)
                        },
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VeloxColors.CyanPrimary,
                            contentColor = VeloxColors.PitchBlack
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(52.dp)
                            .testTag("browser_confirm_download_button")
                    ) {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.browser_start_turbo), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserStartPage(
    onOpenUrl: (String) -> Unit,
    onPasteAndGo: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VeloxColors.PitchBlack)
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Velox Browser",
            style = MaterialTheme.typography.headlineLarge,
            color = VeloxColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Open any webpage to capture pop-up downloads, countdown links, embedded videos, HLS streams, and blob files with full session cookies.",
            style = MaterialTheme.typography.bodyMedium,
            color = VeloxColors.TextSecondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onPasteAndGo,
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = VeloxColors.CyanPrimary,
                contentColor = VeloxColors.PitchBlack
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("browser_paste_go_button")
        ) {
            Text("Paste URL & Open", fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            QuickSiteCard(
                title = "DuckDuckGo",
                subtitle = "Search web",
                onClick = { onOpenUrl("https://duckduckgo.com") },
                modifier = Modifier.weight(1f)
            )
            QuickSiteCard(
                title = "Archive.org",
                subtitle = "Open files",
                onClick = { onOpenUrl("https://archive.org") },
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            QuickSiteCard(
                title = "GitHub",
                subtitle = "Releases",
                onClick = { onOpenUrl("https://github.com") },
                modifier = Modifier.weight(1f)
            )
            QuickSiteCard(
                title = "APKMirror",
                subtitle = "APKs",
                onClick = { onOpenUrl("https://www.apkmirror.com") },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun QuickSiteCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OneUiSurfaceCard(
        containerColor = VeloxColors.ObsidianCard,
        cornerRadius = 20.dp,
        onClick = onClick,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = VeloxColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = VeloxColors.TextTertiary
            )
        }
    }
}
