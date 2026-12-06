package dev.velox.downloader.engine

import dev.velox.downloader.data.model.CustomExtractorRules
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.DocumentCaptureBundle
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.GalleryItemKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.util.Locale

/**
 * Gallery-DL-Grade Native Media & Document Extractor Engine:
 * - Resolves original full-resolution URLs via srcset, <picture>, lazy high-res attributes,
 *   OpenGraph/Twitter cards, JSON-LD MediaObjects, CSS background-image, and smart CDN thumbnail upscalers
 * - Detects embedded documents (PDF, DOCX, XLSX, PPTX, ODT, EPUB, RTF) and viewer source links
 * - Executes user-defined Custom Site Extractor Models (CSS selectors + attribute rules + regex rewrites)
 */
object GalleryExtractorEngine {

    private val json = Json { ignoreUnknownKeys = true }

    private val docExtensions = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "epub", "mobi", "rtf", "csv"
    )
    private val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "m3u8", "mpd")
    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "avif", "gif", "heic", "heif", "bmp", "tiff")
    private val cssUrlRegex = Regex("""url\(\s*['"]?([^'")\s]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)

    /**
     * Parses a live browser universal scan JSON payload + HTML snapshot, upscaling thumbnail URLs
     * to highest quality and applying any matching enabled Custom Extractor Models.
     */
    fun buildBundleFromWebScan(
        payloadJson: String,
        htmlSnapshot: String,
        fallbackUrl: String,
        referer: String,
        cookieHeader: String,
        userAgent: String,
        customExtractors: List<CustomModelEntity> = emptyList()
    ): DocumentCaptureBundle {
        val root = runCatching { JSONObject(payloadJson) }.getOrNull() ?: JSONObject()
        val pageUrl = root.optString("url").ifBlank { fallbackUrl }
        val pageTitle = root.optString("title").ifBlank { pageUrl.substringAfter("://").substringBefore('/') }
        val viewerType = root.optString("viewerType")

        val seenUrls = LinkedHashSet<String>()
        val galleryItems = mutableListOf<GalleryItem>()
        val embeddedDocs = mutableListOf<GalleryItem>()
        val viewerPages = mutableListOf<GalleryItem>()

        // 1. Embedded Documents detected from DOM/iframes/anchors
        val docsArr = root.optJSONArray("docs") ?: JSONArray()
        for (i in 0 until docsArr.length()) {
            val obj = docsArr.optJSONObject(i) ?: continue
            val rawUrl = obj.optString("url")
            if (rawUrl.isBlank() || !seenUrls.add("doc:$rawUrl")) continue
            val name = UrlParser.extractFileName(rawUrl)
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            val mime = guessMimeForExt(ext, "application/pdf")
            embeddedDocs.add(
                GalleryItem(
                    id = "doc_$i",
                    url = rawUrl,
                    previewUrl = rawUrl,
                    title = obj.optString("title").ifBlank { name },
                    fileName = name,
                    mimeType = mime,
                    kind = GalleryItemKind.DOCUMENT,
                    sourceTag = obj.optString("hint").ifBlank { ext.uppercase(Locale.US).ifBlank { "DOC" } }
                )
            )
        }

        // 2. Same-origin rendered <canvas> document pages
        val canvasArr = root.optJSONArray("canvases") ?: JSONArray()
        for (i in 0 until canvasArr.length()) {
            val obj = canvasArr.optJSONObject(i) ?: continue
            val dataUri = obj.optString("dataUri")
            if (dataUri.isBlank()) continue
            val pageNum = obj.optInt("index", i + 1)
            viewerPages.add(
                GalleryItem(
                    id = "canvas_$pageNum",
                    url = "canvas://page_$pageNum",
                    previewUrl = dataUri,
                    title = "Rendered Page $pageNum",
                    fileName = "page_%03d.jpg".format(pageNum),
                    mimeType = "image/jpeg",
                    width = obj.optInt("w", 0),
                    height = obj.optInt("h", 0),
                    kind = GalleryItemKind.CANVAS_PAGE,
                    sourceTag = "Canvas Page",
                    dataUri = dataUri
                )
            )
        }

        // 3. High-resolution Gallery Images (with automatic CDN thumbnail -> Full-Res upscaling)
        val imgArr = root.optJSONArray("images") ?: JSONArray()
        for (i in 0 until imgArr.length()) {
            val obj = imgArr.optJSONObject(i) ?: continue
            val rawUrl = obj.optString("url")
            if (rawUrl.isBlank() || isLikelyIconOrTrackingPixel(rawUrl)) continue
            val (upscaledUrl, wasUpscaled) = upscaleImageUrl(rawUrl)
            if (!seenUrls.add("img:$upscaledUrl")) continue
            val preview = obj.optString("previewUrl").ifBlank { rawUrl }
            val fileName = ensureImageFileName(UrlParser.extractFileName(upscaledUrl), i + 1)
            galleryItems.add(
                GalleryItem(
                    id = "img_${galleryItems.size}",
                    url = upscaledUrl,
                    previewUrl = preview,
                    title = obj.optString("title").ifBlank { fileName },
                    fileName = fileName,
                    mimeType = guessMimeForExt(fileName.substringAfterLast('.', ""), "image/jpeg"),
                    width = obj.optInt("w", 0),
                    height = obj.optInt("h", 0),
                    kind = GalleryItemKind.IMAGE,
                    sourceTag = if (wasUpscaled) "Full-Res Upscaled" else obj.optString("tag").ifBlank { "Gallery" },
                    upscaledFromThumbnail = wasUpscaled
                )
            )
        }

        // 4. Deep Jsoup + JSON-LD + CSS background + Custom Extractor Models pass on HTML snapshot
        if (htmlSnapshot.isNotBlank()) {
            val extra = extractFromHtml(
                html = htmlSnapshot,
                pageUrl = pageUrl,
                customExtractors = customExtractors
            )
            for (item in extra.embeddedDocuments) {
                if (seenUrls.add("doc:${item.url}")) embeddedDocs.add(item)
            }
            for (item in extra.items) {
                if (seenUrls.add("img:${item.url}")) galleryItems.add(item)
            }
        }

        return DocumentCaptureBundle(
            pageUrl = pageUrl,
            pageTitle = pageTitle,
            items = galleryItems,
            embeddedDocuments = embeddedDocs,
            viewerPages = viewerPages,
            htmlSnapshot = htmlSnapshot,
            detectedViewerType = viewerType,
            referer = referer.ifBlank { pageUrl },
            cookieHeader = cookieHeader,
            userAgent = userAgent
        )
    }

    /**
     * Fetches a webpage directly via OkHttp and extracts its full Gallery-DL image list,
     * embedded documents, and any custom extractor model matches.
     */
    suspend fun extractFromUrl(
        client: OkHttpClient,
        url: String,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = "",
        customExtractors: List<CustomModelEntity> = emptyList()
    ): Result<DocumentCaptureBundle> = withContext(Dispatchers.IO) {
        runCatching {
            require(ArticleExtractor.isSafeHttpUrl(url)) { "Enter a valid HTTP/HTTPS page URL" }
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                .apply {
                    if (referer.isNotBlank()) header("Referer", referer)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()
            val html = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Page returned HTTP ${resp.code}")
                val bytes = resp.body?.byteStream()?.use { it.readNBytes(4 * 1024 * 1024) } ?: ByteArray(0)
                String(bytes, Charsets.UTF_8)
            }
            extractFromHtml(
                html = html,
                pageUrl = url,
                referer = referer,
                cookieHeader = cookieHeader,
                userAgent = userAgent,
                customExtractors = customExtractors
            )
        }
    }

    /**
     * Pure Jsoup + JSON-LD + CSS + Custom Extractor Model parser on HTML string.
     */
    fun extractFromHtml(
        html: String,
        pageUrl: String,
        referer: String = "",
        cookieHeader: String = "",
        userAgent: String = "",
        customExtractors: List<CustomModelEntity> = emptyList()
    ): DocumentCaptureBundle {
        val doc = Jsoup.parse(html, pageUrl)
        val title = doc.title().trim().ifBlank { pageUrl.substringAfter("://").substringBefore('/') }
        val seen = LinkedHashSet<String>()
        val items = mutableListOf<GalleryItem>()
        val docs = mutableListOf<GalleryItem>()

        fun addCandidate(rawUrl: String, tag: String, label: String = "", forceKind: GalleryItemKind? = null) {
            val clean = rawUrl.trim()
            if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
            if (isLikelyIconOrTrackingPixel(clean)) return
            val pathExt = clean.substringBefore('?').substringBefore('#')
                .substringAfterLast('/', "").substringAfterLast('.', "").lowercase(Locale.US)

            val kind = forceKind ?: when {
                pathExt in docExtensions -> GalleryItemKind.DOCUMENT
                pathExt in videoExtensions -> GalleryItemKind.VIDEO
                else -> GalleryItemKind.IMAGE
            }

            if (kind == GalleryItemKind.DOCUMENT) {
                if (!seen.add("doc:$clean")) return
                val fname = UrlParser.extractFileName(clean)
                docs.add(
                    GalleryItem(
                        id = "jsoup_doc_${docs.size}",
                        url = clean,
                        previewUrl = clean,
                        title = label.ifBlank { fname },
                        fileName = fname,
                        mimeType = guessMimeForExt(pathExt, "application/pdf"),
                        kind = GalleryItemKind.DOCUMENT,
                        sourceTag = tag
                    )
                )
            } else {
                val (upscaled, wasUpscaled) = if (kind == GalleryItemKind.IMAGE) upscaleImageUrl(clean) else clean to false
                if (!seen.add("item:$upscaled")) return
                val fname = if (kind == GalleryItemKind.IMAGE) {
                    ensureImageFileName(UrlParser.extractFileName(upscaled), items.size + 1)
                } else {
                    UrlParser.extractFileName(upscaled)
                }
                items.add(
                    GalleryItem(
                        id = "jsoup_item_${items.size}",
                        url = upscaled,
                        previewUrl = clean,
                        title = label.ifBlank { fname },
                        fileName = fname,
                        mimeType = guessMimeForExt(fname.substringAfterLast('.', ""), if (kind == GalleryItemKind.VIDEO) "video/mp4" else "image/jpeg"),
                        kind = kind,
                        sourceTag = if (wasUpscaled) "Full-Res" else tag,
                        upscaledFromThumbnail = wasUpscaled
                    )
                )
            }
        }

        // 1. JSON-LD MediaObject / ImageObject / DigitalDocument
        for (script in doc.select("script[type=application/ld+json]")) {
            val raw = script.data().trim()
            if (raw.isBlank()) continue
            Regex("""https?://[^\s"'<>\\]+""", RegexOption.IGNORE_CASE).findAll(raw).forEach { m ->
                val u = m.value.trimEnd(',', '.', ')', ']')
                val ext = u.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.US)
                when {
                    ext in docExtensions -> addCandidate(u, "JSON-LD Doc", forceKind = GalleryItemKind.DOCUMENT)
                    ext in imageExtensions -> addCandidate(u, "JSON-LD HD", forceKind = GalleryItemKind.IMAGE)
                    ext in videoExtensions -> addCandidate(u, "JSON-LD Video", forceKind = GalleryItemKind.VIDEO)
                }
            }
        }

        // 2. OpenGraph & meta tags
        for (meta in doc.select("meta[property=og:image], meta[name=twitter:image], meta[property=og:video]")) {
            val content = meta.absUrl("content").ifBlank { meta.attr("content") }
            val prop = (meta.attr("property") + meta.attr("name")).lowercase(Locale.US)
            if (content.isNotBlank()) {
                addCandidate(
                    content,
                    "OpenGraph",
                    forceKind = if (prop.contains("video")) GalleryItemKind.VIDEO else GalleryItemKind.IMAGE
                )
            }
        }

        // 3. Embedded document iframes & links
        for (el in doc.select("iframe[src], embed[src], object[data], a[href]")) {
            val attr = when (el.tagName().lowercase(Locale.US)) {
                "object" -> el.absUrl("data")
                "a" -> el.absUrl("href")
                else -> el.absUrl("src")
            }
            if (attr.isBlank()) continue
            val ext = attr.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.US)
            if (ext in docExtensions) {
                addCandidate(attr, "Document Link", el.text().take(80), GalleryItemKind.DOCUMENT)
            } else if (ext in imageExtensions && el.tagName().equals("a", true)) {
                addCandidate(attr, "Linked Full-Res", el.text().take(80), GalleryItemKind.IMAGE)
            }
        }

        // 4. High-res <img> & CSS background-image
        for (img in doc.select("img")) {
            val hiRes = listOf("data-original", "data-full", "data-hi-res", "data-zoom-image", "orig", "data-src")
                .firstNotNullOfOrNull { attr -> img.absUrl(attr).takeIf { it.isNotBlank() } }
                ?: img.absUrl("src")
            if (hiRes.isNotBlank()) {
                addCandidate(hiRes, "Gallery DOM", img.attr("alt").take(80), GalleryItemKind.IMAGE)
            }
        }
        for (el in doc.select("[style*=background]")) {
            val style = el.attr("style")
            cssUrlRegex.findAll(style).forEach { m ->
                val raw = m.groupValues[1]
                val resolved = runCatching { URI(pageUrl).resolve(raw).toString() }.getOrDefault(raw)
                addCandidate(resolved, "CSS Background", forceKind = GalleryItemKind.IMAGE)
            }
        }

        // 5. Run any user-configured Custom Site Extractor Models matching this domain!
        val host = runCatching { URI(pageUrl).host.orEmpty().lowercase(Locale.US) }.getOrDefault("")
        for (model in customExtractors.filter { it.isEnabled && it.extractorRulesJson.isNotBlank() }) {
            val rules = runCatching { json.decodeFromString<CustomExtractorRules>(model.extractorRulesJson) }.getOrNull()
                ?: continue
            val domainMatch = rules.domainPattern == "*" ||
                rules.domainPattern.isBlank() ||
                host.contains(rules.domainPattern.trim().lowercase(Locale.US))
            if (!domainMatch) continue

            val forcedKind = when (rules.categoryHint.uppercase(Locale.US)) {
                "DOCUMENT" -> GalleryItemKind.DOCUMENT
                "VIDEO" -> GalleryItemKind.VIDEO
                else -> GalleryItemKind.IMAGE
            }

            for (selector in rules.cssSelectors) {
                if (selector.isBlank()) continue
                runCatching {
                    doc.select(selector).forEach { el ->
                        for (attr in rules.attributeNames) {
                            var found = el.absUrl(attr).ifBlank { el.attr(attr) }
                            if (found.isNotBlank()) {
                                if (rules.urlReplaceRegex.isNotBlank()) {
                                    found = runCatching {
                                        found.replace(Regex(rules.urlReplaceRegex), rules.urlReplaceTarget)
                                    }.getOrDefault(found)
                                }
                                addCandidate(found, "Model: ${model.name}", el.attr("alt").ifBlank { el.text().take(60) }, forcedKind)
                            }
                        }
                    }
                }
            }

            if (rules.regexPattern.isNotBlank()) {
                runCatching {
                    Regex(rules.regexPattern, RegexOption.IGNORE_CASE).findAll(html).take(80).forEach { m ->
                        var candidate = if (m.groupValues.size > 1 && m.groupValues[1].isNotBlank()) m.groupValues[1] else m.value
                        if (rules.urlReplaceRegex.isNotBlank()) {
                            candidate = runCatching {
                                candidate.replace(Regex(rules.urlReplaceRegex), rules.urlReplaceTarget)
                            }.getOrDefault(candidate)
                        }
                        addCandidate(candidate, "Model: ${model.name}", forceKind = forcedKind)
                    }
                }
            }
        }

        return DocumentCaptureBundle(
            pageUrl = pageUrl,
            pageTitle = title,
            items = items.take(180),
            embeddedDocuments = docs.take(60),
            viewerPages = emptyList(),
            htmlSnapshot = html.take(1_500_000),
            referer = referer.ifBlank { pageUrl },
            cookieHeader = cookieHeader,
            userAgent = userAgent
        )
    }

    /**
     * Gallery-DL-style smart URL upscaler: upgrades common CDN thumbnail URLs to original full resolution.
     */
    fun upscaleImageUrl(url: String): Pair<String, Boolean> {
        var out = url
        var changed = false

        // 1. Twitter / X pbs.twimg.com -> name=orig
        if (out.contains("pbs.twimg.com/media/", ignoreCase = true)) {
            val upgraded = if (out.contains("name=", ignoreCase = true)) {
                out.replace(Regex("""name=[a-zA-Z0-9_]+""", RegexOption.IGNORE_CASE), "name=orig")
            } else if (out.contains('?')) {
                "$out&name=orig"
            } else {
                "$out?name=orig"
            }
            if (upgraded != out) {
                out = upgraded
                changed = true
            }
        }

        // 2. Wikimedia Commons /thumb/ path -> full original file
        if (out.contains("upload.wikimedia.org/", ignoreCase = true) && out.contains("/thumb/")) {
            val stripped = out.replace("/thumb/", "/").substringBeforeLast('/')
            if (stripped != out && stripped.length > 35) {
                out = stripped
                changed = true
            }
        }

        // 3. Google Photos / Blogger / lh3.googleusercontent.com =s400 or =w600-h400 -> =s0 (original)
        if (out.contains("googleusercontent.com/", ignoreCase = true) || out.contains("bp.blogspot.com/", ignoreCase = true)) {
            val upgraded = out.replace(Regex("""=[swh]\d+[^/?#]*$"""), "=s0")
            if (upgraded != out) {
                out = upgraded
                changed = true
            }
        }

        // 4. WordPress / CDN resize suffix (-300x200.jpg -> .jpg)
        val wpRegex = Regex("""-\d{2,4}x\d{2,4}(\.(?:jpg|jpeg|png|webp))$""", RegexOption.IGNORE_CASE)
        if (wpRegex.containsMatchIn(out)) {
            out = out.replace(wpRegex, "$1")
            changed = true
        }

        return out to changed
    }

    private fun isLikelyIconOrTrackingPixel(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return lower.contains("favicon") ||
            lower.contains("sprite") ||
            lower.contains("/pixel") ||
            lower.contains("1x1.") ||
            lower.contains("spacer.gif") ||
            lower.contains("blank.gif") ||
            lower.contains("doubleclick") ||
            lower.contains("google-analytics") ||
            lower.endsWith(".ico") ||
            lower.endsWith(".svg")
    }

    private fun ensureImageFileName(raw: String, index: Int): String {
        val ext = raw.substringAfterLast('.', "").lowercase(Locale.US)
        return if (ext in imageExtensions) raw else "gallery_%03d.jpg".format(index)
    }

    private fun guessMimeForExt(ext: String, fallback: String): String = when (ext.lowercase(Locale.US)) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "epub" -> "application/epub+zip"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "gif" -> "image/gif"
        "jpg", "jpeg" -> "image/jpeg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        else -> fallback
    }
}
