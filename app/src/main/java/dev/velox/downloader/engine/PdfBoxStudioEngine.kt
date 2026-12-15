package dev.velox.downloader.engine

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Base64
import android.webkit.WebView
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import dev.velox.downloader.data.model.GalleryItem
import dev.velox.downloader.data.model.PdfCompileOptions
import dev.velox.downloader.data.model.PdfImageQuality
import dev.velox.downloader.data.model.PdfInspectionInfo
import dev.velox.downloader.data.model.PdfPageSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Apache PDFBox + Android PrintDocumentAdapter Studio Engine:
 * - Compiles selected high-resolution gallery images or captured document viewer pages into
 *   publication-grade multi-page PDFs via Apache PDFBox-Android (Lossless PNG or Ultra-High JPEG)
 * - Inspects local PDFs (page count, metadata, text extraction preview) via PDFBox
 * - Bridges Android's PrintManager + WebView.createPrintDocumentAdapter for exact vector PDF
 *   printing of rendered web pages and document viewers (Word/Office/PDF/Docs views)
 * - Provides a safe DOM & same-origin Canvas/Image viewer scanner (strictly respects DRM & CORS)
 */
class PdfBoxStudioEngine(
    private val httpClient: OkHttpClient
) {
    private val fetchClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Compiles a list of GalleryItems (HTTP/HTTPS URLs or captured same-origin Canvas data: URIs)
     * into a crisp multi-page PDF using Apache PDFBox.
     */
    suspend fun compileItemsToPdf(
        items: List<GalleryItem>,
        options: PdfCompileOptions,
        outputFile: File,
        userAgent: String,
        referer: String = "",
        cookieHeader: String = "",
        onPageProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): Long = withContext(Dispatchers.IO) {
        require(items.isNotEmpty()) { "Select at least one image or page to build a PDF" }
        outputFile.parentFile?.mkdirs()

        val tempDir = File(outputFile.parentFile, ".pdfbox_stage_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            // Download/decode images in parallel with bounded concurrency (max 6) so large multi-page docs build fast
            val gate = Semaphore(6)
            val stagedFiles: List<File?> = coroutineScope {
                items.mapIndexed { idx, item ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val staged = File(tempDir, "page_%04d.bin".format(idx))
                            val ok = fetchOrDecodeToFile(item, staged, userAgent, referer, cookieHeader)
                            onPageProgress(idx + 1, items.size)
                            if (ok && staged.exists() && staged.length() > 0L) staged else null
                        }
                    }
                }.awaitAll()
            }

            val validFiles = stagedFiles.filterNotNull()
            require(validFiles.isNotEmpty()) { "None of the selected images or pages could be loaded" }

            PDDocument().use { document ->
                document.documentInformation = PDDocumentInformation().apply {
                    title = options.fileName.substringBeforeLast('.')
                    author = options.author.ifBlank { "DownloaderX" }
                    creator = "DownloaderX v8 • Apache PDFBox Studio"
                    if (options.sourceUrl.isNotBlank()) {
                        subject = options.sourceUrl.take(400)
                    }
                    creationDate = Calendar.getInstance()
                }

                var addedPages = 0
                for (imgFile in validFiles) {
                    val bitmap = decodeHighQualityBitmap(imgFile, MAX_PDF_IMAGE_DIM_PX) ?: continue
                    try {
                        val pdImage = when (options.quality) {
                            PdfImageQuality.LOSSLESS -> LosslessFactory.createFromImage(document, bitmap)
                            PdfImageQuality.HIGH, PdfImageQuality.BALANCED ->
                                JPEGFactory.createFromImage(document, bitmap, options.quality.jpegQuality)
                        }

                        val (pageRect, drawX, drawY, drawW, drawH) = computePageLayout(
                            imgWidth = bitmap.width.toFloat(),
                            imgHeight = bitmap.height.toFloat(),
                            pageSize = options.pageSize,
                            marginPt = options.marginPt
                        )

                        val page = PDPage(pageRect)
                        document.addPage(page)
                        PDPageContentStream(document, page).use { stream ->
                            stream.drawImage(pdImage, drawX, drawY, drawW, drawH)
                        }
                        addedPages++
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }

                require(addedPages > 0) { "Failed to encode pages into PDF" }
                document.save(outputFile)
            }

            outputFile.length()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Merges multiple local PDF files into one combined PDF via Apache PDFBox.
     */
    suspend fun mergePdfs(
        sourceFiles: List<File>,
        outputFile: File,
        title: String = "Merged Document"
    ): Long = withContext(Dispatchers.IO) {
        require(sourceFiles.size >= 2) { "Select at least two PDF files to merge" }
        outputFile.parentFile?.mkdirs()
        PDDocument().use { merged ->
            merged.documentInformation = PDDocumentInformation().apply {
                this.title = title
                creator = "DownloaderX v8 • Apache PDFBox Studio"
                creationDate = Calendar.getInstance()
            }
            val openSources = mutableListOf<PDDocument>()
            try {
                for (file in sourceFiles) {
                    if (!file.exists() || file.length() <= 0L) continue
                    val src = PDDocument.load(file)
                    openSources.add(src)
                    for (page in src.pages) {
                        merged.importPage(page)
                    }
                }
                require(merged.numberOfPages > 0) { "No readable pages found in selected PDFs" }
                merged.save(outputFile)
            } finally {
                openSources.forEach { runCatching { it.close() } }
            }
        }
        outputFile.length()
    }

    /**
     * Extracts all searchable text from a PDF document into a UTF-8 .txt file via Apache PDFBox.
     */
    suspend fun extractFullTextToFile(
        sourceFile: File,
        outputFile: File
    ): Long = withContext(Dispatchers.IO) {
        require(sourceFile.exists() && sourceFile.length() > 0L) { "PDF file not found on storage" }
        outputFile.parentFile?.mkdirs()
        PDDocument.load(sourceFile).use { doc ->
            require(!doc.isEncrypted) { "Encrypted PDF — unlock before extracting text" }
            require(doc.numberOfPages > 0) { "PDF has no pages" }
            val text = PDFTextStripper().getText(doc).trim()
            require(text.isNotBlank()) { "No selectable text layer found (scanned image PDF)" }
            outputFile.writeText(text, Charsets.UTF_8)
        }
        outputFile.length()
    }

    /**
     * Splits/extracts specific 1-based pages or ranges (e.g. "1-3, 5, 8-10") into a new PDF.
     */
    suspend fun splitPdfPages(
        sourceFile: File,
        pageRangeExpression: String,
        outputFile: File,
        title: String = "Extracted Pages"
    ): Long = withContext(Dispatchers.IO) {
        require(sourceFile.exists() && sourceFile.length() > 0L) { "PDF file not found on storage" }
        outputFile.parentFile?.mkdirs()
        PDDocument.load(sourceFile).use { src ->
            require(!src.isEncrypted) { "Encrypted PDF cannot be split" }
            val total = src.numberOfPages
            require(total > 0) { "PDF has no pages" }
            val selectedIndices = parsePageRangeExpression(pageRangeExpression, total)
            require(selectedIndices.isNotEmpty()) { "Enter valid page numbers between 1 and $total (e.g. 1-3, 5)" }

            PDDocument().use { dst ->
                dst.documentInformation = PDDocumentInformation().apply {
                    this.title = title
                    creator = "DownloaderX v8 • Apache PDFBox Studio"
                    creationDate = Calendar.getInstance()
                }
                for (zeroBasedIdx in selectedIndices) {
                    dst.importPage(src.getPage(zeroBasedIdx))
                }
                dst.save(outputFile)
            }
        }
        outputFile.length()
    }

    private fun parsePageRangeExpression(expr: String, maxPage: Int): List<Int> {
        val result = LinkedHashSet<Int>()
        for (token in expr.split(',', ';', ' ')) {
            val part = token.trim()
            if (part.isEmpty()) continue
            if (part.contains('-')) {
                val start = part.substringBefore('-').trim().toIntOrNull() ?: continue
                val end = part.substringAfter('-').trim().toIntOrNull() ?: continue
                val lo = minOf(start, end).coerceIn(1, maxPage)
                val hi = maxOf(start, end).coerceIn(1, maxPage)
                for (p in lo..hi) result.add(p - 1)
            } else {
                val p = part.toIntOrNull() ?: continue
                if (p in 1..maxPage) result.add(p - 1)
            }
        }
        return result.toList()
    }

    /**
     * Inspects a PDF file on disk using Apache PDFBox (page count, title, author, text snippet).
     */
    suspend fun inspectPdf(file: File): PdfInspectionInfo = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) return@withContext PdfInspectionInfo()
        runCatching {
            PDDocument.load(file).use { doc ->
                val info = doc.documentInformation
                val preview = if (!doc.isEncrypted && doc.numberOfPages > 0) {
                    runCatching {
                        PDFTextStripper().apply {
                            startPage = 1
                            endPage = minOf(2, doc.numberOfPages)
                        }.getText(doc).trim().take(600)
                    }.getOrDefault("")
                } else ""
                PdfInspectionInfo(
                    pageCount = doc.numberOfPages,
                    title = info?.title.orEmpty().trim(),
                    author = info?.author.orEmpty().trim(),
                    isEncrypted = doc.isEncrypted,
                    textPreview = preview
                )
            }
        }.getOrDefault(PdfInspectionInfo())
    }

    private fun fetchOrDecodeToFile(
        item: GalleryItem,
        dest: File,
        userAgent: String,
        referer: String,
        cookieHeader: String
    ): Boolean {
        if (item.dataUri.startsWith("data:", ignoreCase = true)) {
            val comma = item.dataUri.indexOf(',')
            if (comma <= 5) return false
            val payload = item.dataUri.substring(comma + 1)
            val bytes = runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull() ?: return false
            if (bytes.isEmpty() || bytes.size > MAX_SINGLE_PAGE_BYTES) return false
            dest.writeBytes(bytes)
            return true
        }

        if (!ArticleExtractor.isSafeHttpUrl(item.url)) return false
        return runCatching {
            val req = Request.Builder()
                .url(item.url)
                .header("User-Agent", userAgent)
                .header("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*")
                .apply {
                    if (referer.isNotBlank()) header("Referer", referer)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()
            fetchClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching false
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                if (len > MAX_SINGLE_PAGE_BYTES) return@runCatching false
                val body = resp.body ?: return@runCatching false
                val bytes = body.byteStream().use { input ->
                    val raw = input.readNBytes(MAX_SINGLE_PAGE_BYTES + 1)
                    if (raw.size > MAX_SINGLE_PAGE_BYTES) return@runCatching false
                    raw
                }
                if (bytes.isEmpty()) return@runCatching false
                dest.writeBytes(bytes)
                true
            }
        }.getOrDefault(false)
    }

    private fun decodeHighQualityBitmap(file: File, maxDimPx: Int): Bitmap? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null

        val viaImageDecoder = runCatching {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0 && maxOf(w, h) > maxDimPx) {
                    val scale = maxDimPx.toFloat() / maxOf(w, h).toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
        if (viaImageDecoder != null && viaImageDecoder.width > 16 && viaImageDecoder.height > 16) {
            return viaImageDecoder
        }

        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 16 || bounds.outHeight <= 16) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDimPx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull()
    }

    private data class PageLayout(
        val rect: PDRectangle,
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float
    )

    private fun computePageLayout(
        imgWidth: Float,
        imgHeight: Float,
        pageSize: PdfPageSize,
        marginPt: Float
    ): PageLayout {
        val safeW = imgWidth.coerceAtLeast(1f)
        val safeH = imgHeight.coerceAtLeast(1f)
        if (pageSize == PdfPageSize.AUTO_FIT) {
            // Scale pixels to 72pt/inch equivalent capped reasonably for crisp zoomable vector display
            val targetMaxPt = 1000f
            val scale = if (maxOf(safeW, safeH) > targetMaxPt) targetMaxPt / maxOf(safeW, safeH) else 1f
            val pw = (safeW * scale).coerceAtLeast(72f)
            val ph = (safeH * scale).coerceAtLeast(72f)
            return PageLayout(PDRectangle(pw, ph), 0f, 0f, pw, ph)
        }

        val landscape = safeW > safeH
        val pageW = if (landscape) pageSize.heightPt else pageSize.widthPt
        val pageH = if (landscape) pageSize.widthPt else pageSize.heightPt
        val availW = (pageW - marginPt * 2f).coerceAtLeast(36f)
        val availH = (pageH - marginPt * 2f).coerceAtLeast(36f)
        val scale = minOf(availW / safeW, availH / safeH)
        val drawW = safeW * scale
        val drawH = safeH * scale
        val drawX = (pageW - drawW) / 2f
        val drawY = (pageH - drawH) / 2f
        return PageLayout(PDRectangle(pageW, pageH), drawX, drawY, drawW, drawH)
    }

    companion object {
        private const val MAX_SINGLE_PAGE_BYTES = 24 * 1024 * 1024
        private const val MAX_PDF_IMAGE_DIM_PX = 2800

        /**
         * Launches Android's native PrintDocumentAdapter pipeline on the active WebView so the user
         * can print or save the exact rendered webpage / web document viewer as a crisp vector PDF.
         */
        fun launchWebViewPrintToPdf(
            context: Context,
            webView: WebView,
            documentTitle: String
        ): Boolean {
            val activity = findActivity(context) ?: return false
            val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
            val cleanJobName = UrlParser.sanitizeFileName(documentTitle.ifBlank { "DownloaderX_Document" })
                .substringBeforeLast('.')
                .take(80)
            val adapter = webView.createPrintDocumentAdapter(cleanJobName)
            val attributes = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setResolution(PrintAttributes.Resolution("pdf_hq", "High Quality", 300, 300))
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                .build()
            printManager.print(cleanJobName, adapter, attributes)
            return true
        }

        /**
         * Safe DOM, Embedded Document, and Same-Origin Canvas/Viewer Page scanner:
         * Inspects the live rendered WebView DOM for:
         * 1. Embedded PDF / Word (.docx/.doc) / Excel (.xlsx) / PowerPoint (.pptx) / EPUB / ODT links & iframes
         * 2. High-res Gallery images (<picture>, srcset, data-original/data-full, CSS backgrounds, JSON-LD)
         * 3. Same-origin rendered <canvas> document viewer pages (e.g., PDF.js / viewer canvases)
         * Strictly respects CORS/DRM — tainted cross-origin canvases are gracefully skipped.
         */
        fun buildUniversalPageInspectorScript(token: String): String {
            val safeToken = org.json.JSONObject.quote(token)
            return """
                (function() {
                    try {
                        var bridge = window.DownloaderXBridge;
                        if (!bridge || !bridge.onUniversalScanResult) return;

                        function toAbs(u) {
                            try { return new URL(u, window.location.href).href; } catch (e) { return ''; }
                        }
                        function bestSrcset(srcset) {
                            if (!srcset) return '';
                            var best = '', score = -1;
                            srcset.split(',').forEach(function(p) {
                                var parts = p.trim().split(/\s+/);
                                if (!parts[0]) return;
                                var d = parts[1] || '1x';
                                var n = parseFloat(d) || 1;
                                var s = d.indexOf('w') >= 0 ? n : n * 1000;
                                if (s > score) { score = s; best = parts[0]; }
                            });
                            return best;
                        }

                        var docs = [];
                        var images = [];
                        var canvases = [];
                        var seen = {};
                        var viewerType = '';

                        function pushDoc(rawUrl, title, hint) {
                            var abs = toAbs(rawUrl);
                            if (!abs || seen['d:' + abs]) return;
                            if (abs.indexOf('http://') !== 0 && abs.indexOf('https://') !== 0) return;
                            seen['d:' + abs] = true;
                            docs.push({ url: abs, title: (title || '').trim().substring(0, 120), hint: hint || 'Document' });
                        }

                        function pushImg(rawUrl, previewUrl, w, h, tag, title) {
                            var abs = toAbs(rawUrl);
                            if (!abs || seen['i:' + abs]) return;
                            if (abs.indexOf('http://') !== 0 && abs.indexOf('https://') !== 0) return;
                            if (/\.svg(\?|#|$)/i.test(abs)) return;
                            seen['i:' + abs] = true;
                            images.push({
                                url: abs,
                                previewUrl: toAbs(previewUrl || rawUrl) || abs,
                                w: w || 0,
                                h: h || 0,
                                tag: tag || 'DOM',
                                title: (title || '').trim().substring(0, 100)
                            });
                        }

                        // Detect known public document viewer structures (PDF.js, Office Web Viewer, Google Docs Viewer, etc.)
                        if (window.PDFViewerApplication || document.querySelector('.pdfViewer, #viewer.pdfViewer')) {
                            viewerType = 'PDF.js Document Viewer';
                        } else if (document.querySelector('iframe[src*="view.officeapps.live.com"], iframe[src*="docs.google.com/gview"], iframe[src*="docs.google.com/viewer"]')) {
                            viewerType = 'Embedded Office / Docs Viewer';
                        } else if (document.querySelector('[class*="outer_page"], [class*="document_scroller"], [class*="page_container"]')) {
                            viewerType = 'Web Document Page Viewer';
                        }

                        // 1. Scan embedded documents (<iframe src>, <embed>, <object>, <a href> for PDF/Office/eBook)
                        var docExtRx = /\.(pdf|docx?|xlsx?|pptx?|odt|ods|odp|epub|mobi|rtf|csv|txt)(\?|#|$)/i;
                        document.querySelectorAll('iframe[src], embed[src], object[data]').forEach(function(el) {
                            var src = el.getAttribute('src') || el.getAttribute('data') || '';
                            if (!src) return;
                            // Unwrap Office Online / Google Docs viewer query parameter ?src= or ?url=
                            try {
                                var parsed = new URL(src, window.location.href);
                                var inner = parsed.searchParams.get('src') || parsed.searchParams.get('url') || parsed.searchParams.get('file');
                                if (inner && /^https?:\/\//i.test(inner)) {
                                    pushDoc(inner, el.getAttribute('title') || 'Embedded Document', 'Viewer Source');
                                }
                            } catch (e) {}
                            if (docExtRx.test(src) || /pdf|document|export|download/i.test(src)) {
                                pushDoc(src, el.getAttribute('title') || document.title, 'Embedded Frame');
                            }
                        });

                        document.querySelectorAll('a[href]').forEach(function(a) {
                            var href = a.href || a.getAttribute('href') || '';
                            if (docExtRx.test(href) || a.hasAttribute('download')) {
                                pushDoc(href, a.getAttribute('download') || a.innerText || a.title, 'Direct Link');
                            }
                        });

                        // 2. Scan High-Res Gallery & Viewer Images (picture, srcset, lazy attrs, JSON-LD, OG, CSS bg)
                        document.querySelectorAll('meta[property="og:image"], meta[name="twitter:image"]').forEach(function(m) {
                            var c = m.getAttribute('content') || '';
                            if (c) pushImg(c, c, 0, 0, 'OpenGraph', document.title);
                        });

                        document.querySelectorAll('picture source[srcset]').forEach(function(s) {
                            if (images.length >= 120) return;
                            var best = bestSrcset(s.getAttribute('srcset') || '');
                            if (best) pushImg(best, best, 0, 0, 'Picture HD', '');
                        });

                        document.querySelectorAll('img').forEach(function(img) {
                            if (images.length >= 160) return;
                            var w = img.naturalWidth || img.width || 0;
                            var h = img.naturalHeight || img.height || 0;
                            var orig = img.getAttribute('data-original') || img.getAttribute('data-full') ||
                                img.getAttribute('data-hi-res') || img.getAttribute('data-zoom-image') ||
                                img.getAttribute('orig') || bestSrcset(img.getAttribute('srcset') || img.getAttribute('data-srcset') || '');
                            var cur = img.currentSrc || img.src || img.getAttribute('data-src') || img.getAttribute('data-lazy-src') || '';
                            var chosen = orig || cur;
                            if (!chosen || chosen.indexOf('data:') === 0) return;
                            if (orig || (w >= 200 && h >= 140) || w === 0) {
                                pushImg(chosen, cur || chosen, w, h, orig ? 'Hi-Res Attr' : 'Page Image', img.alt || img.title || '');
                            }
                        });

                        // 3. Scan same-origin rendered <canvas> document pages (capped at 16 pages to avoid IPC OOM)
                        var canvasEls = Array.prototype.slice.call(document.querySelectorAll('canvas'));
                        for (var ci = 0; ci < canvasEls.length && canvases.length < 16; ci++) {
                            var cv = canvasEls[ci];
                            var cw = cv.width || 0, ch = cv.height || 0;
                            if (cw >= 320 && ch >= 320) {
                                try {
                                    var dataUrl = cv.toDataURL('image/jpeg', 0.90);
                                    if (dataUrl && dataUrl.length > 2000 && dataUrl.length < 1800000) {
                                        canvases.push({
                                            index: canvases.length + 1,
                                            w: cw,
                                            h: ch,
                                            dataUri: dataUrl
                                        });
                                    }
                                } catch (corsErr) {
                                    // Respect cross-origin / DRM-protected canvas boundaries gracefully
                                }
                            }
                        }

                        var html = document.documentElement ? document.documentElement.outerHTML : '';
                        if (html.length > 2500000) html = html.substring(0, 2500000);

                        var payload = JSON.stringify({
                            url: window.location.href || '',
                            title: document.title || '',
                            viewerType: viewerType,
                            docs: docs.slice(0, 60),
                            images: images.slice(0, 160),
                            canvases: canvases
                        });
                        bridge.onUniversalScanResult($safeToken, payload, html);
                    } catch (e) {}
                })();
            """.trimIndent()
        }

        private fun findActivity(context: Context): Activity? {
            var current = context
            while (current is android.content.ContextWrapper) {
                if (current is Activity) return current
                current = current.baseContext
            }
            return null
        }
    }
}
