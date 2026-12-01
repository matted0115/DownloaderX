package dev.velox.downloader.engine

import android.util.Base64
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.SniffedResource
import java.net.URI

/**
 * Universal web download sniffer & safe passive tracker shield:
 * - Captures direct files, HLS/DASH streams, signed CDN URLs, attachment query links, and data:/blob: downloads
 * - Injects a lightweight DOM & Blob capture hook into both main and pop-up WebViews
 * - Passive tracker shield ONLY blocks third-party analytics/tracking beacons and NEVER blocks
 *   main-frame navigations, pop-up redirects, or download-gating scripts.
 */
object WebDownloadSniffer {

    private val downloadableExtensions = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "flv", "wmv", "3gp", "m3u8", "mpd", "ts", "m2ts", "ogv",
        "mp3", "flac", "wav", "aac", "ogg", "opus", "m4a", "wma", "alac", "aiff",
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "iso", "img", "tgz", "tbz2", "cbz", "cbr", "obb",
        "apk", "apks", "apkm", "xapk", "aab", "exe", "msi", "dmg", "pkg", "deb", "rpm", "appimage", "jar", "bin", "ipa",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "mobi", "azw3", "djvu", "rtf", "csv", "txt",
        "psd", "ai", "blend", "stl", "obj", "torrent"
    )

    private val ignoredExtensions = setOf(
        "js", "mjs", "css", "map", "woff", "woff2", "ttf", "otf", "eot",
        "ico", "svg", "html", "htm", "php", "asp", "aspx", "jsp", "json", "png", "jpg", "jpeg", "gif", "webp"
    )

    /**
     * Strictly passive third-party telemetry/analytics beacons that are never part of a file download redirect chain.
     * Deliberately excludes redirector/shortener/file-host domains so downloads are NEVER halted or broken.
     */
    private val passiveTrackerHosts = setOf(
        "google-analytics.com",
        "analytics.google.com",
        "doubleclick.net",
        "pagead2.googlesyndication.com",
        "adservice.google.com",
        "scorecardresearch.com",
        "quantserve.com",
        "moatads.com",
        "hotjar.com",
        "mixpanel.com",
        "segment.io",
        "fullstory.com",
        "clarity.ms",
        "criteo.com",
        "taboola.com",
        "outbrain.com"
    )

    private val noiseKeywords = listOf(
        "google-analytics", "doubleclick", "googletagmanager", "googlesyndication",
        "facebook.com/tr", "/pixel", "/beacon", "/collect?", "adservice."
    )

    /**
     * Returns true ONLY for passive third-party tracking subresources.
     * Always returns false for main-frame navigations or URLs that look like file downloads.
     */
    fun isPassiveTrackerSubresource(url: String, isMainFrame: Boolean): Boolean {
        if (isMainFrame) return false
        val lower = url.lowercase()
        if (lower.contains("download") || lower.contains("attachment") || lower.contains(".m3u8") || lower.contains(".mp4")) {
            return false
        }
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return passiveTrackerHosts.any { blocked ->
            host == blocked || host.endsWith(".$blocked")
        }
    }

    fun sniffRequestUrl(
        url: String,
        referer: String,
        cookies: String,
        userAgent: String
    ): SniffedResource? {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        if (noiseKeywords.any { lower.contains(it) }) return null

        val pathOnly = lower.substringBefore('?').substringBefore('#')
        val ext = pathOnly.substringAfterLast('/', "").substringAfterLast('.', "")
        val hasStrongDownloadQuery = lower.contains("response-content-disposition=attachment") ||
            lower.contains("content-disposition=attachment") ||
            lower.contains("force-download") ||
            lower.contains("download=1") ||
            lower.contains("dl=1") ||
            lower.contains("mime=video") ||
            lower.contains("mime=audio") ||
            lower.contains("mime=application") ||
            ((lower.contains("x-amz-signature=") || lower.contains("x-goog-signature=")) &&
                (ext in downloadableExtensions || lower.contains("filename=")))

        if (ext in ignoredExtensions && !hasStrongDownloadQuery) return null

        val isHls = ext == "m3u8" || lower.contains(".m3u8?") || lower.contains("format=m3u8") ||
            (lower.contains("/hls/") && (lower.contains("playlist") || lower.contains("master") || lower.contains("index")))
        val isDash = ext == "mpd" || lower.contains(".mpd?")
        val hasPathDownloadHint = (lower.contains("/download/") || lower.contains("/releases/download/") || lower.contains("/files/")) &&
            ext.isNotEmpty() && ext !in ignoredExtensions

        if (ext !in downloadableExtensions && !isHls && !isDash && !hasStrongDownloadQuery && !hasPathDownloadHint) {
            return null
        }

        if (ext == "ts" && (lower.contains("seg") || lower.contains("chunk") || lower.contains("frag"))) {
            return null
        }

        val mime = guessMimeFromExtension(ext, isHls, isDash)
        val rawName = UrlParser.extractFileName(url, null, mime)
        val finalName = if (isHls && !rawName.endsWith(".ts", ignoreCase = true) && !rawName.endsWith(".mp4", ignoreCase = true)) {
            rawName.substringBeforeLast('.') + ".mp4"
        } else {
            rawName
        }

        return SniffedResource(
            url = url,
            fileName = finalName,
            mimeType = mime,
            category = CategoryClassifier.classify(finalName, mime),
            referer = referer,
            cookies = cookies,
            userAgent = userAgent,
            isStream = isHls || isDash,
            isPopupCapture = false
        )
    }

    fun buildCapturedDownload(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
        referer: String,
        cookies: String,
        userAgent: String,
        isPopupCapture: Boolean
    ): SniffedResource {
        val cleanMime = mimeType?.substringBefore(';')?.trim().orEmpty().ifBlank { "application/octet-stream" }
        val isHls = CategoryClassifier.isHlsUrlOrMime(url, cleanMime)
        val extracted = UrlParser.extractFileName(url, contentDisposition, cleanMime)
        val finalName = if (isHls && !extracted.endsWith(".mp4", ignoreCase = true) && !extracted.endsWith(".ts", ignoreCase = true)) {
            extracted.substringBeforeLast('.') + ".mp4"
        } else {
            extracted
        }
        return SniffedResource(
            url = url,
            fileName = finalName,
            mimeType = cleanMime,
            contentLength = contentLength,
            category = CategoryClassifier.classify(finalName, cleanMime),
            referer = referer,
            cookies = cookies,
            userAgent = userAgent,
            isStream = isHls,
            isPopupCapture = isPopupCapture
        )
    }

    fun decodeDataUri(dataUri: String, suggestedName: String? = null): Triple<String, String, ByteArray>? {
        if (!dataUri.startsWith("data:", ignoreCase = true)) return null
        val commaIdx = dataUri.indexOf(',')
        if (commaIdx <= 5) return null
        val meta = dataUri.substring(5, commaIdx)
        val payload = dataUri.substring(commaIdx + 1)
        val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
        val isBase64 = meta.contains(";base64", ignoreCase = true)

        val bytes = runCatching {
            if (isBase64) Base64.decode(payload, Base64.DEFAULT)
            else java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
        }.getOrNull() ?: return null

        val name = if (!suggestedName.isNullOrBlank()) {
            UrlParser.sanitizeFileName(suggestedName)
        } else {
            UrlParser.extractFileName("https://local.download/file", null, mime)
        }
        return Triple(name, mime, bytes)
    }

    /**
     * Generates a safe JS hook injected into main and pop-up WebViews to catch:
     * - Client-side Blob downloads (URL.createObjectURL + synthetic <a download>.click())
     * - Embedded <video>, <audio>, and <source> streams
     * - Direct <a download> links on the current DOM
     */
    fun buildPageCaptureScript(token: String, triggerDomScan: Boolean): String {
        val safeToken = org.json.JSONObject.quote(token)
        return """
            (function() {
                var tok = $safeToken;
                var bridge = window.DownloaderXBridge;
                if (!bridge) return;

                if (!window.__dxHooked) {
                    window.__dxHooked = true;
                    window.__dxBlobs = {};

                    var origCreate = URL.createObjectURL;
                    if (origCreate) {
                        URL.createObjectURL = function(obj) {
                            var u = origCreate.call(URL, obj);
                            try {
                                if (obj && typeof obj.size === 'number' && obj.size > 0 && obj.size <= 67108864) {
                                    window.__dxBlobs[u] = obj;
                                }
                            } catch (e) {}
                            return u;
                        };
                    }

                    var origClick = HTMLAnchorElement.prototype.click;
                    HTMLAnchorElement.prototype.click = function() {
                        try {
                            var href = this.href || '';
                            var dlName = this.getAttribute('download') || '';
                            if (href.indexOf('blob:') === 0 && window.__dxBlobs[href]) {
                                var blob = window.__dxBlobs[href];
                                var reader = new FileReader();
                                reader.onloadend = function() {
                                    if (typeof reader.result === 'string') {
                                        bridge.onBlobData(tok, dlName || 'download.bin', blob.type || 'application/octet-stream', reader.result);
                                    }
                                };
                                reader.readAsDataURL(blob);
                                return;
                            }
                            if (dlName && (href.indexOf('http://') === 0 || href.indexOf('https://') === 0)) {
                                bridge.onLinkDetected(tok, href, dlName, 'application/octet-stream');
                            }
                        } catch (e) {}
                        return origClick.apply(this, arguments);
                    };
                }

                if (${if (triggerDomScan) "true" else "false"}) {
                    var seen = {};
                    function report(u, name, mime) {
                        if (!u || seen[u]) return;
                        if (u.indexOf('http://') !== 0 && u.indexOf('https://') !== 0) return;
                        seen[u] = true;
                        bridge.onLinkDetected(tok, u, name || '', mime || '');
                    }
                    document.querySelectorAll('video, audio, source').forEach(function(el) {
                        var src = el.currentSrc || el.src || el.getAttribute('src');
                        var tag = (el.tagName || '').toLowerCase();
                        var mime = el.type || (tag === 'audio' ? 'audio/mpeg' : 'video/mp4');
                        if (src) report(src, '', mime);
                    });
                    document.querySelectorAll('a[download], a[href]').forEach(function(a) {
                        var href = a.href || '';
                        var dl = a.getAttribute('download');
                        if (dl !== null) {
                            report(href, dl || a.innerText || '', 'application/octet-stream');
                        } else if (/\.(mp4|mkv|webm|mp3|flac|zip|rar|7z|apk|pdf|iso|exe|dmg|m3u8|epub|docx|xlsx|pptx)(\?|#|$)/i.test(href)) {
                            report(href, '', '');
                        }
                    });
                    var imgCount = 0;
                    document.querySelectorAll('img').forEach(function(img) {
                        if (imgCount >= 24) return;
                        var w = img.naturalWidth || img.width || 0;
                        var h = img.naturalHeight || img.height || 0;
                        if (w >= 280 && h >= 180) {
                            var src = img.currentSrc || img.src || img.getAttribute('data-src') || '';
                            if (src && !/\.svg(\?|#|$)/i.test(src)) {
                                report(src, '', 'image/jpeg');
                                imgCount++;
                            }
                        }
                    });
                }
            })();
        """.trimIndent()
    }

    /**
     * Captures the live rendered DOM HTML of the active webpage so the specialized
     * ArticleExtractor can isolate the article body (even on JS-rendered pages) and convert it to PDF.
     */
    fun buildHtmlDumpScript(token: String): String {
        val safeToken = org.json.JSONObject.quote(token)
        return """
            (function() {
                try {
                    var bridge = window.DownloaderXBridge;
                    if (!bridge || !bridge.onPageHtmlCaptured) return;
                    var html = document.documentElement ? document.documentElement.outerHTML : '';
                    if (html.length > 4500000) { html = html.substring(0, 4500000); }
                    bridge.onPageHtmlCaptured($safeToken, window.location.href || '', html);
                } catch (e) {}
            })();
        """.trimIndent()
    }

    private fun guessMimeFromExtension(ext: String, isHls: Boolean, isDash: Boolean): String {
        if (isHls) return "application/vnd.apple.mpegurl"
        if (isDash) return "application/dash+xml"
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "m4a", "aac" -> "audio/aac"
            "ogg", "opus" -> "audio/ogg"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            "iso" -> "application/x-iso9660-image"
            "apk", "apks", "xapk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            else -> "application/octet-stream"
        }
    }
}
