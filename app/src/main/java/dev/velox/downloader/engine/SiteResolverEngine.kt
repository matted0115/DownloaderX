package dev.velox.downloader.engine

import androidx.compose.runtime.Immutable
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.ParsedLinkEntry
import dev.velox.downloader.data.model.UserAgentPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.util.Locale

@Immutable
data class ResolvedAssetItem(
    val title: String,
    val url: String,
    val fileName: String,
    val sizeBytes: Long = -1L,
    val mimeType: String = "",
    val category: DownloadCategory = DownloadCategory.OTHER
)

@Immutable
data class SiteResolutionResult(
    val sourceLabel: String,
    val collectionTitle: String,
    val rewrittenSingleUrl: String = "",
    val rewriteNote: String = "",
    val assets: List<ResolvedAssetItem> = emptyList()
) {
    val hasMultipleAssets: Boolean get() = assets.size > 1
    val hasAnyResult: Boolean get() = rewrittenSingleUrl.isNotBlank() || assets.isNotEmpty()
}

/**
 * Smart Site, Release, Cloud & Feed Resolver Engine:
 * - Zero-latency URL normalization: strips tracking params, converts GitHub/GitLab/HuggingFace blob
 *   pages to raw binaries, turns Dropbox/Google Drive viewer links into direct download endpoints
 * - Deep API & Feed Extraction:
 *   • GitHub Releases (latest or specific tag) -> lists all APK/ZIP/tarball assets with exact sizes
 *   • RSS / Atom Podcast & Media Feeds -> extracts every <enclosure> and <media:content> item
 *   • M3U / PLS Direct Media Playlists -> extracts track URLs with #EXTINF titles
 */
class SiteResolverEngine(
    private val standardClient: OkHttpClient
) {

    fun normalizeDirectUrl(rawUrl: String): Pair<String, String> =
        Companion.normalizeDirectUrl(rawUrl)

    fun looksLikeExpandableSource(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        val host = parsed.host.lowercase(Locale.US)
        val path = parsed.encodedPath.lowercase(Locale.US)
        return ((host == "github.com" || host == "www.github.com") && (path.contains("/releases") || parsed.pathSegments.filter { it.isNotBlank() }.size == 2)) ||
            ((host == "archive.org" || host == "www.archive.org") && path.startsWith("/details/")) ||
            path.endsWith(".rss") ||
            path.endsWith(".atom") ||
            path.endsWith(".xml") ||
            path.contains("/feed") ||
            path.endsWith(".pls") ||
            (path.endsWith(".m3u") && !path.endsWith(".m3u8")) ||
            host == "drive.google.com" ||
            host == "www.dropbox.com" ||
            host == "dropbox.com" ||
            host == "commons.wikimedia.org" ||
            host == "sourceforge.net" ||
            host == "gist.github.com" ||
            host == "pastebin.com" ||
            ((host == "github.com" || host == "huggingface.co") && path.contains("/blob/"))
    }

    suspend fun resolveSmartSource(
        rawUrl: String,
        userAgent: String = UserAgentPreset.CHROME_ANDROID_15.value
    ): Result<SiteResolutionResult> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawUrl.trim()
            require(UrlParser.isSupportedHttpUrl(trimmed)) { "Enter a valid http:// or https:// URL" }

            // 1) Check GitHub Releases API (supports /releases, /releases/tag/X, and repo root /owner/repo)
            parseGitHubReleaseTarget(trimmed)?.let { target ->
                return@runCatching fetchGitHubReleaseAssets(target, userAgent)
            }

            // 1b) Check Internet Archive (/details/<identifier>) metadata API
            parseArchiveOrgIdentifier(trimmed)?.let { identifier ->
                return@runCatching fetchArchiveOrgAssets(identifier, userAgent)
            }

            // 2) Instant direct-link rewrite (GitHub blob, HuggingFace, Dropbox, Drive, GitLab)
            val (normalized, note) = normalizeDirectUrl(trimmed)
            if (note.isNotBlank() && normalized != trimmed && !note.startsWith("Cleaned")) {
                val suggested = UrlParser.extractFileName(normalized, null, null)
                return@runCatching SiteResolutionResult(
                    sourceLabel = "Direct Link Resolver",
                    collectionTitle = suggested,
                    rewrittenSingleUrl = normalized,
                    rewriteNote = note,
                    assets = listOf(
                        ResolvedAssetItem(
                            title = suggested,
                            url = normalized,
                            fileName = suggested,
                            category = dev.velox.downloader.data.model.CategoryClassifier.classify(suggested)
                        )
                    )
                )
            }

            // 3) Fetch text content for RSS / Atom / PLS / M3U playlists
            val req = Request.Builder()
                .url(normalized)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, audio/x-mpegurl, audio/x-scpls, text/plain, */*")
                .build()

            standardClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} ${resp.message}")
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                val body = resp.body?.string()?.take(2 * 1024 * 1024).orEmpty()
                val trimmedBody = body.trimStart()

                when {
                    trimmedBody.startsWith("<") && (trimmedBody.contains("<rss", true) || trimmedBody.contains("<feed", true) || trimmedBody.contains("<enclosure", true)) -> {
                        parseRssAtomFeed(normalized, body)
                    }
                    trimmedBody.contains("[playlist]", ignoreCase = true) || normalized.lowercase(Locale.US).endsWith(".pls") -> {
                        parsePlsPlaylist(normalized, body)
                    }
                    (trimmedBody.startsWith("#EXTM3U") && !trimmedBody.contains("#EXT-X-TARGETDURATION")) ||
                        (normalized.lowercase(Locale.US).endsWith(".m3u") && !contentType.contains("mpegurl")) -> {
                        parseM3uPlaylist(normalized, body)
                    }
                    else -> {
                        SiteResolutionResult(
                            sourceLabel = "Direct URL",
                            collectionTitle = UrlParser.extractFileName(normalized, resp.header("Content-Disposition"), contentType),
                            rewrittenSingleUrl = normalized,
                            rewriteNote = note.ifBlank { "URL is already a direct endpoint" }
                        )
                    }
                }
            }
        }
    }

    private data class GitHubReleaseTarget(
        val owner: String,
        val repo: String,
        val tag: String? = null
    )

    private fun parseGitHubReleaseTarget(url: String): GitHubReleaseTarget? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val host = parsed.host.lowercase(Locale.US)
        if (host != "github.com" && host != "www.github.com") return null
        val segs = parsed.pathSegments.filter { it.isNotBlank() }
        if (segs.size == 2) {
            return GitHubReleaseTarget(segs[0], segs[1], null)
        }
        if (segs.size < 3 || !segs[2].equals("releases", ignoreCase = true)) return null
        val owner = segs[0]
        val repo = segs[1]
        val tag = if (segs.size >= 5 && segs[3].equals("tag", ignoreCase = true)) segs[4] else null
        return GitHubReleaseTarget(owner, repo, tag)
    }

    private fun parseArchiveOrgIdentifier(url: String): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val host = parsed.host.lowercase(Locale.US)
        if (host != "archive.org" && host != "www.archive.org") return null
        val segs = parsed.pathSegments.filter { it.isNotBlank() }
        if (segs.size >= 2 && segs[0].equals("details", ignoreCase = true)) {
            return segs[1]
        }
        return null
    }

    private fun fetchArchiveOrgAssets(
        identifier: String,
        userAgent: String
    ): SiteResolutionResult {
        val metaUrl = "https://archive.org/metadata/$identifier"
        val req = Request.Builder()
            .url(metaUrl)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .build()

        standardClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Internet Archive API returned HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            val meta = root.optJSONObject("metadata")
            val title = meta?.optString("title").orEmpty().ifBlank { identifier }
            val filesArr = root.optJSONArray("files") ?: JSONArray()
            val items = mutableListOf<ResolvedAssetItem>()
            val skippedFormats = setOf("metadata", "item tile", "archive bittorrent", "thumb", "thumbnail")

            for (i in 0 until filesArr.length()) {
                val f = filesArr.optJSONObject(i) ?: continue
                val rawName = f.optString("name").trim()
                if (rawName.isBlank() || rawName.endsWith("_meta.xml") || rawName.endsWith("_files.xml") || rawName.endsWith(".torrent")) continue
                val format = f.optString("format").trim().lowercase(Locale.US)
                if (format in skippedFormats) continue
                val size = f.optString("size").toLongOrNull() ?: f.optLong("size", -1L)
                val encodedPath = rawName.split('/').joinToString("/") { seg ->
                    java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                }
                val dlUrl = "https://archive.org/download/$identifier/$encodedPath"
                val cleanFile = UrlParser.sanitizeFileName(rawName.substringAfterLast('/'))
                items.add(
                    ResolvedAssetItem(
                        title = if (format.isNotBlank()) "$cleanFile ($format)" else cleanFile,
                        url = dlUrl,
                        fileName = cleanFile,
                        sizeBytes = size,
                        category = dev.velox.downloader.data.model.CategoryClassifier.classify(cleanFile)
                    )
                )
                if (items.size >= 80) break
            }
            return SiteResolutionResult(
                sourceLabel = "Internet Archive",
                collectionTitle = title,
                assets = items.sortedByDescending { it.sizeBytes }
            )
        }
    }

    private fun fetchGitHubReleaseAssets(
        target: GitHubReleaseTarget,
        userAgent: String
    ): SiteResolutionResult {
        val apiUrl = if (!target.tag.isNullOrBlank()) {
            "https://api.github.com/repos/${target.owner}/${target.repo}/releases/tags/${target.tag}"
        } else {
            "https://api.github.com/repos/${target.owner}/${target.repo}/releases/latest"
        }

        val req = Request.Builder()
            .url(apiUrl)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "application/vnd.github+json")
            .build()

        standardClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                // Fallback to listing releases if /latest returns 404 (pre-release only repos)
                if (resp.code == 404 && target.tag == null) {
                    return fetchFirstGitHubReleaseFromList(target, userAgent)
                }
                error("GitHub Releases API returned HTTP ${resp.code}")
            }
            val obj = JSONObject(resp.body?.string().orEmpty())
            return parseGitHubReleaseObject(target, obj)
        }
    }

    private fun fetchFirstGitHubReleaseFromList(
        target: GitHubReleaseTarget,
        userAgent: String
    ): SiteResolutionResult {
        val listUrl = "https://api.github.com/repos/${target.owner}/${target.repo}/releases?per_page=1"
        val req = Request.Builder()
            .url(listUrl)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "application/vnd.github+json")
            .build()
        standardClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("GitHub Releases API returned HTTP ${resp.code}")
            val arr = JSONArray(resp.body?.string().orEmpty())
            if (arr.length() == 0) error("No releases published in ${target.owner}/${target.repo}")
            return parseGitHubReleaseObject(target, arr.getJSONObject(0))
        }
    }

    private fun parseGitHubReleaseObject(
        target: GitHubReleaseTarget,
        obj: JSONObject
    ): SiteResolutionResult {
        val tagName = obj.optString("tag_name").ifBlank { target.tag ?: "latest" }
        val releaseName = obj.optString("name").ifBlank { "${target.repo} $tagName" }
        val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
        val items = mutableListOf<ResolvedAssetItem>()

        for (i in 0 until assetsArr.length()) {
            val a = assetsArr.optJSONObject(i) ?: continue
            val dlUrl = a.optString("browser_download_url").trim()
            val name = UrlParser.sanitizeFileName(a.optString("name").ifBlank { UrlParser.extractFileName(dlUrl, null, null) })
            val size = a.optLong("size", -1L)
            val mime = a.optString("content_type")
            if (UrlParser.isSupportedHttpUrl(dlUrl)) {
                items.add(
                    ResolvedAssetItem(
                        title = name,
                        url = dlUrl,
                        fileName = name,
                        sizeBytes = size,
                        mimeType = mime,
                        category = dev.velox.downloader.data.model.CategoryClassifier.classify(name, mime)
                    )
                )
            }
        }

        // Also offer source tarball if no binary assets exist
        if (items.isEmpty()) {
            val zipball = obj.optString("zipball_url").trim()
            if (UrlParser.isSupportedHttpUrl(zipball)) {
                val zipName = UrlParser.sanitizeFileName("${target.repo}-$tagName-source.zip")
                items.add(
                    ResolvedAssetItem(
                        title = "$zipName (Source Archive)",
                        url = zipball,
                        fileName = zipName,
                        mimeType = "application/zip",
                        category = DownloadCategory.ARCHIVE
                    )
                )
            }
        }

        return SiteResolutionResult(
            sourceLabel = "GitHub Release • $tagName",
            collectionTitle = releaseName,
            assets = items
        )
    }

    private fun parseRssAtomFeed(feedUrl: String, xml: String): SiteResolutionResult {
        val doc = Jsoup.parse(xml, feedUrl, Parser.xmlParser())
        val feedTitle = doc.selectFirst("channel > title, feed > title")?.text()?.trim().orEmpty()
            .ifBlank { "Media Feed" }

        val items = mutableListOf<ResolvedAssetItem>()
        val seen = LinkedHashSet<String>()

        val entries = doc.select("item, entry")
        for (entry in entries) {
            val itemTitle = entry.selectFirst("title")?.text()?.trim().orEmpty()
            val mediaEls = entry.select("enclosure[url], media|content[url], link[rel=enclosure][href]")
            for (el in mediaEls) {
                val rawLink = el.attr("url").ifBlank { el.attr("href") }.trim()
                if (!UrlParser.isSupportedHttpUrl(rawLink) || !seen.add(rawLink)) continue
                val mime = el.attr("type").trim()
                val size = el.attr("length").toLongOrNull()
                    ?: el.attr("fileSize").toLongOrNull()
                    ?: -1L
                val extractedName = UrlParser.extractFileName(rawLink, null, mime.ifBlank { null })
                val finalName = if (itemTitle.isNotBlank() && extractedName.startsWith("download")) {
                    val ext = extractedName.substringAfterLast('.', "mp3")
                    UrlParser.sanitizeFileName("${itemTitle.take(64)}.$ext")
                } else {
                    extractedName
                }
                items.add(
                    ResolvedAssetItem(
                        title = itemTitle.ifBlank { finalName },
                        url = rawLink,
                        fileName = finalName,
                        sizeBytes = size,
                        mimeType = mime,
                        category = dev.velox.downloader.data.model.CategoryClassifier.classify(finalName, mime.ifBlank { null })
                    )
                )
                if (items.size >= 100) break
            }
            if (items.size >= 100) break
        }

        return SiteResolutionResult(
            sourceLabel = "RSS / Podcast Feed",
            collectionTitle = feedTitle,
            assets = items
        )
    }

    private fun parsePlsPlaylist(playlistUrl: String, body: String): SiteResolutionResult {
        val fileMap = LinkedHashMap<Int, String>()
        val titleMap = LinkedHashMap<Int, String>()
        body.lineSequence().forEach { line ->
            val trimmed = line.trim()
            val fileMatch = Regex("""^File(\d+)\s*=\s*(.+)$""", RegexOption.IGNORE_CASE).find(trimmed)
            if (fileMatch != null) {
                val idx = fileMatch.groupValues[1].toIntOrNull() ?: return@forEach
                fileMap[idx] = fileMatch.groupValues[2].trim()
            }
            val titleMatch = Regex("""^Title(\d+)\s*=\s*(.+)$""", RegexOption.IGNORE_CASE).find(trimmed)
            if (titleMatch != null) {
                val idx = titleMatch.groupValues[1].toIntOrNull() ?: return@forEach
                titleMap[idx] = titleMatch.groupValues[2].trim()
            }
        }

        val items = fileMap.entries.mapNotNull { (idx, url) ->
            if (!UrlParser.isSupportedHttpUrl(url)) return@mapNotNull null
            val baseName = UrlParser.extractFileName(url, null, null)
            val title = titleMap[idx].orEmpty().ifBlank { baseName }
            ResolvedAssetItem(
                title = title,
                url = url,
                fileName = baseName,
                category = dev.velox.downloader.data.model.CategoryClassifier.classify(baseName)
            )
        }

        return SiteResolutionResult(
            sourceLabel = "PLS Playlist",
            collectionTitle = UrlParser.extractFileName(playlistUrl, null, null),
            assets = items
        )
    }

    private fun parseM3uPlaylist(playlistUrl: String, body: String): SiteResolutionResult {
        val baseHttp = playlistUrl.toHttpUrlOrNull()
        val items = mutableListOf<ResolvedAssetItem>()
        var pendingTitle = ""
        val seen = LinkedHashSet<String>()

        body.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isBlank() -> Unit
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingTitle = line.substringAfter(',', "").trim()
                }
                line.startsWith("#") -> Unit
                else -> {
                    val resolved = baseHttp?.resolve(line)?.toString() ?: line
                    if (UrlParser.isSupportedHttpUrl(resolved) && seen.add(resolved)) {
                        val fileName = UrlParser.extractFileName(resolved, null, null)
                        items.add(
                            ResolvedAssetItem(
                                title = pendingTitle.ifBlank { fileName },
                                url = resolved,
                                fileName = fileName,
                                category = dev.velox.downloader.data.model.CategoryClassifier.classify(fileName)
                            )
                        )
                    }
                    pendingTitle = ""
                }
            }
        }

        return SiteResolutionResult(
            sourceLabel = "M3U Playlist",
            collectionTitle = UrlParser.extractFileName(playlistUrl, null, null),
            assets = items
        )
    }

    fun toBatchLinkEntries(items: List<ResolvedAssetItem>): List<ParsedLinkEntry> =
        items.map {
            ParsedLinkEntry(
                url = it.url,
                explicitFileName = it.fileName
            )
        }

    companion object {
        private val TRACKING_PARAMS = setOf(
            "fbclid", "gclid", "dclid", "msclkid", "mc_cid", "mc_eid",
            "igshid", "si", "ref_src", "ref_url", "spm", "yclid", "_hsenc", "_hsmi"
        )

        fun normalizeDirectUrl(rawUrl: String): Pair<String, String> {
            val trimmed = rawUrl.trim()
            val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed to ""
            val host = parsed.host.lowercase(Locale.US)
            val path = parsed.encodedPath

            if ((host == "github.com" || host == "www.github.com") && path.contains("/blob/")) {
                val segments = parsed.pathSegments
                val blobIdx = segments.indexOf("blob")
                if (blobIdx >= 2 && blobIdx + 1 < segments.size) {
                    val owner = segments[0]
                    val repo = segments[1]
                    val rest = segments.subList(blobIdx + 1, segments.size).joinToString("/")
                    val raw = "https://raw.githubusercontent.com/$owner/$repo/$rest"
                    return raw to "GitHub Blob -> Raw Direct"
                }
            }

            if (host.contains("gitlab") && path.contains("/-/blob/")) {
                val raw = trimmed.replace("/-/blob/", "/-/raw/")
                return raw to "GitLab Blob -> Raw Direct"
            }

            if ((host == "huggingface.co" || host == "www.huggingface.co") && path.contains("/blob/")) {
                val raw = trimmed.replace("/blob/", "/resolve/")
                return raw to "HuggingFace Blob -> Direct Resolve"
            }

            if (host == "www.dropbox.com" || host == "dropbox.com") {
                val updated = parsed.newBuilder()
                    .removeAllQueryParameters("dl")
                    .addQueryParameter("dl", "1")
                    .build()
                    .toString()
                if (updated != trimmed) {
                    return updated to "Dropbox -> Direct Download"
                }
            }

            if (host == "drive.google.com") {
                val fileId = Regex("""/file/d/([A-Za-z0-9_-]{10,})""").find(path)?.groupValues?.getOrNull(1)
                    ?: parsed.queryParameter("id")?.takeIf { it.length >= 10 }
                if (!fileId.isNullOrBlank()) {
                    val direct = "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"
                    return direct to "Google Drive -> Direct Binary"
                }
            }

            if ((host == "sourceforge.net" || host == "www.sourceforge.net") && path.contains("/files/") && !path.endsWith("/download")) {
                val direct = trimmed.trimEnd('/') + "/download"
                return direct to "SourceForge -> Direct Mirror"
            }

            if (host == "commons.wikimedia.org" && path.startsWith("/wiki/File:")) {
                val fileName = path.removePrefix("/wiki/File:")
                if (fileName.isNotBlank()) {
                    val direct = "https://commons.wikimedia.org/wiki/Special:FilePath/$fileName"
                    return direct to "Wikimedia Commons -> Original File"
                }
            }

            if (host == "pastebin.com" && !path.startsWith("/raw/")) {
                val segs = parsed.pathSegments.filter { it.isNotBlank() }
                if (segs.size == 1 && segs[0].length in 6..12) {
                    return "https://pastebin.com/raw/${segs[0]}" to "Pastebin -> Raw Text"
                }
            }

            if (host == "gist.github.com" && !path.endsWith("/raw")) {
                val segs = parsed.pathSegments.filter { it.isNotBlank() }
                if (segs.size == 2) {
                    return "https://gist.githubusercontent.com/${segs[0]}/${segs[1]}/raw" to "GitHub Gist -> Raw File"
                }
            }

            if (parsed.querySize > 0) {
                var stripped = false
                val builder = parsed.newBuilder()
                for (name in parsed.queryParameterNames) {
                    val lower = name.lowercase(Locale.US)
                    if (lower.startsWith("utm_") || lower in TRACKING_PARAMS) {
                        builder.removeAllQueryParameters(name)
                        stripped = true
                    }
                }
                if (stripped) {
                    return builder.build().toString() to "Tracking params stripped"
                }
            }

            return trimmed to ""
        }

        fun canResolveSmartSource(rawUrl: String): Boolean {
            val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
            val host = parsed.host.lowercase(Locale.US)
            val path = parsed.encodedPath.lowercase(Locale.US)
            val isGitHubRelease = (host == "github.com" || host == "www.github.com") &&
                (path.contains("/releases") || parsed.pathSegments.filter { it.isNotBlank() }.size == 2)
            val isArchiveOrg = (host == "archive.org" || host == "www.archive.org") &&
                path.startsWith("/details/")
            val isFeedOrPlaylist = path.endsWith(".rss") || path.endsWith(".xml") ||
                path.endsWith(".atom") || path.endsWith(".pls") || path.endsWith(".m3u") ||
                path.contains("/feed") || path.contains("/rss")
            return isGitHubRelease || isArchiveOrg || isFeedOrPlaylist
        }
    }
}
