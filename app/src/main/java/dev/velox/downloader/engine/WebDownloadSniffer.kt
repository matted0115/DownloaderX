package dev.velox.downloader.engine

import android.util.Base64
import dev.velox.downloader.data.model.CategoryClassifier
import dev.velox.downloader.data.model.SniffedResource

/**
 * Inspects network URLs, pop-up redirects, and data: URIs inside the built-in Browser
 * to detect downloadable media, archives, APKs, documents, and streams of every format
 * while ignoring UI script/style/analytics noise.
 */
object WebDownloadSniffer {

    private val downloadableExtensions = setOf(
        // Video & streams
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "flv", "wmv", "3gp", "m3u8", "mpd", "ts", "m2ts", "ogv",
        // Audio
        "mp3", "flac", "wav", "aac", "ogg", "opus", "m4a", "wma", "alac", "aiff",
        // Archives & disk images
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "iso", "img", "tgz", "tbz2", "cbz", "cbr", "obb",
        // Apps & binaries
        "apk", "apks", "apkm", "xapk", "aab", "exe", "msi", "dmg", "pkg", "deb", "rpm", "appimage", "jar", "bin", "ipa",
        // Documents & books
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "mobi", "azw3", "djvu", "rtf", "csv", "txt",
        // High-value assets
        "psd", "ai", "blend", "stl", "obj", "torrent"
    )

    private val ignoredExtensions = setOf(
        "js", "mjs", "css", "map", "woff", "woff2", "ttf", "otf", "eot",
        "ico", "svg", "html", "htm", "php", "asp", "aspx", "jsp", "json"
    )

    private val noiseKeywords = listOf(
        "google-analytics", "doubleclick", "googletagmanager", "googlesyndication",
        "facebook.com/tr", "analytics.", "/pixel", "/beacon", "/ads/", "adservice."
    )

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
        if (ext in ignoredExtensions) return null

        val isHls = ext == "m3u8" || lower.contains(".m3u8?") || lower.contains("/hls/") && lower.contains("playlist")
        val isDash = ext == "mpd" || lower.contains(".mpd?")
        val hasDownloadHint = lower.contains("response-content-disposition=attachment") ||
            lower.contains("download=1") ||
            lower.contains("dl=1") ||
            lower.contains("/download/") && ext.isNotEmpty()

        if (ext !in downloadableExtensions && !isHls && !isDash && !hasDownloadHint) {
            return null
        }

        // Ignore tiny individual HLS .ts chunks when the .m3u8 playlist is what should be downloaded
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

    /**
     * Safely decodes a `data:<mime>;base64,<payload>` URI into bytes and a sanitized file name.
     */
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
