package dev.velox.downloader.engine

import dev.velox.downloader.data.model.ArticleBlock
import dev.velox.downloader.data.model.ArticlePdfTheme
import dev.velox.downloader.data.model.ExtractedArticle
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.TextNode
import java.net.URI
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Specialized Readability-grade HTML Article Isolation Engine:
 * - Strips site chrome, navigation bars, sidebars, cookie banners, ad slots, share widgets,
 *   comments, scripts, iframes, and recommended-post grids.
 * - Extracts structured metadata (OpenGraph, JSON-LD, Twitter Cards, <time>, byline, hero image).
 * - Scores DOM candidates by semantic weight, prose density, punctuation richness, and link-density
 *   penalties to isolate strictly the main article container.
 * - Converts the isolated subtree into clean semantic blocks (Headings, Paragraphs, BlockQuotes,
 *   Lists, CodeBlocks, Tables, Figures/Images, Dividers) for high-craft PDF / Reader HTML / Markdown / Text export.
 */
object ArticleExtractor {

    private val negativePattern = Regex(
        """(?i)(^|[\s_-])(combx|comment|community|disqus|extra|foot|footer|header|menu|nav|navbar|sidebar|side-bar|sponsor|ad-box|ad-slot|advert|adverts|adsense|banner|cookie|consent|gdpr|newsletter|subscribe|signup|sign-up|popup|modal|overlay|share|social|related|recommend|trending|popular|promo|outbrain|taboola|breadcrumb|pagination|pager|toolbar|widget|author-box|bio-box|tags|tag-list|meta-links|skip-link|sr-only|visually-hidden|mw-editsection|mw-jump-link|navbox|reflist|catlinks|toc|table-of-contents)($|[\s_-])"""
    )

    private val positivePattern = Regex(
        """(?i)(^|[\s_-])(article|body|content|entry|main|page|post|story|text|blog|markdown-body|mw-parser-output|prose|rich-text|post-content|entry-content|article-body|article-content|story-body|reader)($|[\s_-])"""
    )

    private val noiseSelectors = listOf(
        "script", "style", "noscript", "iframe", "frame", "frameset", "object", "embed", "applet",
        "svg", "canvas", "form", "button", "input", "select", "textarea", "dialog", "template",
        "nav", "footer", "aside",
        "[role=navigation]", "[role=banner]", "[role=complementary]", "[role=contentinfo]",
        "[role=search]", "[role=dialog]", "[aria-hidden=true]", "[hidden]",
        ".mw-editsection", ".navbox", ".vertical-navbox", ".sistersitebox", ".catlinks",
        ".noprint", ".reference", ".mw-jump-link", ".printfooter",
        ".share-buttons", ".social-share", ".newsletter-signup", ".cookie-banner", ".related-posts"
    )

    private val priorityContainerSelectors = listOf(
        "[itemprop=articleBody]",
        ".mw-parser-output",
        ".markdown-body",
        "article .entry-content",
        "article .post-content",
        "article .article-body",
        "article .story-body",
        ".article-body",
        ".article-content",
        ".post-content",
        ".entry-content",
        ".story-body",
        "article",
        "main"
    )

    fun extract(rawHtml: String, sourceUrl: String): ExtractedArticle {
        val baseUrl = if (isSafeHttpUrl(sourceUrl)) sourceUrl else ""
        val doc = Jsoup.parse(rawHtml, baseUrl)

        val jsonLdMeta = extractJsonLdMetadata(doc)
        val siteName = extractSiteName(doc, jsonLdMeta, baseUrl)
        val title = extractTitle(doc, jsonLdMeta, siteName)
        val byline = extractByline(doc, jsonLdMeta)
        val publishedDate = extractPublishedDate(doc, jsonLdMeta)
        val leadImageUrl = extractLeadImage(doc, jsonLdMeta)

        // Work on a cloned body so metadata stays intact
        val workingBody = doc.body().clone()
        preCleanDom(workingBody)

        val rootCandidate = selectBestArticleContainer(workingBody)
        postCleanCandidate(rootCandidate, title)

        val blocks = mutableListOf<ArticleBlock>()
        val seenImages = LinkedHashSet<String>()
        if (leadImageUrl.isNotBlank()) {
            seenImages.add(normalizeUrlForDedup(leadImageUrl))
        }

        extractBlocks(rootCandidate, blocks, seenImages)

        // Fallback: if strict isolation yielded too little prose, collect all meaningful paragraphs from body
        val proseWordCount = countWords(blocks)
        if (proseWordCount < 35) {
            val fallbackBlocks = mutableListOf<ArticleBlock>()
            val fallbackSeen = LinkedHashSet<String>()
            workingBody.select("h1, h2, h3, p, blockquote, pre, li").forEach { el ->
                val text = cleanText(el.text())
                if (text.length >= 25 && computeLinkDensity(el) < 0.65) {
                    when (el.tagName().lowercase()) {
                        "h1", "h2", "h3" -> {
                            if (!isSameTitle(text, title) && fallbackSeen.add(text)) {
                                fallbackBlocks.add(ArticleBlock.Heading(2, text))
                            }
                        }
                        "blockquote" -> if (fallbackSeen.add(text)) fallbackBlocks.add(ArticleBlock.BlockQuote(text))
                        "pre" -> {
                            val code = el.wholeText().trim()
                            if (code.isNotEmpty() && fallbackSeen.add(code)) fallbackBlocks.add(ArticleBlock.CodeBlock(code))
                        }
                        "li" -> if (fallbackSeen.add(text)) fallbackBlocks.add(ArticleBlock.ListItem("•", text))
                        else -> if (fallbackSeen.add(text)) fallbackBlocks.add(ArticleBlock.Paragraph(text))
                    }
                }
            }
            if (countWords(fallbackBlocks) > proseWordCount) {
                blocks.clear()
                blocks.addAll(fallbackBlocks)
            }
        }

        val finalWords = countWords(blocks)
        val readMinutes = max(1, (finalWords / 210.0).roundToInt())
        val imageCount = blocks.count { it is ArticleBlock.ImageBlock } + if (leadImageUrl.isNotBlank()) 1 else 0
        val excerpt = blocks
            .filterIsInstance<ArticleBlock.Paragraph>()
            .firstOrNull { it.text.length >= 40 }
            ?.text
            ?.take(260)
            ?: blocks.firstOrNull()?.let { blockToPlainText(it) }?.take(260).orEmpty()

        return ExtractedArticle(
            title = title.ifBlank { UrlParser.extractFileName(baseUrl.ifBlank { "https://local/article" }, null, "text/html").substringBeforeLast('.') },
            byline = byline,
            siteName = siteName,
            publishedDate = publishedDate,
            sourceUrl = baseUrl,
            leadImageUrl = leadImageUrl,
            excerpt = excerpt,
            blocks = blocks,
            wordCount = finalWords,
            estimatedReadMinutes = readMinutes,
            imageCount = imageCount
        )
    }

    /**
     * Builds a clean, self-contained, XSS-safe Reader HTML document containing strictly the isolated article.
     */
    private data class ReaderHtmlPalette(
        val bgHex: String,
        val fgHex: String,
        val mutedHex: String,
        val cardBg: String,
        val borderHex: String,
        val accentHex: String
    )

    fun toCleanReaderHtml(article: ExtractedArticle, theme: ArticlePdfTheme, includeImages: Boolean): String {
        val (bgHex, fgHex, mutedHex, cardBg, borderHex, accentHex) = when (theme) {
            ArticlePdfTheme.CLEAN_LIGHT -> ReaderHtmlPalette("#FFFFFF", "#14181F", "#5A6577", "#F4F6F9", "#E2E8F0", "#0284C7")
            ArticlePdfTheme.WARM_SEPIA -> ReaderHtmlPalette("#F7F1E3", "#2A2118", "#6E5D4B", "#EFE6D2", "#DDD0B8", "#9A5B13")
            ArticlePdfTheme.AMOLED_DARK -> ReaderHtmlPalette("#000000", "#F3F6FA", "#94A0B2", "#0D1117", "#1E2634", "#00D8FF")
        }

        val sb = StringBuilder(8192)
        sb.appendLine("<!DOCTYPE html>")
        sb.appendLine("<html lang=\"en\">")
        sb.appendLine("<head>")
        sb.appendLine("<meta charset=\"UTF-8\">")
        sb.appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
        sb.appendLine("<title>${esc(article.title)}</title>")
        sb.appendLine("<style>")
        sb.appendLine("body{margin:0;padding:28px 18px 56px;background:$bgHex;color:$fgHex;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;line-height:1.72;}")
        sb.appendLine("main{max-width:740px;margin:0 auto;}")
        sb.appendLine(".meta{color:$mutedHex;font-size:14px;margin-bottom:20px;border-bottom:1px solid $borderHex;padding-bottom:14px;}")
        sb.appendLine("h1{font-size:30px;line-height:1.25;margin:0 0 12px;letter-spacing:-0.02em;}")
        sb.appendLine("h2{font-size:22px;margin:28px 0 10px;line-height:1.3;}")
        sb.appendLine("h3{font-size:18px;margin:22px 0 8px;line-height:1.35;}")
        sb.appendLine("p{margin:0 0 16px;font-size:17px;}")
        sb.appendLine("blockquote{margin:18px 0;padding:12px 18px;border-left:4px solid $accentHex;background:$cardBg;border-radius:0 10px 10px 0;font-style:italic;}")
        sb.appendLine("pre{background:$cardBg;border:1px solid $borderHex;border-radius:10px;padding:14px;overflow-x:auto;font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:13.5px;line-height:1.5;}")
        sb.appendLine("figure{margin:20px 0;text-align:center;}")
        sb.appendLine("figure img{max-width:100%;height:auto;border-radius:12px;}")
        sb.appendLine("figcaption{font-size:13px;color:$mutedHex;margin-top:6px;}")
        sb.appendLine("ul{padding-left:22px;margin:0 0 16px;} li{margin-bottom:8px;font-size:16.5px;}")
        sb.appendLine("table{width:100%;border-collapse:collapse;margin:18px 0;font-size:14.5px;}")
        sb.appendLine("th,td{border:1px solid $borderHex;padding:8px 10px;text-align:left;}")
        sb.appendLine("th{background:$cardBg;}")
        sb.appendLine("hr{border:none;border-top:1px solid $borderHex;margin:24px 0;}")
        sb.appendLine("footer{margin-top:36px;padding-top:14px;border-top:1px solid $borderHex;color:$mutedHex;font-size:13px;word-break:break-all;}")
        sb.appendLine("</style>")
        sb.appendLine("</head>")
        sb.appendLine("<body><main>")
        sb.appendLine("<h1>${esc(article.title)}</h1>")

        val metaParts = listOfNotNull(
            article.siteName.takeIf { it.isNotBlank() },
            article.byline.takeIf { it.isNotBlank() },
            article.publishedDate.takeIf { it.isNotBlank() },
            "${article.wordCount} words • ${article.estimatedReadMinutes} min read"
        )
        sb.appendLine("<div class=\"meta\">${esc(metaParts.joinToString("  •  "))}</div>")

        if (includeImages && isSafeHttpUrl(article.leadImageUrl)) {
            sb.appendLine("<figure><img src=\"${esc(article.leadImageUrl)}\" alt=\"${esc(article.title)}\"></figure>")
        }

        var inList = false
        for (block in article.blocks) {
            if (block !is ArticleBlock.ListItem && inList) {
                sb.appendLine("</ul>")
                inList = false
            }
            when (block) {
                is ArticleBlock.Heading -> {
                    val tag = "h${block.level.coerceIn(2, 4)}"
                    sb.appendLine("<$tag>${esc(block.text)}</$tag>")
                }
                is ArticleBlock.Paragraph -> sb.appendLine("<p>${esc(block.text)}</p>")
                is ArticleBlock.BlockQuote -> sb.appendLine("<blockquote>${esc(block.text)}</blockquote>")
                is ArticleBlock.ListItem -> {
                    if (!inList) {
                        sb.appendLine("<ul>")
                        inList = true
                    }
                    sb.appendLine("<li>${esc(block.text)}</li>")
                }
                is ArticleBlock.CodeBlock -> sb.appendLine("<pre><code>${esc(block.text)}</code></pre>")
                is ArticleBlock.TableBlock -> {
                    sb.appendLine("<table>")
                    block.rows.forEachIndexed { rIdx, row ->
                        sb.append("<tr>")
                        val cellTag = if (rIdx == 0) "th" else "td"
                        row.forEach { cell -> sb.append("<$cellTag>${esc(cell)}</$cellTag>") }
                        sb.appendLine("</tr>")
                    }
                    sb.appendLine("</table>")
                }
                is ArticleBlock.ImageBlock -> {
                    if (includeImages && isSafeHttpUrl(block.url)) {
                        sb.append("<figure><img src=\"${esc(block.url)}\" alt=\"${esc(block.caption)}\">")
                        if (block.caption.isNotBlank()) {
                            sb.append("<figcaption>${esc(block.caption)}</figcaption>")
                        }
                        sb.appendLine("</figure>")
                    }
                }
                ArticleBlock.Divider -> sb.appendLine("<hr>")
            }
        }
        if (inList) sb.appendLine("</ul>")

        if (article.sourceUrl.isNotBlank()) {
            sb.appendLine("<footer>Source: ${esc(article.sourceUrl)}</footer>")
        }
        sb.appendLine("</main></body></html>")
        return sb.toString()
    }

    fun toMarkdown(article: ExtractedArticle, includeImages: Boolean): String {
        val sb = StringBuilder(4096)
        sb.appendLine("# ${article.title}")
        sb.appendLine()
        val meta = listOfNotNull(
            article.siteName.takeIf { it.isNotBlank() },
            article.byline.takeIf { it.isNotBlank() },
            article.publishedDate.takeIf { it.isNotBlank() },
            "${article.estimatedReadMinutes} min read"
        )
        if (meta.isNotEmpty()) {
            sb.appendLine("*${meta.joinToString(" • ")}*")
            sb.appendLine()
        }
        if (includeImages && isSafeHttpUrl(article.leadImageUrl)) {
            sb.appendLine("![${article.title}](${article.leadImageUrl})")
            sb.appendLine()
        }
        for (block in article.blocks) {
            when (block) {
                is ArticleBlock.Heading -> {
                    val hashes = "#".repeat(block.level.coerceIn(2, 4))
                    sb.appendLine("$hashes ${block.text}")
                    sb.appendLine()
                }
                is ArticleBlock.Paragraph -> {
                    sb.appendLine(block.text)
                    sb.appendLine()
                }
                is ArticleBlock.BlockQuote -> {
                    sb.appendLine("> ${block.text.replace("\n", "\n> ")}")
                    sb.appendLine()
                }
                is ArticleBlock.ListItem -> {
                    val prefix = if (block.bullet == "•") "-" else block.bullet
                    sb.appendLine("$prefix ${block.text}")
                }
                is ArticleBlock.CodeBlock -> {
                    sb.appendLine("```")
                    sb.appendLine(block.text)
                    sb.appendLine("```")
                    sb.appendLine()
                }
                is ArticleBlock.TableBlock -> {
                    block.rows.forEachIndexed { idx, row ->
                        sb.appendLine("| " + row.joinToString(" | ") { it.replace("|", "\\|") } + " |")
                        if (idx == 0) {
                            sb.appendLine("| " + row.joinToString(" | ") { "---" } + " |")
                        }
                    }
                    sb.appendLine()
                }
                is ArticleBlock.ImageBlock -> {
                    if (includeImages && isSafeHttpUrl(block.url)) {
                        sb.appendLine("![${block.caption}](${block.url})")
                        if (block.caption.isNotBlank()) sb.appendLine("*${block.caption}*")
                        sb.appendLine()
                    }
                }
                ArticleBlock.Divider -> {
                    sb.appendLine("---")
                    sb.appendLine()
                }
            }
        }
        if (article.sourceUrl.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("---")
            sb.appendLine("Source: ${article.sourceUrl}")
        }
        return sb.toString()
    }

    fun toPlainText(article: ExtractedArticle): String {
        val sb = StringBuilder(4096)
        sb.appendLine(article.title.uppercase())
        sb.appendLine("=".repeat(article.title.length.coerceIn(12, 64)))
        val meta = listOfNotNull(
            article.siteName.takeIf { it.isNotBlank() },
            article.byline.takeIf { it.isNotBlank() },
            article.publishedDate.takeIf { it.isNotBlank() }
        )
        if (meta.isNotEmpty()) sb.appendLine(meta.joinToString(" • "))
        sb.appendLine()
        for (block in article.blocks) {
            val txt = blockToPlainText(block)
            if (txt.isNotBlank()) {
                sb.appendLine(txt)
                sb.appendLine()
            }
        }
        if (article.sourceUrl.isNotBlank()) {
            sb.appendLine("Source: ${article.sourceUrl}")
        }
        return sb.toString()
    }

    private fun preCleanDom(root: Element) {
        for (selector in noiseSelectors) {
            runCatching { root.select(selector).remove() }
        }

        // Remove inline hidden elements & clear noise class/id blocks
        val toRemove = mutableListOf<Element>()
        for (el in root.allElements) {
            if (el === root) continue
            val style = el.attr("style").lowercase().replace(" ", "")
            if (style.contains("display:none") || style.contains("visibility:hidden")) {
                toRemove.add(el)
                continue
            }
            val classAndId = "${el.className()} ${el.id()}"
            if (classAndId.isNotBlank() && negativePattern.containsMatchIn(classAndId) && !positivePattern.containsMatchIn(classAndId)) {
                // Keep if it contains substantial article prose (>= 3 long paragraphs)
                val longParas = el.select("p").count { it.text().length >= 80 }
                if (longParas < 3) {
                    toRemove.add(el)
                }
            }
        }
        toRemove.forEach { runCatching { it.remove() } }
    }

    private fun selectBestArticleContainer(body: Element): Element {
        // Step 1: Check high-confidence semantic article containers first
        var bestPriority: Element? = null
        var bestPriorityScore = 0.0
        for (selector in priorityContainerSelectors) {
            for (candidate in body.select(selector)) {
                val proseLen = candidate.select("p, li, blockquote, pre").sumOf { it.text().length }
                if (proseLen < 220) continue
                val linkDensity = computeLinkDensity(candidate)
                if (linkDensity > 0.55) continue
                val score = proseLen * (1.0 - linkDensity * 0.8) + when (selector) {
                    "[itemprop=articleBody]", ".mw-parser-output", ".markdown-body" -> 600.0
                    "article", "main" -> 250.0
                    else -> 400.0
                }
                if (score > bestPriorityScore) {
                    bestPriorityScore = score
                    bestPriority = candidate
                }
            }
        }
        if (bestPriority != null && bestPriorityScore >= 450.0) {
            return bestPriority
        }

        // Step 2: Mozilla Readability-style paragraph-ancestor scoring across all containers
        val scores = LinkedHashMap<Element, Double>()
        val paragraphs = body.select("p, pre, td")
        for (p in paragraphs) {
            val text = cleanText(p.text())
            if (text.length < 30) continue
            val parent = p.parent() ?: continue
            val grandParent = parent.parent()

            val commas = text.count { it == ',' || it == '，' || it == ';' }
            val contentScore = 1.0 + commas + (text.length / 80.0).coerceAtMost(5.0)

            addCandidateScore(scores, parent, contentScore)
            if (grandParent != null && grandParent !== body) {
                addCandidateScore(scores, grandParent, contentScore * 0.55)
            }
        }

        var topCandidate: Element = body
        var topScore = 0.0
        for ((el, rawScore) in scores) {
            val linkDensity = computeLinkDensity(el)
            val finalScore = rawScore * (1.0 - linkDensity.coerceAtMost(0.85))
            if (finalScore > topScore) {
                topScore = finalScore
                topCandidate = el
            }
        }
        return bestPriority?.takeIf { bestPriorityScore > topScore * 12 } ?: topCandidate
    }

    private fun addCandidateScore(scores: MutableMap<Element, Double>, el: Element, delta: Double) {
        if (!scores.containsKey(el)) {
            val base = when (el.tagName().lowercase()) {
                "article" -> 35.0
                "main" -> 25.0
                "section" -> 12.0
                "div" -> 6.0
                else -> 0.0
            }
            val idClass = "${el.className()} ${el.id()}"
            val weight = when {
                positivePattern.containsMatchIn(idClass) -> 24.0
                negativePattern.containsMatchIn(idClass) -> -25.0
                else -> 0.0
            }
            scores[el] = base + weight
        }
        scores[el] = (scores[el] ?: 0.0) + delta
    }

    private fun postCleanCandidate(root: Element, articleTitle: String) {
        // Remove nested headers/footers/link-heavy nav blocks inside the article container
        val toRemove = mutableListOf<Element>()
        for (el in root.select("header, div, section, ul, ol")) {
            if (el === root) continue
            val textLen = el.text().length
            val linkDensity = computeLinkDensity(el)
            if (el.tagName().equals("header", ignoreCase = true) && textLen < 160) {
                toRemove.add(el)
            } else if ((el.tagName() == "ul" || el.tagName() == "ol") && linkDensity > 0.78 && el.select("li").size >= 3) {
                toRemove.add(el)
            } else if (textLen in 1..220 && linkDensity > 0.85 && el.select("img").isEmpty()) {
                toRemove.add(el)
            }
        }
        toRemove.forEach { runCatching { it.remove() } }

        // Remove duplicate top H1 if it matches the extracted title
        val firstH1 = root.selectFirst("h1")
        if (firstH1 != null && isSameTitle(cleanText(firstH1.text()), articleTitle)) {
            firstH1.remove()
        }
    }

    private fun extractBlocks(container: Element, out: MutableList<ArticleBlock>, seenImages: MutableSet<String>) {
        for (child in container.childNodes()) {
            if (child is TextNode) {
                val txt = cleanText(child.wholeText)
                if (txt.length >= 45) {
                    out.add(ArticleBlock.Paragraph(txt))
                }
                continue
            }
            if (child !is Element) continue

            when (val tag = child.tagName().lowercase()) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    val txt = cleanText(child.text())
                    if (txt.length in 2..220) {
                        val level = tag.drop(1).toIntOrNull()?.coerceIn(1, 4) ?: 2
                        out.add(ArticleBlock.Heading(level, txt))
                    }
                }
                "p" -> {
                    // Emit any significant image inside the paragraph first
                    child.select("img").forEach { img ->
                        extractImageBlock(img, "", seenImages)?.let { out.add(it) }
                    }
                    val txt = cleanText(child.text())
                    if (txt.length >= 2 && !(txt.length < 35 && computeLinkDensity(child) > 0.85)) {
                        out.add(ArticleBlock.Paragraph(txt))
                    }
                }
                "blockquote" -> {
                    val txt = cleanText(child.text())
                    if (txt.length >= 4) {
                        out.add(ArticleBlock.BlockQuote(txt))
                    }
                }
                "pre" -> {
                    val code = child.wholeText().trimEnd().trimStart('\n', '\r')
                    if (code.isNotBlank()) {
                        out.add(ArticleBlock.CodeBlock(code.take(4000)))
                    }
                }
                "ul", "ol" -> {
                    val ordered = tag == "ol"
                    var idx = 1
                    for (li in child.children().filter { it.tagName().equals("li", ignoreCase = true) }) {
                        val txt = cleanText(li.text())
                        if (txt.isNotBlank()) {
                            val bullet = if (ordered) "${idx++}." else "•"
                            out.add(ArticleBlock.ListItem(bullet, txt))
                        }
                    }
                }
                "figure", "picture" -> {
                    val img = child.selectFirst("img")
                    val caption = cleanText(child.selectFirst("figcaption")?.text().orEmpty())
                    if (img != null) {
                        extractImageBlock(img, caption, seenImages)?.let { out.add(it) }
                    }
                }
                "img" -> {
                    extractImageBlock(child, "", seenImages)?.let { out.add(it) }
                }
                "table" -> {
                    val rows = extractTableRows(child)
                    if (rows.isNotEmpty()) {
                        out.add(ArticleBlock.TableBlock(rows))
                    }
                }
                "hr" -> {
                    if (out.isNotEmpty() && out.last() != ArticleBlock.Divider) {
                        out.add(ArticleBlock.Divider)
                    }
                }
                else -> {
                    // Recurse into wrapper divs/sections/spans/etc.
                    extractBlocks(child, out, seenImages)
                }
            }
        }
    }

    private fun extractImageBlock(img: Element, explicitCaption: String, seenImages: MutableSet<String>): ArticleBlock.ImageBlock? {
        // Ignore tiny icons, tracking pixels, and avatars
        val wAttr = img.attr("width").filter { it.isDigit() }.toIntOrNull()
        val hAttr = img.attr("height").filter { it.isDigit() }.toIntOrNull()
        if ((wAttr != null && wAttr in 1..72) || (hAttr != null && hAttr in 1..72)) return null

        val rawSrc = pickBestImageUrl(img) ?: return null
        if (!isSafeHttpUrl(rawSrc)) return null
        val lower = rawSrc.lowercase()
        if (lower.endsWith(".svg") || lower.contains("gravatar.com/avatar") || lower.contains("pixel") || lower.contains("spacer.gif")) {
            return null
        }

        val dedupKey = normalizeUrlForDedup(rawSrc)
        if (!seenImages.add(dedupKey)) return null

        val caption = explicitCaption.ifBlank { cleanText(img.attr("alt")) }.take(180)
        return ArticleBlock.ImageBlock(url = rawSrc, caption = caption)
    }

    private fun pickBestImageUrl(img: Element): String? {
        val candidates = listOf(
            img.absUrl("data-src"),
            img.absUrl("data-original"),
            img.absUrl("data-lazy-src"),
            parseLargestFromSrcset(img, "data-srcset"),
            parseLargestFromSrcset(img, "srcset"),
            img.absUrl("src")
        )
        return candidates.firstOrNull { isSafeHttpUrl(it) }
    }

    private fun parseLargestFromSrcset(img: Element, attrName: String): String {
        val raw = img.attr(attrName).trim()
        if (raw.isEmpty()) return ""
        var bestUrl = ""
        var bestWidth = -1
        for (part in raw.split(',')) {
            val tokens = part.trim().split(Regex("""\s+"""))
            if (tokens.isEmpty()) continue
            val urlPart = tokens[0]
            val descriptor = tokens.getOrNull(1).orEmpty().lowercase()
            val width = descriptor.removeSuffix("w").removeSuffix("x").toFloatOrNull()?.toInt() ?: 0
            if (width >= bestWidth) {
                bestWidth = width
                bestUrl = resolveAgainstBase(img.baseUri(), urlPart)
            }
        }
        return bestUrl
    }

    private fun resolveAgainstBase(baseUri: String, candidate: String): String {
        if (candidate.startsWith("http://", true) || candidate.startsWith("https://", true)) return candidate
        if (candidate.startsWith("//")) return "https:$candidate"
        if (baseUri.isBlank()) return ""
        return runCatching { URI(baseUri).resolve(candidate).toString() }.getOrDefault("")
    }

    private fun extractTableRows(table: Element): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        for (tr in table.select("tr").take(25)) {
            val cells = tr.children()
                .filter { it.tagName().equals("th", true) || it.tagName().equals("td", true) }
                .take(6)
                .map { cleanText(it.text()).take(140) }
            if (cells.any { it.isNotBlank() }) {
                rows.add(cells)
            }
        }
        return if (rows.size >= 2) rows else emptyList()
    }

    private fun extractJsonLdMetadata(doc: Document): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (script in doc.select("script[type=application/ld+json]")) {
            val raw = script.data().trim()
            if (raw.isBlank()) continue
            runCatching {
                val root = if (raw.startsWith("[")) JSONArray(raw).optJSONObject(0) else JSONObject(raw)
                val target = findArticleJsonObject(root) ?: root ?: return@runCatching
                target.optString("headline").takeIf { it.isNotBlank() }?.let { result.putIfAbsent("title", it) }
                target.optString("datePublished").takeIf { it.isNotBlank() }?.let { result.putIfAbsent("date", it) }
                when (val author = target.opt("author")) {
                    is JSONObject -> author.optString("name").takeIf { it.isNotBlank() }?.let { result.putIfAbsent("author", it) }
                    is JSONArray -> (author.opt(0) as? JSONObject)?.optString("name")?.takeIf { it.isNotBlank() }?.let { result.putIfAbsent("author", it) }
                    is String -> if (author.isNotBlank()) result.putIfAbsent("author", author)
                }
                when (val pub = target.opt("publisher")) {
                    is JSONObject -> pub.optString("name").takeIf { it.isNotBlank() }?.let { result.putIfAbsent("site", it) }
                }
                when (val img = target.opt("image")) {
                    is String -> if (isSafeHttpUrl(img)) result.putIfAbsent("image", img)
                    is JSONObject -> img.optString("url").takeIf { isSafeHttpUrl(it) }?.let { result.putIfAbsent("image", it) }
                    is JSONArray -> {
                        val first = img.opt(0)
                        val url = when (first) {
                            is String -> first
                            is JSONObject -> first.optString("url")
                            else -> ""
                        }
                        if (isSafeHttpUrl(url)) result.putIfAbsent("image", url)
                    }
                }
            }
        }
        return result
    }

    private fun findArticleJsonObject(obj: JSONObject?): JSONObject? {
        if (obj == null) return null
        val type = obj.optString("@type").lowercase()
        if (type.contains("article") || type.contains("blogposting") || type.contains("newsarticle")) return obj
        val graph = obj.optJSONArray("@graph") ?: return null
        for (i in 0 until graph.length()) {
            val item = graph.optJSONObject(i) ?: continue
            val t = item.optString("@type").lowercase()
            if (t.contains("article") || t.contains("blogposting") || t.contains("newsarticle")) return item
        }
        return null
    }

    private fun extractSiteName(doc: Document, jsonLd: Map<String, String>, sourceUrl: String): String {
        val raw = doc.selectFirst("meta[property=og:site_name]")?.attr("content")
            ?: jsonLd["site"]
            ?: doc.selectFirst("meta[name=application-name]")?.attr("content")
            ?: runCatching { URI(sourceUrl).host?.removePrefix("www.") }.getOrNull()
            ?: ""
        return cleanText(raw).take(60)
    }

    private fun extractTitle(doc: Document, jsonLd: Map<String, String>, siteName: String): String {
        val candidates = listOf(
            doc.selectFirst("meta[property=og:title]")?.attr("content"),
            doc.selectFirst("meta[name=twitter:title]")?.attr("content"),
            jsonLd["title"],
            doc.selectFirst("article h1")?.text(),
            doc.selectFirst("h1")?.text(),
            doc.title()
        )
        var picked = candidates.mapNotNull { it?.let(::cleanText) }.firstOrNull { it.length >= 3 }.orEmpty()
        if (siteName.isNotBlank() && picked.length > siteName.length + 6) {
            for (sep in listOf(" | ", " - ", " — ", " – ", " :: ")) {
                if (picked.endsWith("$sep$siteName", ignoreCase = true)) {
                    picked = picked.dropLast(sep.length + siteName.length).trim()
                }
            }
        }
        return picked.take(180)
    }

    private fun extractByline(doc: Document, jsonLd: Map<String, String>): String {
        val candidates = listOf(
            jsonLd["author"],
            doc.selectFirst("meta[name=author]")?.attr("content"),
            doc.selectFirst("meta[property=article:author]")?.attr("content"),
            doc.selectFirst("[rel=author]")?.text(),
            doc.selectFirst("[itemprop=author] [itemprop=name]")?.text(),
            doc.selectFirst("[itemprop=author]")?.text(),
            doc.selectFirst(".byline, .author-name, .post-author")?.text()
        )
        val raw = candidates
            .mapNotNull { it?.let(::cleanText) }
            .firstOrNull { it.length in 2..90 && !it.startsWith("http", ignoreCase = true) }
            .orEmpty()
        return raw.removePrefix("By ").removePrefix("by ").trim()
    }

    private fun extractPublishedDate(doc: Document, jsonLd: Map<String, String>): String {
        val raw = jsonLd["date"]
            ?: doc.selectFirst("meta[property=article:published_time]")?.attr("content")
            ?: doc.selectFirst("meta[name=publishdate], meta[name=pubdate], meta[name=date]")?.attr("content")
            ?: doc.selectFirst("time[datetime]")?.attr("datetime")
            ?: doc.selectFirst("time")?.text()
            ?: ""
        val clean = cleanText(raw)
        if (clean.length >= 10 && Regex("""^\d{4}-\d{2}-\d{2}""").containsMatchIn(clean)) {
            return clean.substring(0, 10)
        }
        return clean.take(40)
    }

    private fun extractLeadImage(doc: Document, jsonLd: Map<String, String>): String {
        val candidates = listOf(
            doc.selectFirst("meta[property=og:image]")?.absUrl("content"),
            doc.selectFirst("meta[name=twitter:image]")?.absUrl("content"),
            jsonLd["image"]
        )
        return candidates.firstOrNull { !it.isNullOrBlank() && isSafeHttpUrl(it) }.orEmpty()
    }

    private fun computeLinkDensity(el: Element): Double {
        val totalLen = el.text().length
        if (totalLen == 0) return 0.0
        val linkLen = el.select("a").sumOf { it.text().length }
        return (linkLen.toDouble() / totalLen.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun countWords(blocks: List<ArticleBlock>): Int {
        var words = 0
        for (block in blocks) {
            val txt = blockToPlainText(block)
            if (txt.isNotBlank()) {
                words += txt.split(Regex("""\s+""")).count { it.isNotEmpty() }
            }
        }
        return words
    }

    private fun blockToPlainText(block: ArticleBlock): String = when (block) {
        is ArticleBlock.Heading -> block.text
        is ArticleBlock.Paragraph -> block.text
        is ArticleBlock.BlockQuote -> "\"${block.text}\""
        is ArticleBlock.ListItem -> "${block.bullet} ${block.text}"
        is ArticleBlock.CodeBlock -> block.text
        is ArticleBlock.TableBlock -> block.rows.joinToString("\n") { it.joinToString(" | ") }
        is ArticleBlock.ImageBlock -> block.caption
        ArticleBlock.Divider -> ""
    }

    private fun isSameTitle(a: String, b: String): Boolean {
        val na = a.lowercase().replace(Regex("""[^a-z0-9]"""), "")
        val nb = b.lowercase().replace(Regex("""[^a-z0-9]"""), "")
        return na.isNotEmpty() && (na == nb || (na.length > 14 && (na.contains(nb) || nb.contains(na))))
    }

    private fun normalizeUrlForDedup(url: String): String =
        url.substringBefore('#').substringBefore('?').lowercase()

    private fun cleanText(input: String): String =
        input.replace('\u00A0', ' ').replace(Regex("""\s+"""), " ").trim()

    private fun esc(text: String): String = Entities.escape(text)

    fun isSafeHttpUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }
}
