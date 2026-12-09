package dev.velox.downloader.engine

import dev.velox.downloader.data.model.MetalinkEntry
import dev.velox.downloader.data.model.ParsedLinkEntry
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.util.Locale

data class ParsedAria2Command(
    val url: String,
    val explicitFileName: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val cookieHeader: String = "",
    val expectedChecksum: String = "",
    val splitConnections: Int = 0
)

/**
 * Aria2c & Metalink (.meta4 / .metalink) Parser:
 * - Parses pasted `aria2c "https://..." -x 16 -s 16 -o file.zip --header="Cookie: ..." --referer=... --checksum=sha-256=...`
 * - Parses Metalink v4 (RFC 5854) and Metalink v3 XML documents with multi-mirror priority URLs and hashes
 * - Extracts full Aria2 input-file directives (`out=`, `checksum=`, `referer=`, `user-agent=`, `header=`, `split=`)
 */
object MetalinkAria2Parser {

    fun looksLikeMetalink(rawText: String, fileNameHint: String = ""): Boolean {
        val lowerName = fileNameHint.lowercase(Locale.US)
        if (lowerName.endsWith(".meta4") || lowerName.endsWith(".metalink")) return true
        val sample = rawText.trimStart().take(400).lowercase(Locale.US)
        return sample.contains("<metalink") && sample.contains("<file")
    }

    /**
     * Parses RFC 5854 Metalink v4 and Metalink v3 XML into ordered mirror download entries.
     */
    fun parseMetalinkXml(xmlContent: String): List<MetalinkEntry> {
        return runCatching {
            val doc = Jsoup.parse(xmlContent, "", Parser.xmlParser())
            val files = doc.select("file")
            val entries = mutableListOf<MetalinkEntry>()

            for (fileEl in files) {
                val name = UrlParser.sanitizeFileName(fileEl.attr("name").ifBlank { "download.bin" })
                val size = fileEl.selectFirst("size")?.text()?.trim()?.toLongOrNull() ?: -1L
                val desc = fileEl.selectFirst("description")?.text()?.trim().orEmpty()

                // Prefer SHA-256 > SHA-512 > SHA-1 > MD5
                val hashElements = fileEl.select("hash")
                val bestHash = listOf("sha-256", "sha256", "sha-512", "sha512", "sha-1", "sha1", "md5")
                    .firstNotNullOfOrNull { algo ->
                        hashElements.firstOrNull { it.attr("type").equals(algo, ignoreCase = true) }?.text()?.trim()
                    }
                    ?: hashElements.firstOrNull()?.text()?.trim().orEmpty()

                val scoredUrls = fileEl.select("url").mapNotNull { urlEl ->
                    val raw = urlEl.text().trim()
                    if (!UrlParser.isSupportedHttpUrl(raw)) return@mapNotNull null
                    val priority = urlEl.attr("priority").toIntOrNull()
                        ?: (100 - (urlEl.attr("preference").toIntOrNull() ?: 50))
                    priority to raw
                }.sortedBy { it.first }.map { it.second }.distinct()

                if (scoredUrls.isNotEmpty()) {
                    entries.add(
                        MetalinkEntry(
                            fileName = name,
                            sizeBytes = size,
                            urls = scoredUrls,
                            checksum = bestHash,
                            description = desc
                        )
                    )
                }
            }
            entries
        }.getOrDefault(emptyList())
    }

    /**
     * Parses pasted `aria2c` command lines so users can drop aria2c download commands straight into DownloaderX.
     */
    fun parseAria2Command(rawInput: String): ParsedAria2Command? {
        val trimmed = rawInput.trim()
        if (!trimmed.startsWith("aria2c ", ignoreCase = true) && !trimmed.startsWith("aria2c\t", ignoreCase = true)) {
            return null
        }
        val normalized = trimmed.replace(Regex("""\\\r?\n"""), " ")
        val tokens = tokenize(normalized)
        if (tokens.size < 2) return null

        var url = ""
        var outName = ""
        var ua = ""
        var referer = ""
        var cookie = ""
        var checksum = ""
        var split = 0

        var i = 1
        while (i < tokens.size) {
            val tok = tokens[i]
            val key = tok.substringBefore('=')
            val inlineVal = if (tok.contains('=')) tok.substringAfter('=') else null

            fun nextValue(): String {
                return if (inlineVal != null) {
                    i++
                    inlineVal
                } else {
                    val v = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                    v
                }
            }

            when (key) {
                "-o", "--out" -> outName = UrlParser.sanitizeFileName(nextValue().substringAfterLast('/'))
                "-U", "--user-agent" -> ua = nextValue()
                "--referer" -> referer = nextValue()
                "--header" -> {
                    val hdr = nextValue()
                    val colon = hdr.indexOf(':')
                    if (colon > 0) {
                        val hName = hdr.substring(0, colon).trim().lowercase(Locale.US)
                        val hVal = hdr.substring(colon + 1).trim()
                        when (hName) {
                            "user-agent" -> ua = hVal
                            "referer", "referrer" -> referer = hVal
                            "cookie" -> cookie = hVal
                        }
                    }
                }
                "--checksum" -> {
                    checksum = nextValue()
                        .replace(Regex("""^(?:sha-?256|sha-?512|sha-?1|md5)\s*[:=]\s*""", RegexOption.IGNORE_CASE), "")
                        .trim()
                }
                "-x", "--max-connection-per-server", "-s", "--split" -> {
                    split = nextValue().toIntOrNull()?.coerceIn(1, 32) ?: split
                }
                else -> {
                    if (url.isBlank() && UrlParser.isSupportedHttpUrl(tok)) {
                        url = tok
                    }
                    i++
                }
            }
        }

        if (url.isBlank()) return null
        return ParsedAria2Command(
            url = url,
            explicitFileName = outName,
            userAgent = ua,
            referer = referer,
            cookieHeader = cookie,
            expectedChecksum = checksum,
            splitConnections = split
        )
    }

    fun toBatchLinkEntries(metalinkEntries: List<MetalinkEntry>): List<ParsedLinkEntry> {
        return metalinkEntries.mapNotNull { entry ->
            val primary = entry.urls.firstOrNull() ?: return@mapNotNull null
            ParsedLinkEntry(
                url = primary,
                explicitFileName = entry.fileName,
                expectedChecksum = entry.checksum,
                mirrorUrls = entry.urls.drop(1)
            )
        }
    }

    private fun tokenize(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (quote != null) {
                if (ch == quote) quote = null
                else if (ch == '\\' && quote == '"' && i + 1 < input.length) {
                    cur.append(input[i + 1])
                    i++
                } else cur.append(ch)
            } else {
                when {
                    ch == '\'' || ch == '"' -> quote = ch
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
