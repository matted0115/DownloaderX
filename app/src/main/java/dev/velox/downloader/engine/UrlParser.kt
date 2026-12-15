package dev.velox.downloader.engine

import dev.velox.downloader.data.model.ParsedLinkEntry
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Smart text & batch link extractor:
 * - Extracts HTTP/HTTPS URLs from raw arbitrary text, chat messages, articles, or .txt files
 * - Supports numeric range expansion (`https://host/file_[01-05].zip`)
 * - Supports optional indented `out=` and `checksum=` directives after any URL line
 */
object UrlParser {

    private val rangePattern = Regex("""\[(\d+)-(\d+)(?::(\d+))?]""")
    private val alphaRangePattern = Regex("""\[([a-zA-Z])-([a-zA-Z])]""")
    private val inlineUrlPattern = Regex("""(?:https?|rtmps?|rtsps?|mmsh?|srt|udp)://[^\s<>"{}|\\^`']+""", RegexOption.IGNORE_CASE)
    private val trackingParamNames = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id",
        "fbclid", "gclid", "dclid", "msclkid", "igshid", "mc_cid", "mc_eid", "ref_src", "si"
    )
    private val filenameStarPattern = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;\r\n]+)""")
    private val filenameQuotedPattern = Regex("""filename\s*=\s*"([^"]+)"""")
    private val filenameBarePattern = Regex("""filename\s*=\s*([^;\r\n]+)""")

    fun parseBatchInput(rawInput: String): List<ParsedLinkEntry> {
        val entries = mutableListOf<ParsedLinkEntry>()
        val seenUrls = LinkedHashSet<String>()
        val lines = rawInput.lines()
        var currentIndex = -1

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            // Indented metadata directives (aria2-style `  out=name.zip` or `  checksum=sha-256=...`)
            if ((rawLine.startsWith(" ") || rawLine.startsWith("\t")) && currentIndex >= 0) {
                val eqIndex = trimmed.indexOf('=')
                if (eqIndex > 0) {
                    val key = trimmed.substring(0, eqIndex).trim().lowercase()
                    val value = trimmed.substring(eqIndex + 1).trim()
                    when (key) {
                        "out" -> if (value.isNotEmpty()) {
                            entries[currentIndex] = entries[currentIndex].copy(explicitFileName = sanitizeFileName(value))
                        }
                        "checksum" -> if (value.isNotEmpty()) {
                            val normalizedChecksum = value
                                .replace(Regex("""^(?:sha-?256|sha-?512|sha-?1|md5)\s*[:=]\s*""", RegexOption.IGNORE_CASE), "")
                                .trim()
                            entries[currentIndex] = entries[currentIndex].copy(
                                expectedChecksum = normalizedChecksum
                            )
                        }
                    }
                    continue
                }
            }

            // PLS playlist support (`File1=https://...`)
            if (trimmed.startsWith("File", ignoreCase = true) && trimmed.contains('=')) {
                val rhs = trimmed.substringAfter('=').trim()
                if (isSupportedHttpUrl(rhs)) {
                    for (expanded in expandUrlRange(rhs)) {
                        if (seenUrls.add(expanded)) {
                            entries.add(ParsedLinkEntry(url = expanded))
                            currentIndex = entries.lastIndex
                        }
                    }
                    continue
                }
            }

            // Tab-separated export format support (`Name\tURL\tSize`)
            if (trimmed.contains('\t')) {
                val parts = trimmed.split('\t')
                val urlPart = parts.firstOrNull { isSupportedHttpUrl(it.trim()) }?.trim()
                if (urlPart != null) {
                    val explicitName = parts.firstOrNull()?.trim().orEmpty().takeIf {
                        it.isNotBlank() && !isSupportedHttpUrl(it) && !it.equals("Name", ignoreCase = true)
                    }.orEmpty()
                    for (expanded in expandUrlRange(urlPart)) {
                        if (seenUrls.add(expanded)) {
                            entries.add(
                                ParsedLinkEntry(
                                    url = expanded,
                                    explicitFileName = if (explicitName.isNotBlank()) sanitizeFileName(explicitName) else ""
                                )
                            )
                            currentIndex = entries.lastIndex
                        }
                    }
                    continue
                }
            }

            // Extract every HTTP/HTTPS URL embedded anywhere inside the line
            val matches = inlineUrlPattern.findAll(trimmed)
            for (match in matches) {
                val cleaned = cleanExtractedUrl(match.value)
                if (isSupportedHttpUrl(cleaned)) {
                    for (expanded in expandUrlRange(cleaned)) {
                        if (seenUrls.add(expanded)) {
                            entries.add(ParsedLinkEntry(url = expanded))
                            currentIndex = entries.lastIndex
                        }
                    }
                }
            }
        }
        return entries
    }

    fun extractFirstUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        return parseBatchInput(rawText).firstOrNull()?.url
    }

    fun isValidHttpUrl(candidate: String): Boolean = isSupportedHttpUrl(candidate)

    fun isSupportedHttpUrl(candidate: String): Boolean {
        val trimmed = candidate.trim()
        val lower = trimmed.lowercase()
        val validScheme = lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtmp://") ||
            lower.startsWith("rtmps://") ||
            lower.startsWith("rtsp://") ||
            lower.startsWith("rtsps://") ||
            lower.startsWith("mms://") ||
            lower.startsWith("mmsh://") ||
            lower.startsWith("srt://") ||
            lower.startsWith("udp://")
        if (!validScheme) return false
        val afterScheme = trimmed.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        return host.length >= 3 && (host.contains('.') || host.startsWith("localhost"))
    }

    fun expandUrlRange(url: String, maxExpansion: Int = 100): List<String> {
        val numMatch = rangePattern.find(url)
        if (numMatch != null) {
            val startStr = numMatch.groupValues[1]
            val endStr = numMatch.groupValues[2]
            val stepStr = numMatch.groupValues.getOrNull(3).orEmpty()
            val start = startStr.toIntOrNull() ?: return listOf(url)
            val end = endStr.toIntOrNull() ?: return listOf(url)
            val step = stepStr.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val count = if (end >= start) ((end - start) / step) + 1 else 0
            if (count <= 0 || count > maxExpansion) return listOf(url)

            val padWidth = if (startStr.startsWith("0") && startStr.length > 1) startStr.length else 0
            return (start..end step step).map { num ->
                val formatted = if (padWidth > 0) num.toString().padStart(padWidth, '0') else num.toString()
                url.replaceRange(numMatch.range, formatted)
            }
        }
        val alphaMatch = alphaRangePattern.find(url)
        if (alphaMatch != null) {
            val startCh = alphaMatch.groupValues[1].firstOrNull() ?: return listOf(url)
            val endCh = alphaMatch.groupValues[2].firstOrNull() ?: return listOf(url)
            val sameCase = (startCh.isLowerCase() && endCh.isLowerCase()) || (startCh.isUpperCase() && endCh.isUpperCase())
            if (sameCase && endCh >= startCh && (endCh - startCh + 1) <= maxExpansion) {
                return (startCh..endCh).map { ch -> url.replaceRange(alphaMatch.range, ch.toString()) }
            }
        }
        return listOf(url)
    }

    /**
     * Strips passive analytics/tracking query parameters (utm_*, fbclid, gclid, etc.)
     * while preserving authentication tokens, signatures, and content parameters untouched.
     */
    fun stripTrackingParameters(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return url
        val hashIdx = url.indexOf('#', startIndex = qIdx)
        val base = url.substring(0, qIdx)
        val query = if (hashIdx >= 0) url.substring(qIdx + 1, hashIdx) else url.substring(qIdx + 1)
        val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
        if (query.isBlank()) return url
        val kept = query.split('&').filter { pair ->
            val key = pair.substringBefore('=').lowercase()
            key.isNotBlank() && key !in trackingParamNames && !key.startsWith("utm_")
        }
        return if (kept.isEmpty()) "$base$fragment" else "$base?${kept.joinToString("&")}$fragment"
    }

    fun extractFileName(
        url: String,
        contentDisposition: String? = null,
        mimeType: String? = null
    ): String {
        if (!contentDisposition.isNullOrBlank()) {
            filenameStarPattern.find(contentDisposition)?.groupValues?.getOrNull(1)?.let { encoded ->
                val decoded = safeUrlDecode(encoded.trim())
                if (decoded.isNotBlank()) return sanitizeFileName(decoded)
            }
            filenameQuotedPattern.find(contentDisposition)?.groupValues?.getOrNull(1)?.let { quoted ->
                if (quoted.isNotBlank()) return sanitizeFileName(quoted.trim())
            }
            filenameBarePattern.find(contentDisposition)?.groupValues?.getOrNull(1)?.let { bare ->
                if (bare.isNotBlank()) return sanitizeFileName(bare.trim())
            }
        }

        val withoutQuery = url.substringBefore('?').substringBefore('#')
        val schemeIdx = withoutQuery.indexOf("://")
        val pathPart = if (schemeIdx >= 0) {
            val afterScheme = withoutQuery.substring(schemeIdx + 3)
            val slashIdx = afterScheme.indexOf('/')
            if (slashIdx >= 0) afterScheme.substring(slashIdx + 1) else ""
        } else {
            ""
        }

        val lastSegment = pathPart.trimEnd('/').substringAfterLast('/', "")
        if (lastSegment.isNotBlank()) {
            val decoded = safeUrlDecode(lastSegment)
            if (decoded.isNotBlank()) return sanitizeFileName(decoded)
        }

        val ext = guessExtensionFromMime(mimeType)
        val host = url.substringAfter("://", "file").substringBefore('/').substringBefore(':').ifBlank { "download" }
        return sanitizeFileName("${host}_${System.currentTimeMillis() % 100000}$ext")
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace('\\', '_')
            .replace('/', '_')
            .replace(Regex("""[<>:"|?*\u0000-\u001F]"""), "_")
            .trim()
            .trim('.')
        return if (cleaned.isEmpty()) "download_${System.currentTimeMillis() % 100000}" else cleaned.take(180)
    }

    private fun cleanExtractedUrl(raw: String): String {
        var result = raw.trim()
        while (result.isNotEmpty()) {
            val last = result.last()
            val shouldStrip = when (last) {
                '.', ',', ';', ':', '!', '?' -> true
                ')' -> result.count { it == ')' } > result.count { it == '(' }
                ']' -> result.count { it == ']' } > result.count { it == '[' }
                else -> false
            }
            if (shouldStrip) result = result.dropLast(1) else break
        }
        return unwrapRedirectUrl(result)
    }

    /**
     * Unwraps common outbound redirect wrappers (Google Search, YouTube, Facebook, Reddit, Outlook SafeLinks)
     * so copied links resolve directly to their clean destination URL without extra hops.
     */
    fun unwrapRedirectUrl(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return url
        val lower = url.lowercase()
        val targetParam = when {
            lower.contains("google.com/url?") || lower.contains("google.") && lower.contains("/url?") -> setOf("q", "url")
            lower.contains("youtube.com/redirect?") -> setOf("q")
            lower.contains("l.facebook.com/l.php?") || lower.contains("lm.facebook.com/l.php?") -> setOf("u")
            lower.contains("out.reddit.com/") -> setOf("url")
            lower.contains("safelinks.protection.outlook.com/") -> setOf("url")
            else -> return url
        }
        val query = url.substring(qIdx + 1).substringBefore('#')
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = pair.substring(0, eq).lowercase()
            if (key in targetParam) {
                val rawVal = pair.substring(eq + 1)
                val decoded = runCatching {
                    URLDecoder.decode(rawVal, StandardCharsets.UTF_8.name())
                }.getOrDefault(rawVal).trim()
                if (isSupportedHttpUrl(decoded)) return decoded
            }
        }
        return url
    }

    private fun safeUrlDecode(input: String): String {
        return runCatching {
            URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(input)
    }

    private fun guessExtensionFromMime(mimeType: String?): String {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return ".bin"
        return when (clean) {
            "video/mp4" -> ".mp4"
            "video/x-matroska" -> ".mkv"
            "video/webm" -> ".webm"
            "video/quicktime" -> ".mov"
            "video/x-msvideo" -> ".avi"
            "video/mp2t" -> ".ts"
            "video/3gpp" -> ".3gp"
            "video/x-flv" -> ".flv"
            "audio/mpeg" -> ".mp3"
            "audio/mp4", "audio/aac", "audio/x-m4a" -> ".m4a"
            "audio/flac" -> ".flac"
            "audio/ogg", "audio/opus" -> ".opus"
            "audio/wav", "audio/x-wav" -> ".wav"
            "application/zip", "application/x-zip-compressed" -> ".zip"
            "application/vnd.rar", "application/x-rar-compressed" -> ".rar"
            "application/x-7z-compressed" -> ".7z"
            "application/gzip", "application/x-gzip" -> ".gz"
            "application/x-xz" -> ".xz"
            "application/zstd" -> ".zst"
            "application/x-bzip2" -> ".bz2"
            "application/x-tar" -> ".tar"
            "application/x-iso9660-image" -> ".iso"
            "application/pdf" -> ".pdf"
            "application/epub+zip" -> ".epub"
            "application/vnd.android.package-archive" -> ".apk"
            "application/java-archive" -> ".jar"
            "application/x-msdownload", "application/vnd.microsoft.portable-executable" -> ".exe"
            "application/x-msi" -> ".msi"
            "application/x-apple-diskimage" -> ".dmg"
            "application/vnd.debian.binary-package" -> ".deb"
            "application/x-rpm" -> ".rpm"
            "application/x-bittorrent" -> ".torrent"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> ".docx"
            "application/msword" -> ".doc"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> ".xlsx"
            "application/vnd.ms-excel" -> ".xls"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> ".pptx"
            "application/vnd.ms-powerpoint" -> ".ppt"
            "application/json" -> ".json"
            "application/xml", "text/xml" -> ".xml"
            "text/csv" -> ".csv"
            "text/vtt" -> ".vtt"
            "application/x-subrip" -> ".srt"
            "image/png" -> ".png"
            "image/jpeg" -> ".jpg"
            "image/webp" -> ".webp"
            "image/gif" -> ".gif"
            "image/avif" -> ".avif"
            "image/heic", "image/heif" -> ".heic"
            "image/svg+xml" -> ".svg"
            "image/tiff" -> ".tiff"
            "text/html", "application/xhtml+xml" -> ".html"
            "text/markdown" -> ".md"
            "text/plain" -> ".txt"
            else -> ".bin"
        }
    }

    /**
     * Parses pasted `curl 'https://...' -H 'Cookie: ...' -H 'Referer: ...' -H 'User-Agent: ...'` commands
     * from Chrome/Firefox DevTools so users can download authenticated links effortlessly.
     */
    fun parseCurlCommand(rawInput: String): dev.velox.downloader.data.model.ParsedCurlCommand? {
        val trimmed = rawInput.trim()
        if (!trimmed.startsWith("curl ", ignoreCase = true) && !trimmed.startsWith("curl\t", ignoreCase = true)) {
            return null
        }

        // Normalize backslash line continuations
        val normalized = trimmed.replace(Regex("""\\\r?\n"""), " ")
        val tokens = tokenizeShellArgs(normalized)
        if (tokens.size < 2) return null

        var url = ""
        var userAgent = ""
        var referer = ""
        var cookieHeader = ""
        var explicitName = ""

        var i = 1
        while (i < tokens.size) {
            val tok = tokens[i]
            when (tok) {
                "-H", "--header" -> {
                    val header = tokens.getOrNull(i + 1).orEmpty()
                    val colon = header.indexOf(':')
                    if (colon > 0) {
                        val name = header.substring(0, colon).trim().lowercase()
                        val value = header.substring(colon + 1).trim()
                        when (name) {
                            "user-agent" -> userAgent = value
                            "referer", "referrer" -> referer = value
                            "cookie" -> cookieHeader = value
                        }
                    }
                    i += 2
                }
                "-A", "--user-agent" -> {
                    userAgent = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                }
                "-e", "--referer" -> {
                    referer = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                }
                "-b", "--cookie" -> {
                    cookieHeader = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                }
                "-o", "--output" -> {
                    val out = tokens.getOrNull(i + 1).orEmpty()
                    if (out.isNotBlank()) explicitName = sanitizeFileName(out.substringAfterLast('/'))
                    i += 2
                }
                "--url" -> {
                    val candidate = tokens.getOrNull(i + 1).orEmpty()
                    if (isSupportedHttpUrl(candidate)) url = candidate
                    i += 2
                }
                else -> {
                    if (url.isBlank() && isSupportedHttpUrl(tok)) {
                        url = tok
                    }
                    i++
                }
            }
        }

        if (url.isBlank()) return null
        return dev.velox.downloader.data.model.ParsedCurlCommand(
            url = url,
            userAgent = userAgent,
            referer = referer,
            cookieHeader = cookieHeader,
            explicitFileName = explicitName
        )
    }

    /**
     * Parses pasted `wget` commands (e.g. `wget -O file.iso -U "..." --header="Cookie: ..." https://...`)
     * into the same structured request descriptor as `curl`.
     */
    fun parseWgetCommand(rawInput: String): dev.velox.downloader.data.model.ParsedCurlCommand? {
        val trimmed = rawInput.trim()
        if (!trimmed.startsWith("wget ", ignoreCase = true) && !trimmed.startsWith("wget\t", ignoreCase = true)) {
            return null
        }

        val normalized = trimmed.replace(Regex("""\\\r?\n"""), " ")
        val tokens = tokenizeShellArgs(normalized)
        if (tokens.size < 2) return null

        var url = ""
        var userAgent = ""
        var referer = ""
        var cookieHeader = ""
        var explicitName = ""

        fun applyHeader(header: String) {
            val colon = header.indexOf(':')
            if (colon > 0) {
                val name = header.substring(0, colon).trim().lowercase()
                val value = header.substring(colon + 1).trim()
                when (name) {
                    "user-agent" -> userAgent = value
                    "referer", "referrer" -> referer = value
                    "cookie" -> cookieHeader = value
                }
            }
        }

        var i = 1
        while (i < tokens.size) {
            val tok = tokens[i]
            when {
                tok == "-O" || tok == "--output-document" -> {
                    val out = tokens.getOrNull(i + 1).orEmpty()
                    if (out.isNotBlank() && out != "-") explicitName = sanitizeFileName(out.substringAfterLast('/'))
                    i += 2
                }
                tok.startsWith("--output-document=") -> {
                    val out = tok.substringAfter('=')
                    if (out.isNotBlank() && out != "-") explicitName = sanitizeFileName(out.substringAfterLast('/'))
                    i++
                }
                tok == "-U" || tok == "--user-agent" -> {
                    userAgent = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                }
                tok.startsWith("--user-agent=") -> {
                    userAgent = tok.substringAfter('=')
                    i++
                }
                tok == "--referer" -> {
                    referer = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                }
                tok.startsWith("--referer=") -> {
                    referer = tok.substringAfter('=')
                    i++
                }
                tok == "--header" -> {
                    applyHeader(tokens.getOrNull(i + 1).orEmpty())
                    i += 2
                }
                tok.startsWith("--header=") -> {
                    applyHeader(tok.substringAfter('='))
                    i++
                }
                else -> {
                    if (url.isBlank() && isSupportedHttpUrl(tok)) {
                        url = tok
                    }
                    i++
                }
            }
        }

        if (url.isBlank()) return null
        return dev.velox.downloader.data.model.ParsedCurlCommand(
            url = url,
            userAgent = userAgent,
            referer = referer,
            cookieHeader = cookieHeader,
            explicitFileName = explicitName
        )
    }

    private fun tokenizeShellArgs(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quoteChar: Char? = null
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (quoteChar != null) {
                if (ch == quoteChar) {
                    quoteChar = null
                } else if (ch == '\\' && quoteChar == '"' && i + 1 < input.length) {
                    cur.append(input[i + 1])
                    i++
                } else {
                    cur.append(ch)
                }
            } else {
                when {
                    ch == '\'' || ch == '"' -> quoteChar = ch
                    ch == '$' && i + 1 < input.length && input[i + 1] == '\'' -> {
                        quoteChar = '\''
                        i++
                    }
                    ch.isWhitespace() -> {
                        if (cur.isNotEmpty()) {
                            out.add(cur.toString())
                            cur.setLength(0)
                        }
                    }
                    else -> cur.append(ch)
                }
            }
            i++
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }
}

