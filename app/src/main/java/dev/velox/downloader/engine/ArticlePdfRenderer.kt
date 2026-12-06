package dev.velox.downloader.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.nio.ByteBuffer
import dev.velox.downloader.data.model.ArticleBlock
import dev.velox.downloader.data.model.ArticleExportOptions
import dev.velox.downloader.data.model.ArticlePdfTheme
import dev.velox.downloader.data.model.ExtractedArticle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.min

/**
 * Publication-grade native Android PdfDocument Renderer for isolated web articles:
 * - A4 vector typography (searchable, crisp at any zoom, compact file size)
 * - 3 curated paper palettes: Print White, Warm Sepia, and pure AMOLED Dark (#000000)
 * - Safe HTTP/HTTPS image fetching with size cap (4 MB/img, max 20 images), inSampleSize downsampling,
 *   and immediate bitmap recycling to prevent OOM
 * - Orphan/widow heading guard, styled blockquotes, monospace code blocks, bordered tables,
 *   and clean running page footers
 */
class ArticlePdfRenderer(
    private val httpClient: OkHttpClient
) {
    private val imageClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private data class PdfPalette(
        val pageBg: Int,
        val primaryText: Int,
        val secondaryText: Int,
        val mutedText: Int,
        val accent: Int,
        val codeBg: Int,
        val quoteBg: Int,
        val ruleColor: Int,
        val tableHeaderBg: Int
    )

    suspend fun renderToPdf(
        article: ExtractedArticle,
        options: ArticleExportOptions,
        outputFile: File,
        userAgent: String
    ): Long = withContext(Dispatchers.IO) {
        val palette = paletteFor(options.pdfTheme)
        val scale = options.fontScale.multiplier

        val pageWidth = 595   // A4 width in 72dpi points
        val pageHeight = 842  // A4 height in 72dpi points
        val marginX = 44f
        val marginTop = 44f
        val footerHeight = 30f
        val maxContentY = pageHeight - marginTop - footerHeight
        val contentWidth = (pageWidth - marginX * 2f).toInt()

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 21.5f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val sitePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.accent
            textSize = 9.5f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.secondaryText
            textSize = 9.5f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val h2Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 15.2f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val h3Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 13.0f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 11.0f * scale
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.secondaryText
            textSize = 10.6f * scale
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        val codePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 8.8f * scale
            typeface = Typeface.MONOSPACE
        }
        val captionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.mutedText
            textSize = 8.8f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
        }
        val tableHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 9.0f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val tableCellPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primaryText
            textSize = 8.8f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.mutedText
            textSize = 8.2f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }

        val pdfDoc = PdfDocument()
        var currentPageNumber = 0
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var cursorY = marginTop
        var downloadedImages = 0

        fun drawFooter(c: Canvas, pageNum: Int) {
            val ruleY = pageHeight - 34f
            strokePaint.color = palette.ruleColor
            c.drawLine(marginX, ruleY, pageWidth - marginX, ruleY, strokePaint)

            val shortTitle = if (article.title.length > 62) article.title.take(59) + "…" else article.title
            c.drawText(shortTitle, marginX, pageHeight - 19f, footerPaint)

            val pageLabel = "Page $pageNum"
            val labelWidth = footerPaint.measureText(pageLabel)
            c.drawText(pageLabel, pageWidth - marginX - labelWidth, pageHeight - 19f, footerPaint)
        }

        fun finishCurrentPage() {
            val activePage = page ?: return
            val activeCanvas = canvas ?: return
            drawFooter(activeCanvas, currentPageNumber)
            pdfDoc.finishPage(activePage)
            page = null
            canvas = null
        }

        fun startNewPage(): Boolean {
            if (currentPageNumber >= MAX_PDF_PAGES) return false
            finishCurrentPage()
            currentPageNumber++
            val info = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, currentPageNumber).create()
            val newPage = pdfDoc.startPage(info)
            val c = newPage.canvas
            fillPaint.color = palette.pageBg
            c.drawRect(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat(), fillPaint)

            // Crisp top accent bar on page 1
            if (currentPageNumber == 1) {
                fillPaint.color = palette.accent
                c.drawRect(0f, 0f, pageWidth.toFloat(), 4f, fillPaint)
            }
            page = newPage
            canvas = c
            cursorY = marginTop
            return true
        }

        fun ensureSpace(neededHeight: Float): Boolean {
            if (canvas == null) return startNewPage()
            if (cursorY + neededHeight > maxContentY && cursorY > marginTop + 8f) {
                return startNewPage()
            }
            return true
        }

        fun drawLayoutPaginated(
            text: String,
            paint: TextPaint,
            leftX: Float,
            widthPx: Int,
            lineSpacingMult: Float = 1.36f,
            paragraphAfter: Float = 9f
        ) {
            if (text.isBlank()) return
            val layout = buildStaticLayout(text, paint, widthPx, lineSpacingMult)
            var lineIdx = 0
            while (lineIdx < layout.lineCount) {
                val activeCanvas = canvas ?: run {
                    if (!startNewPage()) return
                    canvas!!
                }
                val available = maxContentY - cursorY
                val firstLineHeight = (layout.getLineBottom(lineIdx) - layout.getLineTop(lineIdx)).toFloat()
                if (firstLineHeight > available && cursorY > marginTop + 8f) {
                    if (!startNewPage()) return
                    continue
                }

                // Draw as many contiguous lines as fit on this page
                val startLine = lineIdx
                val baseTop = layout.getLineTop(startLine)
                var endLine = startLine
                while (endLine < layout.lineCount) {
                    val blockHeight = (layout.getLineBottom(endLine) - baseTop).toFloat()
                    if (cursorY + blockHeight > maxContentY && endLine > startLine) break
                    endLine++
                }

                val sliceHeight = (layout.getLineBottom(endLine - 1) - baseTop).toFloat()
                activeCanvas.save()
                activeCanvas.clipRect(leftX - 2f, cursorY, leftX + widthPx + 4f, cursorY + sliceHeight + 2f)
                activeCanvas.translate(leftX, cursorY - baseTop)
                layout.draw(activeCanvas)
                activeCanvas.restore()

                cursorY += sliceHeight
                lineIdx = endLine
                if (lineIdx < layout.lineCount) {
                    if (!startNewPage()) return
                }
            }
            cursorY += paragraphAfter
        }

        fun drawImageSafe(imageUrl: String, caption: String) {
            if (!options.includeImages || downloadedImages >= MAX_IMAGES_PER_ARTICLE) return
            if (!ArticleExtractor.isSafeHttpUrl(imageUrl)) return
            val bitmap = fetchDownsampledBitmap(imageUrl, userAgent, article.sourceUrl, maxDimPx = 1100) ?: return
            downloadedImages++
            try {
                val maxImgW = contentWidth.toFloat()
                val maxImgH = 310f
                val ratio = min(maxImgW / bitmap.width.toFloat(), maxImgH / bitmap.height.toFloat()).coerceAtMost(1f)
                val drawW = bitmap.width * ratio
                val drawH = bitmap.height * ratio

                val captionLayout = if (caption.isNotBlank()) {
                    buildStaticLayout(caption, captionPaint, contentWidth, 1.25f)
                } else null
                val totalNeeded = drawH + (captionLayout?.height?.toFloat()?.plus(6f) ?: 0f) + 14f

                if (!ensureSpace(totalNeeded)) return
                val c = canvas ?: return
                val imgLeft = marginX + (contentWidth - drawW) / 2f
                val dest = RectF(imgLeft, cursorY, imgLeft + drawW, cursorY + drawH)
                c.drawBitmap(bitmap, null, dest, null)

                strokePaint.color = palette.ruleColor
                c.drawRect(dest, strokePaint)
                cursorY += drawH + 6f

                if (captionLayout != null) {
                    c.save()
                    c.translate(marginX, cursorY)
                    captionLayout.draw(c)
                    c.restore()
                    cursorY += captionLayout.height + 10f
                } else {
                    cursorY += 8f
                }
            } finally {
                bitmap.recycle()
            }
        }

        try {
            if (!startNewPage()) error("Could not initialize PDF page")

            // 1. Masthead (Site Name)
            val masthead = article.siteName.ifBlank {
                if (article.sourceUrl.isNotBlank()) article.sourceUrl.substringAfter("://").substringBefore('/') else "ARTICLE READER"
            }.uppercase()
            drawLayoutPaginated(masthead, sitePaint, marginX, contentWidth, lineSpacingMult = 1.1f, paragraphAfter = 6f)

            // 2. Article Title
            drawLayoutPaginated(article.title, titlePaint, marginX, contentWidth, lineSpacingMult = 1.18f, paragraphAfter = 10f)

            // 3. Metadata Row (Author • Date • Word Count • Read Time)
            val metaLine = listOfNotNull(
                article.byline.takeIf { it.isNotBlank() }?.let { "By $it" },
                article.publishedDate.takeIf { it.isNotBlank() },
                "${article.wordCount} words",
                "${article.estimatedReadMinutes} min read"
            ).joinToString("  •  ")
            drawLayoutPaginated(metaLine, metaPaint, marginX, contentWidth, lineSpacingMult = 1.2f, paragraphAfter = 10f)

            // Divider rule under header
            canvas?.let { c ->
                strokePaint.color = palette.ruleColor
                c.drawLine(marginX, cursorY, pageWidth - marginX, cursorY, strokePaint)
                cursorY += 14f
            }

            // 4. Optional Lead Hero Image
            if (options.includeImages && article.leadImageUrl.isNotBlank()) {
                drawImageSafe(article.leadImageUrl, "")
            }

            // 5. Article Content Blocks
            for (block in article.blocks) {
                if (currentPageNumber >= MAX_PDF_PAGES) break
                when (block) {
                    is ArticleBlock.Heading -> {
                        val paint = if (block.level <= 2) h2Paint else h3Paint
                        val layout = buildStaticLayout(block.text, paint, contentWidth, 1.22f)
                        // Orphan guard: ensure heading + at least 38pt of following body fits on current page
                        if (!ensureSpace(layout.height + 44f)) break
                        cursorY += if (cursorY > marginTop + 10f) 8f else 0f
                        drawLayoutPaginated(block.text, paint, marginX, contentWidth, lineSpacingMult = 1.22f, paragraphAfter = 6f)
                    }
                    is ArticleBlock.Paragraph -> {
                        drawLayoutPaginated(block.text, bodyPaint, marginX, contentWidth, lineSpacingMult = 1.42f, paragraphAfter = 10f)
                    }
                    is ArticleBlock.BlockQuote -> {
                        val innerWidth = contentWidth - 24
                        val layout = buildStaticLayout(block.text, quotePaint, innerWidth, 1.38f)
                        val boxHeight = layout.height + 16f
                        if (boxHeight < (maxContentY - marginTop) && ensureSpace(boxHeight + 8f)) {
                            val c = canvas ?: break
                            val rect = RectF(marginX, cursorY, pageWidth - marginX, cursorY + boxHeight)
                            fillPaint.color = palette.quoteBg
                            c.drawRoundRect(rect, 6f, 6f, fillPaint)
                            fillPaint.color = palette.accent
                            c.drawRect(marginX, cursorY, marginX + 3.5f, cursorY + boxHeight, fillPaint)
                            c.save()
                            c.translate(marginX + 14f, cursorY + 8f)
                            layout.draw(c)
                            c.restore()
                            cursorY += boxHeight + 10f
                        } else {
                            drawLayoutPaginated(block.text, quotePaint, marginX + 14f, innerWidth, lineSpacingMult = 1.38f, paragraphAfter = 10f)
                        }
                    }
                    is ArticleBlock.ListItem -> {
                        val bulletW = 18f
                        val itemWidth = (contentWidth - bulletW).toInt()
                        val layout = buildStaticLayout(block.text, bodyPaint, itemWidth, 1.35f)
                        val firstH = (layout.getLineBottom(0) - layout.getLineTop(0)).toFloat()
                        if (!ensureSpace(firstH + 6f)) break
                        canvas?.drawText(block.bullet, marginX + 2f, cursorY + bodyPaint.textSize, bodyPaint)
                        drawLayoutPaginated(block.text, bodyPaint, marginX + bulletW, itemWidth, lineSpacingMult = 1.35f, paragraphAfter = 6f)
                    }
                    is ArticleBlock.CodeBlock -> {
                        val innerWidth = contentWidth - 20
                        val layout = buildStaticLayout(block.text, codePaint, innerWidth, 1.28f)
                        val boxHeight = layout.height + 16f
                        if (boxHeight < (maxContentY - marginTop) && ensureSpace(boxHeight + 8f)) {
                            val c = canvas ?: break
                            val rect = RectF(marginX, cursorY, pageWidth - marginX, cursorY + boxHeight)
                            fillPaint.color = palette.codeBg
                            c.drawRoundRect(rect, 6f, 6f, fillPaint)
                            strokePaint.color = palette.ruleColor
                            c.drawRoundRect(rect, 6f, 6f, strokePaint)
                            c.save()
                            c.translate(marginX + 10f, cursorY + 8f)
                            layout.draw(c)
                            c.restore()
                            cursorY += boxHeight + 10f
                        } else {
                            drawLayoutPaginated(block.text, codePaint, marginX + 8f, innerWidth, lineSpacingMult = 1.28f, paragraphAfter = 10f)
                        }
                    }
                    is ArticleBlock.TableBlock -> {
                        val maxCols = block.rows.maxOfOrNull { it.size }?.coerceIn(1, 6) ?: continue
                        val colWidth = contentWidth / maxCols
                        block.rows.forEachIndexed { rIdx, row ->
                            val cellPaint = if (rIdx == 0) tableHeaderPaint else tableCellPaint
                            val cellLayouts = (0 until maxCols).map { cIdx ->
                                buildStaticLayout(row.getOrNull(cIdx).orEmpty(), cellPaint, (colWidth - 10).coerceAtLeast(32), 1.2f)
                            }
                            val rowH = (cellLayouts.maxOfOrNull { it.height } ?: 14) + 10f
                            if (!ensureSpace(rowH + 4f)) return@forEachIndexed
                            val c = canvas ?: return@forEachIndexed
                            if (rIdx == 0) {
                                fillPaint.color = palette.tableHeaderBg
                                c.drawRect(marginX, cursorY, pageWidth - marginX, cursorY + rowH, fillPaint)
                            }
                            strokePaint.color = palette.ruleColor
                            c.drawRect(marginX, cursorY, pageWidth - marginX, cursorY + rowH, strokePaint)
                            cellLayouts.forEachIndexed { cIdx, cellLayout ->
                                val cellX = marginX + cIdx * colWidth
                                if (cIdx > 0) c.drawLine(cellX, cursorY, cellX, cursorY + rowH, strokePaint)
                                c.save()
                                c.translate(cellX + 5f, cursorY + 5f)
                                cellLayout.draw(c)
                                c.restore()
                            }
                            cursorY += rowH
                        }
                        cursorY += 10f
                    }
                    is ArticleBlock.ImageBlock -> {
                        drawImageSafe(block.url, block.caption)
                    }
                    ArticleBlock.Divider -> {
                        if (ensureSpace(16f)) {
                            canvas?.let { c ->
                                strokePaint.color = palette.ruleColor
                                c.drawLine(marginX, cursorY + 6f, pageWidth - marginX, cursorY + 6f, strokePaint)
                                cursorY += 16f
                            }
                        }
                    }
                }
            }

            // 6. Optional Source Attribution Footer on Last Page
            if (options.includeSourceFooter && article.sourceUrl.isNotBlank()) {
                if (ensureSpace(34f)) {
                    cursorY += 8f
                    canvas?.let { c ->
                        strokePaint.color = palette.ruleColor
                        c.drawLine(marginX, cursorY, pageWidth - marginX, cursorY, strokePaint)
                        cursorY += 10f
                    }
                    drawLayoutPaginated(
                        "Saved by DownloaderX Article Reader • Source: ${article.sourceUrl}",
                        captionPaint,
                        marginX,
                        contentWidth,
                        lineSpacingMult = 1.2f,
                        paragraphAfter = 4f
                    )
                }
            }

            finishCurrentPage()

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { fos ->
                pdfDoc.writeTo(fos)
            }
            outputFile.length()
        } finally {
            pdfDoc.close()
        }
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        widthPx: Int,
        lineSpacingMult: Float
    ): StaticLayout {
        val safeWidth = widthPx.coerceAtLeast(48)
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineSpacingMult)
            .setIncludePad(false)
            .build()
    }

    private fun fetchDownsampledBitmap(
        url: String,
        userAgent: String,
        referer: String,
        maxDimPx: Int
    ): Bitmap? {
        if (!ArticleExtractor.isSafeHttpUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .apply { if (referer.isNotBlank()) header("Referer", referer) }
                .build()

            imageClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                if (len > MAX_SINGLE_IMAGE_BYTES) return@runCatching null
                val body = resp.body ?: return@runCatching null
                val bytes = body.byteStream().use { input ->
                    val raw = input.readNBytes(MAX_SINGLE_IMAGE_BYTES + 1)
                    if (raw.size > MAX_SINGLE_IMAGE_BYTES) return@runCatching null
                    raw
                }
                if (bytes.isEmpty()) return@runCatching null

                // Android 15 (API 35+) native ImageDecoder handles AVIF, HEIF, WebP, PNG, JPEG seamlessly
                val decodedViaImageDecoder = runCatching {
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

                if (decodedViaImageDecoder != null && decodedViaImageDecoder.width > 32 && decodedViaImageDecoder.height > 32) {
                    return@runCatching decodedViaImageDecoder
                }

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 32 || bounds.outHeight <= 32) return@runCatching null

                val maxActual = maxOf(bounds.outWidth, bounds.outHeight)
                val sampleSize = if (maxActual > maxDimPx) {
                    Integer.highestOneBit(ceil(maxActual.toDouble() / maxDimPx.toDouble()).toInt()).coerceAtLeast(1)
                } else 1

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }
        }.getOrNull()
    }

    private fun paletteFor(theme: ArticlePdfTheme): PdfPalette = when (theme) {
        ArticlePdfTheme.CLEAN_LIGHT -> PdfPalette(
            pageBg = Color.WHITE,
            primaryText = Color.parseColor("#111827"),
            secondaryText = Color.parseColor("#4B5563"),
            mutedText = Color.parseColor("#6B7280"),
            accent = Color.parseColor("#0284C7"),
            codeBg = Color.parseColor("#F3F4F6"),
            quoteBg = Color.parseColor("#F8FAFC"),
            ruleColor = Color.parseColor("#E5E7EB"),
            tableHeaderBg = Color.parseColor("#F3F4F6")
        )
        ArticlePdfTheme.WARM_SEPIA -> PdfPalette(
            pageBg = Color.parseColor("#F8F2E4"),
            primaryText = Color.parseColor("#2B2118"),
            secondaryText = Color.parseColor("#5C4B3B"),
            mutedText = Color.parseColor("#7D6B57"),
            accent = Color.parseColor("#A16207"),
            codeBg = Color.parseColor("#EFE6D3"),
            quoteBg = Color.parseColor("#F1E8D5"),
            ruleColor = Color.parseColor("#DCD0B8"),
            tableHeaderBg = Color.parseColor("#ECE1CB")
        )
        ArticlePdfTheme.AMOLED_DARK -> PdfPalette(
            pageBg = Color.BLACK,
            primaryText = Color.parseColor("#F3F6FA"),
            secondaryText = Color.parseColor("#94A0B2"),
            mutedText = Color.parseColor("#64748B"),
            accent = Color.parseColor("#00D8FF"),
            codeBg = Color.parseColor("#0D1117"),
            quoteBg = Color.parseColor("#09131C"),
            ruleColor = Color.parseColor("#1E2634"),
            tableHeaderBg = Color.parseColor("#121821")
        )
    }

    companion object {
        private const val MAX_IMAGES_PER_ARTICLE = 20
        private const val MAX_SINGLE_IMAGE_BYTES = 4 * 1024 * 1024
        private const val MAX_PDF_PAGES = 120
    }
}
