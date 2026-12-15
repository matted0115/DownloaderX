package dev.velox.downloader.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.Keep
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.SniffedResource
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val MAX_STAGED_BLOB_BYTES = 134_217_728L // 128 MB hard safety cap

class StagedBlobTransfer(
    val fileName: String,
    val mimeType: String,
    val tempFile: File,
    val outStream: BufferedOutputStream,
    val bytesWritten: AtomicLong = AtomicLong(0L)
)

/**
 * R8/ProGuard-safe named JavaScript bridge for the DownloaderX Capture Browser.
 * Dispatches all UI/WebView mutations safely onto the Main Looper and guards against
 * post-destroy invocations so background Chromium JavaBridge threads never crash Compose state.
 */
@Keep
class DownloaderXJsBridge(
    private val appContext: Context,
    hostWebView: WebView,
    private val bridgeToken: String,
    private val isPopup: Boolean,
    private val stagedBlobs: ConcurrentHashMap<String, StagedBlobTransfer>,
    private val activeUrlProvider: () -> String,
    private val onBlobDownloaded: (fileName: String, mimeType: String, sourceUrl: String, bytes: ByteArray) -> Unit,
    private val onBlobFileDownloaded: (fileName: String, mimeType: String, sourceUrl: String, tempFile: File) -> Unit,
    private val onSniffedResource: (SniffedResource) -> Unit,
    private val onRecorderStateChanged: (recording: Boolean, message: String) -> Unit,
    private val onPageHtmlCaptured: (html: String, url: String) -> Unit,
    private val onUniversalScanResult: (payloadJson: String, html: String, url: String, cookies: String, ua: String) -> Unit,
    private val onClosePopup: () -> Unit,
    private val onBannerMessage: (String) -> Unit
) {
    private val webViewRef = WeakReference(hostWebView)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val disposed = AtomicBoolean(false)

    fun dispose() {
        disposed.set(true)
        webViewRef.clear()
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (disposed.get()) return
        mainHandler.post {
            if (!disposed.get()) {
                runCatching { block() }
            }
        }
    }

    @JavascriptInterface
    fun onBlobData(token: String, fileName: String, mimeType: String, dataUrl: String) {
        if (disposed.get() || token != bridgeToken) return
        val decoded = WebDownloadSniffer.decodeDataUri(dataUrl, fileName) ?: return
        runOnMain {
            onBlobDownloaded(
                decoded.first,
                decoded.second.ifBlank { mimeType },
                activeUrlProvider().ifBlank { "blob:" },
                decoded.third
            )
            if (isPopup) onClosePopup()
        }
    }

    @JavascriptInterface
    fun onBlobChunkStart(token: String, transferId: String, fileName: String, mimeType: String, totalBytes: Long) {
        if (disposed.get() || token != bridgeToken || transferId.isBlank() || totalBytes <= 0L || totalBytes > MAX_STAGED_BLOB_BYTES) return
        if (stagedBlobs.size >= 4) return
        runCatching {
            val tempFile = File.createTempFile("blob_", ".tmp", appContext.cacheDir)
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
        if (disposed.get() || token != bridgeToken || base64Chunk.isEmpty()) return
        val transfer = stagedBlobs[transferId] ?: return
        runCatching {
            val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
            val written = transfer.bytesWritten.addAndGet(bytes.size.toLong())
            if (written > MAX_STAGED_BLOB_BYTES) {
                stagedBlobs.remove(transferId)?.let { aborted ->
                    runCatching { aborted.outStream.close() }
                    runCatching { aborted.tempFile.delete() }
                }
                runOnMain {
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
        if (disposed.get() || token != bridgeToken) return
        val transfer = stagedBlobs.remove(transferId) ?: return
        runCatching {
            transfer.outStream.flush()
            transfer.outStream.close()
        }
        runOnMain {
            onBlobFileDownloaded(
                transfer.fileName,
                transfer.mimeType,
                activeUrlProvider().ifBlank { "blob:" },
                transfer.tempFile
            )
            if (isPopup) onClosePopup()
        }
    }

    @JavascriptInterface
    fun onLinkDetected(token: String, url: String, suggestedName: String, mimeType: String, mediaHint: String) {
        if (disposed.get() || token != bridgeToken) return
        val lower = url.lowercase()
        val valid = lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            CategoryClassifier.isLiveStreamProtocolUrl(url)
        if (!valid) return
        runOnMain {
            val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            val ua = runCatching { webViewRef.get()?.settings?.userAgentString }.getOrNull().orEmpty()
            val disp = if (suggestedName.isNotBlank()) "attachment; filename=\"$suggestedName\"" else null
            val res = WebDownloadSniffer.buildCapturedDownload(
                url = url,
                contentDisposition = disp,
                mimeType = mimeType.ifBlank { null },
                contentLength = -1L,
                referer = activeUrlProvider(),
                cookies = cookies,
                userAgent = ua,
                isPopupCapture = isPopup,
                mediaHint = mediaHint
            )
            onSniffedResource(res)
        }
    }

    @JavascriptInterface
    fun onRecorderState(token: String, recording: Boolean, message: String) {
        if (disposed.get() || token != bridgeToken) return
        runOnMain {
            onRecorderStateChanged(recording, message)
        }
    }

    @JavascriptInterface
    fun onPageHtmlCaptured(token: String, url: String, html: String) {
        if (disposed.get() || token != bridgeToken) return
        val boundedHtml = if (html.length > 5_000_000) html.take(5_000_000) else html
        runOnMain {
            val candidateUrl = url.ifBlank { activeUrlProvider() }
            val safeUrl = if (candidateUrl.startsWith("http://", true) || candidateUrl.startsWith("https://", true)) {
                candidateUrl
            } else ""
            onPageHtmlCaptured(boundedHtml, safeUrl)
        }
    }

    @JavascriptInterface
    fun onUniversalScanResult(token: String, payloadJson: String, html: String) {
        if (disposed.get() || token != bridgeToken) return
        val boundedHtml = if (html.length > 3_000_000) html.take(3_000_000) else html
        runOnMain {
            val activeUrl = activeUrlProvider()
            val cookies = runCatching { CookieManager.getInstance().getCookie(activeUrl) }.getOrNull().orEmpty()
            val ua = runCatching { webViewRef.get()?.settings?.userAgentString }.getOrNull().orEmpty()
            onUniversalScanResult(payloadJson, boundedHtml, activeUrl, cookies, ua)
        }
    }
}
