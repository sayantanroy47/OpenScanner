// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** A column of a report table: its heading, its share of the width, and whether its figures are right-aligned. */
data class ReportColumn(val heading: String, val weight: Float, val alignRight: Boolean = false)

/** One piece of text on a report page, in points from the top-left of an A4 page. [x] is the right edge when [alignRight] is set. */
data class PlacedText(
    val text: String,
    val x: Float,
    val baseline: Float,
    val size: Float,
    val bold: Boolean,
    val alignRight: Boolean = false,
)

/** One report page: its text and its horizontal rules (each rule is the full width of the text area, at [y]). */
data class ReportPage(val texts: List<PlacedText>, val rules: List<Float>)

/**
 * The layout of a report page (M2 6.2-04, FR-AI-012, FR-AI-013): a title, a summary, and a table that runs over as many pages as its rows
 * need, with its heading repeated on each page. It is pure, so the layout is tested without a device.
 *
 * Text width is estimated from the character count, since the layout runs without fonts: a cell is cut to its column's width with an
 * ellipsis, which keeps every row on one line. The renderer draws with the device's fonts at the same positions.
 */
object ReportLayout {
    const val PAGE_WIDTH: Float = 595f
    const val PAGE_HEIGHT: Float = 842f
    const val MARGIN: Float = 48f
    const val ROW_HEIGHT: Float = 18f
    const val TITLE_SIZE: Float = 20f
    const val BODY_SIZE: Float = 10f
    private const val CHAR_WIDTH: Float = 0.55f
    private const val CELL_PADDING: Float = 6f
    private const val ELLIPSIS: String = "…"

    /**
     * The pages of a report: [title] and [subtitle] at the top of the first page, [summary] as label and value lines beneath them,
     * then the [columns] table with [rows] and [footer] rows (the totals) at its foot.
     */
    fun paginate(
        title: String,
        subtitle: String,
        summary: List<Pair<String, String>>,
        columns: List<ReportColumn>,
        rows: List<List<String>>,
        footer: List<List<String>> = emptyList(),
    ): List<ReportPage> {
        require(columns.isNotEmpty()) { "a report table needs at least one column" }
        val usable = PAGE_WIDTH - 2 * MARGIN
        val weightSum = columns.sumOf { it.weight.toDouble() }.toFloat()
        val widths = columns.map { it.weight / weightSum * usable }
        val lefts = widths.runningFold(MARGIN) { x, w -> x + w }.dropLast(1)
        val bottom = PAGE_HEIGHT - MARGIN

        val pages = ArrayList<ReportPage>()
        var texts = ArrayList<PlacedText>()
        var rules = ArrayList<Float>()
        var y = MARGIN

        fun startPage(first: Boolean) {
            texts = ArrayList()
            rules = ArrayList()
            y = MARGIN + TITLE_SIZE
            if (first) {
                texts += PlacedText(title, MARGIN, y, TITLE_SIZE, bold = true)
                y += ROW_HEIGHT
                texts += PlacedText(subtitle, MARGIN, y, BODY_SIZE, bold = false)
                y += ROW_HEIGHT
                summary.forEach { (label, value) ->
                    texts += PlacedText(label, MARGIN, y, BODY_SIZE, bold = false)
                    texts += PlacedText(value, PAGE_WIDTH - MARGIN, y, BODY_SIZE, bold = true, alignRight = true)
                    y += ROW_HEIGHT
                }
                y += ROW_HEIGHT / 2
            }
            columns.forEachIndexed { index, column ->
                texts += cell(column.heading, lefts[index], widths[index], y, column.alignRight, bold = true)
            }
            y += ROW_HEIGHT / 2
            rules += y
            y += ROW_HEIGHT / 2
        }

        fun finishPage() {
            pages += ReportPage(texts.toList(), rules.toList())
        }

        startPage(first = true)
        fun rowAt(values: List<String>, bold: Boolean) {
            if (y + ROW_HEIGHT > bottom) {
                finishPage()
                startPage(first = false)
            }
            columns.forEachIndexed { index, column ->
                texts += cell(values.getOrElse(index) { "" }, lefts[index], widths[index], y, column.alignRight, bold)
            }
            y += ROW_HEIGHT
        }
        rows.forEach { rowAt(it, bold = false) }
        if (footer.isNotEmpty()) {
            y += ROW_HEIGHT / 2
            rules += y - ROW_HEIGHT / 2
            footer.forEach { rowAt(it, bold = true) }
        }
        finishPage()
        return pages
    }

    /** One table cell: its text, cut to the column's width, at the row's baseline. */
    private fun cell(text: String, left: Float, width: Float, baseline: Float, alignRight: Boolean, bold: Boolean): PlacedText {
        val room = width - 2 * CELL_PADDING
        val maxChars = (room / (BODY_SIZE * CHAR_WIDTH)).toInt().coerceAtLeast(1)
        val shown = if (text.length <= maxChars) text else text.take(maxChars - 1) + ELLIPSIS
        return if (alignRight) {
            PlacedText(shown, left + width - CELL_PADDING, baseline, BODY_SIZE, bold, alignRight = true)
        } else {
            PlacedText(shown, left + CELL_PADDING, baseline, BODY_SIZE, bold)
        }
    }
}

/**
 * Draws report pages and writes them as a PDF through the existing PDF engine (M2 6.2-04, FR-AI-012).
 *
 * Each page is drawn into a bitmap at twice the point size and written as a JPEG, so the page is a picture for the eye; every line of
 * text is also written as an invisible text layer at the same place, so the report is searchable and copyable like the scans.
 */
class ReportPdfWriter(
    private val pdf: PdfExporter,
    private val dispatchers: AppDispatchers,
) {
    /** Writes [pages] to [destination] with [title] as the document's title. */
    suspend fun write(destination: String, title: String, pages: List<ReportPage>): PdfWriteResult = withContext(dispatchers.io) {
        val images = ArrayList<PdfPageImage>(pages.size)
        val layers = ArrayList<List<PdfWord>>(pages.size)
        pages.forEach { page ->
            val (jpeg, words) = render(page)
            images += PdfPageImage.Jpeg(
                bytes = jpeg,
                widthPx = PIXEL_WIDTH,
                heightPx = PIXEL_HEIGHT,
                widthPt = ReportLayout.PAGE_WIDTH,
                heightPt = ReportLayout.PAGE_HEIGHT,
            )
            layers += words
        }
        pdf.write(destination, title, images, layers)
    }

    /** One page as a JPEG and its text layer. */
    private fun render(page: ReportPage): Pair<ByteArray, List<PdfWord>> {
        val bitmap = Bitmap.createBitmap(PIXEL_WIDTH, PIXEL_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
            val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.LTGRAY
                strokeWidth = SCALE.toFloat() * RULE_WIDTH
            }
            val words = ArrayList<PdfWord>(page.texts.size)
            page.texts.forEach { placed ->
                paint.textSize = placed.size * SCALE
                paint.typeface = if (placed.bold) BOLD else REGULAR
                val width = paint.measureText(placed.text) / SCALE
                val left = if (placed.alignRight) placed.x - width else placed.x
                canvas.drawText(placed.text, left * SCALE, placed.baseline * SCALE, paint)
                words += PdfWord(
                    text = placed.text,
                    left = left / ReportLayout.PAGE_WIDTH,
                    top = (placed.baseline - placed.size) / ReportLayout.PAGE_HEIGHT,
                    right = (left + width) / ReportLayout.PAGE_WIDTH,
                    bottom = placed.baseline / ReportLayout.PAGE_HEIGHT,
                )
            }
            page.rules.forEach { y ->
                canvas.drawLine(
                    ReportLayout.MARGIN * SCALE,
                    y * SCALE,
                    (ReportLayout.PAGE_WIDTH - ReportLayout.MARGIN) * SCALE,
                    y * SCALE,
                    rulePaint,
                )
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            return out.toByteArray() to words
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val SCALE: Int = 2
        const val PIXEL_WIDTH: Int = 595 * SCALE
        const val PIXEL_HEIGHT: Int = 842 * SCALE
        const val JPEG_QUALITY: Int = 92
        const val RULE_WIDTH: Float = 0.6f
        val REGULAR: Typeface = Typeface.DEFAULT
        val BOLD: Typeface = Typeface.DEFAULT_BOLD
    }
}
