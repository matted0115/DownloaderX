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
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "flv", "wmv", "3gp", "m3u8", "mpd", "ts", "m2ts", "ogv", "mpg", "mpeg", "vob",
        "mp3", "flac", "wav", "aac", "ogg", "opus", "m4a", "wma", "alac", "aiff", "amr", "mid", "midi",
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "lz4", "iso", "img", "tgz", "tbz2", "cbz", "cbr", "obb", "cab",
        "apk", "apks", "apkm", "xapk", "aab", "exe", "msi", "dmg", "pkg", "deb", "rpm", "appimage", "flatpak", "snap", "jar", "bin", "ipa", "run",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "epub", "mobi", "azw3", "fb2", "djvu", "rtf", "csv", "txt", "md",
        "srt", "ass", "vtt", "sub", "sql", "sqlite", "db", "yaml", "yml",
        "psd", "ai", "eps", "blend", "stl", "obj", "3mf", "fbx", "glb", "gltf", "dng", "raw", "tiff", "tif", "heic", "avif", "torrent"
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
        if (lower.contains("download") || lower.contains("attachment") || lower.contains(".m3u8") ||
            lower.contains(".mpd") || lower.contains(".mp4") || lower.contains(".webm")
        ) {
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
        userAgent: String,
        acceptHeader: String = ""
    ): SniffedResource? {
        val rawLower = url.lowercase()
        if (!rawLower.startsWith("http://") && !rawLower.startsWith("https://")) return null
        if (noiseKeywords.any { rawLower.contains(it) }) return null

        // Unwrap embedded Office Web Viewer / Google Docs Viewer proxy URLs (?src= / ?url= / ?file=)
        val effectiveUrl = unwrapViewerProxyUrl(url) ?: url
        val lower = effectiveUrl.lowercase()

        val pathOnly = lower.substringBefore('?').substringBefore('#')
        val ext = pathOnly.substringAfterLast('/', "").substringAfterLast('.', "")
        val hasDocExportQuery = lower.contains("export?format=pdf") ||
            lower.contains("export?format=docx") ||
            lower.contains("export?format=xlsx") ||
            lower.contains("export?format=pptx") ||
            lower.contains("export?format=odt") ||
            lower.contains("export?format=epub") ||
            lower.contains("format=pdf") ||
            lower.contains("output=pdf")
        val hasStrongDownloadQuery = hasDocExportQuery ||
            lower.contains("response-content-disposition=attachment") ||
            lower.contains("content-disposition=attachment") ||
            lower.contains("force-download") ||
            lower.contains("download=1") ||
            lower.contains("dl=1") ||
            lower.contains("mime=video") ||
            lower.contains("mime=audio") ||
            lower.contains("mime=application") ||
            ((lower.contains("x-amz-signature=") || lower.contains("x-goog-signature=")) &&
                (ext in downloadableExtensions || lower.contains("filename=")))
        val acceptHintBinary = acceptHeader.contains("application/pdf", ignoreCase = true) ||
            acceptHeader.contains("application/vnd.openxmlformats", ignoreCase = true)

        if (ext in ignoredExtensions && !hasStrongDownloadQuery && !acceptHintBinary) return null

        val isHls = ext == "m3u8" || lower.contains(".m3u8?") || lower.contains("format=m3u8") ||
            (lower.contains("/hls/") && (lower.contains("playlist") || lower.contains("master") || lower.contains("index")))
        val isDash = ext == "mpd" || lower.contains(".mpd?") || lower.contains("format=mpd") ||
            (lower.contains("/dash/") && (lower.contains("manifest") || lower.contains("stream")))
        val isLiveProto = CategoryClassifier.isLiveStreamProtocolUrl(effectiveUrl)
        val hasPathDownloadHint = (lower.contains("/download/") || lower.contains("/releases/download/") || lower.contains("/files/")) &&
            ext.isNotEmpty() && ext !in ignoredExtensions

        if (ext !in downloadableExtensions && !isHls && !isDash && !isLiveProto && !hasStrongDownloadQuery && !hasPathDownloadHint && !acceptHintBinary) {
            return null
        }

        if (ext == "ts" && (lower.contains("seg") || lower.contains("chunk") || lower.contains("frag"))) {
            return null
        }

        val mime = when {
            lower.contains("format=pdf") || lower.contains("output=pdf") || acceptHeader.contains("application/pdf", ignoreCase = true) -> "application/pdf"
            lower.contains("format=docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            lower.contains("format=xlsx") -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            lower.contains("format=pptx") -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> guessMimeFromExtension(ext, isHls, isDash)
        }
        val rawName = UrlParser.extractFileName(effectiveUrl, null, mime)
        val finalName = if ((isHls || isDash || isLiveProto) && !rawName.endsWith(".ts", ignoreCase = true) && !rawName.endsWith(".mp4", ignoreCase = true)) {
            rawName.substringBeforeLast('.') + ".mp4"
        } else {
            rawName
        }

        return SniffedResource(
            url = effectiveUrl,
            fileName = finalName,
            mimeType = mime,
            category = CategoryClassifier.classify(finalName, mime),
            referer = referer,
            cookies = cookies,
            userAgent = userAgent,
            isStream = isHls || isDash || isLiveProto,
            isDash = isDash,
            isLiveProtocol = isLiveProto,
            isPopupCapture = false,
            mediaHint = if (effectiveUrl != url) "Viewer Source" else ""
        )
    }

    private fun unwrapViewerProxyUrl(url: String): String? {
        val lower = url.lowercase()
        val isViewerProxy = lower.contains("view.officeapps.live.com") ||
            lower.contains("docs.google.com/gview") ||
            lower.contains("docs.google.com/viewer") ||
            lower.contains("pdfjs") ||
            lower.contains("viewer.html?")
        if (!isViewerProxy) return null
        val query = url.substringAfter('?', "")
        if (query.isBlank()) return null
        for (pair in query.split('&')) {
            val k = pair.substringBefore('=').lowercase()
            if (k == "src" || k == "url" || k == "file") {
                val decoded = runCatching {
                    java.net.URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                }.getOrDefault("")
                if (decoded.startsWith("http://", ignoreCase = true) || decoded.startsWith("https://", ignoreCase = true)) {
                    return decoded
                }
            }
        }
        return null
    }

    fun buildCapturedDownload(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
        referer: String,
        cookies: String,
        userAgent: String,
        isPopupCapture: Boolean,
        mediaHint: String = ""
    ): SniffedResource {
        val cleanMime = mimeType?.substringBefore(';')?.trim().orEmpty().ifBlank { "application/octet-stream" }
        val isHls = CategoryClassifier.isHlsUrlOrMime(url, cleanMime)
        val isDash = CategoryClassifier.isDashUrlOrMime(url, cleanMime)
        val isLiveProto = CategoryClassifier.isLiveStreamProtocolUrl(url)
        val extracted = UrlParser.extractFileName(url, contentDisposition, cleanMime)
        val finalName = if ((isHls || isDash || isLiveProto) && !extracted.endsWith(".mp4", ignoreCase = true) && !extracted.endsWith(".ts", ignoreCase = true)) {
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
            isStream = isHls || isDash || isLiveProto,
            isDash = isDash,
            isLiveProtocol = isLiveProto,
            isPopupCapture = isPopupCapture,
            mediaHint = mediaHint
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
     * Generates a unified JS capture hook injected into main and pop-up WebViews:
     * - Client-side Blob downloads up to 128 MB via chunked base64 transfer (zero IPC OOM)
     * - HLS (.m3u8 / LL-HLS), DASH (.mpd), and RTMP/RTSP links via fetch/XHR/DOM interception
     * - Gallery-dl-class full-resolution media scanner: <picture>, highest-width srcset,
     *   lazy data-src/data-original/data-full, OpenGraph og:image/og:video, JSON-LD MediaObjects,
     *   <video>/<audio>/<source>, and linked high-res files with dimension hints
     * - WebRTC RTCPeerConnection remote stream tracking for live browser capture
     */
    fun buildPageCaptureScript(token: String, triggerDomScan: Boolean): String {
        val safeToken = org.json.JSONObject.quote(token)
        return """
            (function() {
                var tok = $safeToken;
                var bridge = window.DownloaderXBridge;
                if (!bridge) return;

                function sendBlobChunked(blob, name, mime) {
                    if (!blob || !blob.size || blob.size > 134217728) return;
                    var transferId = 'b_' + Date.now() + '_' + Math.floor(Math.random() * 100000);
                    var chunkSize = 1572864;
                    var finalMime = mime || blob.type || 'application/octet-stream';
                    var finalName = name || 'download.bin';
                    if (bridge.onBlobChunkStart) {
                        bridge.onBlobChunkStart(tok, transferId, finalName, finalMime, blob.size);
                        var offset = 0;
                        function pump() {
                            if (offset >= blob.size) {
                                bridge.onBlobChunkFinish(tok, transferId);
                                return;
                            }
                            var slice = blob.slice(offset, offset + chunkSize);
                            var reader = new FileReader();
                            reader.onloadend = function() {
                                if (typeof reader.result === 'string') {
                                    var comma = reader.result.indexOf(',');
                                    var b64 = comma >= 0 ? reader.result.substring(comma + 1) : reader.result;
                                    bridge.onBlobChunkData(tok, transferId, b64);
                                }
                                offset += chunkSize;
                                setTimeout(pump, 0);
                            };
                            reader.readAsDataURL(slice);
                        }
                        pump();
                    } else if (blob.size <= 33554432) {
                        var r = new FileReader();
                        r.onloadend = function() {
                            if (typeof r.result === 'string') {
                                bridge.onBlobData(tok, finalName, finalMime, r.result);
                            }
                        };
                        r.readAsDataURL(blob);
                    }
                }

                window.__dxSendBlobChunked = sendBlobChunked;

                if (!window.__dxHooked) {
                    window.__dxHooked = true;
                    window.__dxBlobs = {};
                    window.__dxRtcStreams = [];

                    var origCreate = URL.createObjectURL;
                    if (origCreate) {
                        URL.createObjectURL = function(obj) {
                            var u = origCreate.call(URL, obj);
                            try {
                                if (obj && typeof obj.size === 'number' && obj.size > 0 && obj.size <= 134217728) {
                                    window.__dxBlobs[u] = obj;
                                }
                            } catch (e) {}
                            return u;
                        };
                    }

                    // Track incoming WebRTC MediaStreams for in-browser MediaRecorder capture
                    if (window.RTCPeerConnection && RTCPeerConnection.prototype) {
                        var origPc = window.RTCPeerConnection;
                        window.RTCPeerConnection = function() {
                            var pc = new (Function.prototype.bind.apply(origPc, [null].concat(Array.prototype.slice.call(arguments))))();
                            try {
                                pc.addEventListener('track', function(ev) {
                                    if (ev && ev.streams && ev.streams[0]) {
                                        if (window.__dxRtcStreams.indexOf(ev.streams[0]) === -1) {
                                            window.__dxRtcStreams.push(ev.streams[0]);
                                        }
                                    }
                                });
                            } catch (e) {}
                            return pc;
                        };
                        window.RTCPeerConnection.prototype = origPc.prototype;
                    }

                    var origClick = HTMLAnchorElement.prototype.click;
                    HTMLAnchorElement.prototype.click = function() {
                        try {
                            var href = this.href || '';
                            var dlName = this.getAttribute('download') || '';
                            if (href.indexOf('blob:') === 0 && window.__dxBlobs[href]) {
                                sendBlobChunked(window.__dxBlobs[href], dlName || 'download.bin', window.__dxBlobs[href].type || 'application/octet-stream');
                                return;
                            }
                            if (dlName && (href.indexOf('http://') === 0 || href.indexOf('https://') === 0)) {
                                bridge.onLinkDetected(tok, href, dlName, 'application/octet-stream', '');
                            }
                        } catch (e) {}
                        return origClick.apply(this, arguments);
                    };

                    function reportStreamUrl(raw) {
                        try {
                            if (typeof raw !== 'string') return;
                            if (/^(rtmps?|rtsps?|srt|mmsh?|udp):\/\//i.test(raw)) {
                                bridge.onLinkDetected(tok, raw, '', 'video/mp4', 'Live Protocol');
                                return;
                            }
                            var abs = new URL(raw, window.location.href).href;
                            if (/\.m3u8(\?|#|$)/i.test(abs)) {
                                bridge.onLinkDetected(tok, abs, '', 'application/vnd.apple.mpegurl', 'HLS');
                            } else if (/\.mpd(\?|#|$)/i.test(abs)) {
                                bridge.onLinkDetected(tok, abs, '', 'application/dash+xml', 'DASH');
                            }
                        } catch (e) {}
                    }

                    if (window.fetch) {
                        var origFetch = window.fetch;
                        window.fetch = function(input) {
                            try {
                                var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                                reportStreamUrl(u);
                            } catch (e) {}
                            return origFetch.apply(this, arguments);
                        };
                    }

                    if (window.XMLHttpRequest && XMLHttpRequest.prototype.open) {
                        var origXhrOpen = XMLHttpRequest.prototype.open;
                        XMLHttpRequest.prototype.open = function(method, url) {
                            try { reportStreamUrl(url); } catch (e) {}
                            return origXhrOpen.apply(this, arguments);
                        };
                    }
                }

                if (${if (triggerDomScan) "true" else "false"}) {
                    var seen = {};
                    function toAbs(u) {
                        try { return new URL(u, window.location.href).href; } catch (e) { return ''; }
                    }
                    function report(u, name, mime, hint) {
                        if (!u) return;
                        var isProto = /^(rtmps?|rtsps?|srt|mmsh?|udp):\/\//i.test(u);
                        var abs = isProto ? u : toAbs(u);
                        if (!abs || seen[abs]) return;
                        if (!isProto && abs.indexOf('http://') !== 0 && abs.indexOf('https://') !== 0) return;
                        seen[abs] = true;
                        bridge.onLinkDetected(tok, abs, name || '', mime || '', hint || '');
                    }
                    function bestFromSrcset(srcset) {
                        if (!srcset) return '';
                        var bestUrl = '';
                        var bestScore = -1;
                        srcset.split(',').forEach(function(part) {
                            var segs = part.trim().split(/\s+/);
                            if (!segs[0]) return;
                            var desc = segs[1] || '1x';
                            var num = parseFloat(desc) || 1;
                            var score = desc.indexOf('w') >= 0 ? num : num * 1000;
                            if (score > bestScore) {
                                bestScore = score;
                                bestUrl = segs[0];
                            }
                        });
                        return bestUrl;
                    }

                    // 1. Video / Audio / Source elements
                    document.querySelectorAll('video, audio, source').forEach(function(el) {
                        var src = el.currentSrc || el.src || el.getAttribute('src') || el.getAttribute('data-src');
                        var tag = (el.tagName || '').toLowerCase();
                        var mime = el.type || (tag === 'audio' ? 'audio/mpeg' : 'video/mp4');
                        var vw = el.videoWidth || 0;
                        var vh = el.videoHeight || 0;
                        var hint = (vw > 0 && vh > 0) ? (vw + '×' + vh) : '';
                        if (src && src.indexOf('blob:') !== 0) report(src, '', mime, hint);
                    });

                    // 2. Direct links, download buttons & streaming protocol links
                    document.querySelectorAll('a[download], a[href]').forEach(function(a) {
                        var href = a.href || a.getAttribute('href') || '';
                        var dl = a.getAttribute('download');
                        if (dl !== null) {
                            report(href, dl || a.innerText || '', 'application/octet-stream', '');
                        } else if (/^(rtmps?|rtsps?|srt|mmsh?|udp):\/\//i.test(href)) {
                            report(href, '', 'video/mp4', 'Live Protocol');
                        } else if (/\.(mp4|mkv|webm|mov|avi|flv|mp3|flac|wav|m4a|opus|ogg|zip|rar|7z|tar|gz|xz|zst|apk|apks|xapk|pdf|iso|exe|msi|dmg|deb|rpm|m3u8|mpd|epub|mobi|docx|xlsx|pptx|srt|vtt|torrent|jpg|jpeg|png|webp|avif|gif)(\?|#|$)/i.test(href)) {
                            report(href, '', '', '');
                        }
                    });

                    // 3. OpenGraph / Twitter Card / JSON-LD structured media (Gallery-dl style)
                    document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:image"], meta[name="twitter:image"]').forEach(function(m) {
                        var c = m.getAttribute('content') || '';
                        var prop = (m.getAttribute('property') || m.getAttribute('name') || '').toLowerCase();
                        if (c && !/\.svg(\?|#|$)/i.test(c)) {
                            report(c, '', prop.indexOf('video') >= 0 ? 'video/mp4' : 'image/jpeg', 'Meta HD');
                        }
                    });

                    // 4. Full-resolution Gallery Images (<picture>, srcset, data-original/data-full, natural size)
                    var imgCount = 0;
                    document.querySelectorAll('picture source[srcset]').forEach(function(s) {
                        if (imgCount >= 40) return;
                        var best = bestFromSrcset(s.getAttribute('srcset') || '');
                        if (best && !/\.svg(\?|#|$)/i.test(best)) {
                            report(best, '', s.type || 'image/jpeg', 'Gallery HD');
                            imgCount++;
                        }
                    });
                    document.querySelectorAll('img').forEach(function(img) {
                        if (imgCount >= 48) return;
                        var w = img.naturalWidth || img.width || 0;
                        var h = img.naturalHeight || img.height || 0;
                        var hiRes = img.getAttribute('data-original') || img.getAttribute('data-full') || img.getAttribute('data-hi-res') || bestFromSrcset(img.getAttribute('srcset') || img.getAttribute('data-srcset') || '');
                        var src = hiRes || img.currentSrc || img.src || img.getAttribute('data-src') || '';
                        if ((w >= 240 && h >= 160) || hiRes) {
                            if (src && !/\.svg(\?|#|$)/i.test(src) && src.indexOf('data:') !== 0) {
                                var dimHint = (w > 0 && h > 0) ? (w + '×' + h) : 'Gallery';
                                report(src, '', 'image/jpeg', dimHint);
                                imgCount++;
                            }
                        }
                    });
                }
            })();
        """.trimIndent()
    }

    /**
     * Starts an in-browser MediaRecorder capture of any active WebRTC MediaStream or HTML5/MSE <video> element.
     * Calls bridge.onRecorderState(token, true, label) when active, or false on error.
     */
    fun buildVideoRecorderStartScript(token: String): String {
        val safeToken = org.json.JSONObject.quote(token)
        return """
            (function() {
                var tok = $safeToken;
                var bridge = window.DownloaderXBridge;
                if (!bridge || !window.MediaRecorder) {
                    if (bridge && bridge.onRecorderState) bridge.onRecorderState(tok, false, 'MediaRecorder unavailable on this page');
                    return;
                }
                try {
                    if (window.__dxRecorder && window.__dxRecorder.state === 'recording') {
                        return;
                    }
                    var stream = null;
                    var label = 'Live Video';
                    if (window.__dxRtcStreams && window.__dxRtcStreams.length > 0) {
                        for (var i = window.__dxRtcStreams.length - 1; i >= 0; i--) {
                            var s = window.__dxRtcStreams[i];
                            if (s && s.active && s.getTracks().length > 0) {
                                stream = s;
                                label = 'WebRTC Stream';
                                break;
                            }
                        }
                    }
                    if (!stream) {
                        var videos = Array.prototype.slice.call(document.querySelectorAll('video'));
                        videos.sort(function(a, b) {
                            var aPlay = (!a.paused && !a.ended) ? 1 : 0;
                            var bPlay = (!b.paused && !b.ended) ? 1 : 0;
                            if (bPlay !== aPlay) return bPlay - aPlay;
                            return (b.videoWidth * b.videoHeight) - (a.videoWidth * a.videoHeight);
                        });
                        for (var v = 0; v < videos.length; v++) {
                            var el = videos[v];
                            if (el.srcObject && typeof el.srcObject.getTracks === 'function') {
                                stream = el.srcObject;
                                label = 'WebRTC / MediaStream';
                                break;
                            }
                            var capFn = el.captureStream || el.mozCaptureStream;
                            if (capFn) {
                                var captured = capFn.call(el);
                                if (captured && captured.getTracks().length > 0) {
                                    stream = captured;
                                    label = (el.videoWidth > 0 ? (el.videoWidth + '×' + el.videoHeight + ' ') : '') + 'Video Stream';
                                    break;
                                }
                            }
                        }
                    }
                    if (!stream) {
                        if (bridge.onRecorderState) bridge.onRecorderState(tok, false, 'Play a video or start a WebRTC stream first');
                        return;
                    }
                    var mimeOptions = [
                        'video/webm;codecs=vp9,opus',
                        'video/webm;codecs=vp8,opus',
                        'video/webm;codecs=h264,opus',
                        'video/webm'
                    ];
                    var chosenMime = '';
                    for (var m = 0; m < mimeOptions.length; m++) {
                        if (MediaRecorder.isTypeSupported(mimeOptions[m])) {
                            chosenMime = mimeOptions[m];
                            break;
                        }
                    }
                    var chunks = [];
                    var rec = chosenMime ? new MediaRecorder(stream, { mimeType: chosenMime, videoBitsPerSecond: 6000000 }) : new MediaRecorder(stream);
                    rec.ondataavailable = function(e) {
                        if (e.data && e.data.size > 0) chunks.push(e.data);
                    };
                    rec.onstop = function() {
                        try {
                            var finalBlob = new Blob(chunks, { type: chosenMime || 'video/webm' });
                            var title = (document.title || 'live_capture').replace(/[^a-zA-Z0-9_-]+/g, '_').substring(0, 48);
                            if (window.__dxSendBlobChunked && finalBlob.size > 0) {
                                window.__dxSendBlobChunked(finalBlob, title + '_' + Date.now() + '.webm', 'video/webm');
                            }
                        } catch (e) {}
                        window.__dxRecorder = null;
                        if (bridge.onRecorderState) bridge.onRecorderState(tok, false, 'Recording saved');
                    };
                    window.__dxRecorder = rec;
                    rec.start(1000);
                    if (bridge.onRecorderState) bridge.onRecorderState(tok, true, label);
                } catch (err) {
                    if (bridge.onRecorderState) bridge.onRecorderState(tok, false, 'Could not record protected or cross-origin canvas');
                }
            })();
        """.trimIndent()
    }

    fun buildVideoRecorderStopScript(): String {
        return """
            (function() {
                try {
                    if (window.__dxRecorder && window.__dxRecorder.state === 'recording') {
                        window.__dxRecorder.stop();
                    }
                } catch (e) {}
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
            "xz" -> "application/x-xz"
            "zst" -> "application/zstd"
            "iso" -> "application/x-iso9660-image"
            "apk", "apks", "apkm", "xapk" -> "application/vnd.android.package-archive"
            "exe" -> "application/x-msdownload"
            "dmg" -> "application/x-apple-diskimage"
            "deb" -> "application/vnd.debian.binary-package"
            "torrent" -> "application/x-bittorrent"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> "application/octet-stream"
        }
    }
}
