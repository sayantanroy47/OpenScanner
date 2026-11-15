// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream

/**
 * Lays styled text onto pages and writes them as a PDF (FR-CNV-011).
 *
 * The whole text is laid out once as one [StaticLayout] at the width the page leaves for it, so a line breaks where the platform
 * would break it on screen. The layout is then cut into pages at line boundaries: a page takes as many whole lines as fit its height,
 * so no line is split across two pages. Each page is drawn by clipping the one layout to its own lines, which keeps every page the same
 * layout and avoids laying the text out again for each page. A line taller than a page is given a page of its own, clipped; the
 * pictures are sized so that cannot happen to one.
 */
class FlowPdfWriter(
    private val layout: FlowLayout,
    private val typefaces: FlowTypefaces,
) {
    /** Writes [text] to [out] as a PDF and returns how many pages it has. The stream is not closed. */
    fun write(text: CharSequence, out: OutputStream): Int = writeWithMarks(text, out, emptyList()).pageCount

    /**
     * Writes [text] to [out] as a PDF, and returns how many pages it has and the page each of [marks] starts on. The stream is not closed.
     * The marks are placed by the same layout that draws the pages, so an entry is on the page its first line is drawn on.
     *
     * [onPage] is told (pages drawn, pages in all) after each page, so a long book can show real progress. [checkCancelled] runs before each
     * page is drawn and may throw (a coroutine's ensureActive), which stops the drawing; nothing is written to [out] then, because the
     * document is only written once every page is drawn.
     */
    fun writeWithMarks(
        text: CharSequence,
        out: OutputStream,
        marks: List<FlowMark>,
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> },
        checkCancelled: () -> Unit = {},
    ): FlowWritten {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = typefaces.regular
            textSize = layout.fontSizePt
            color = Color.BLACK
        }
        val body = StaticLayout.Builder.obtain(text, 0, text.length, paint, layout.contentWidthPt)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, LINE_SPACING)
            .build()
        val pages = paginate(body.lineCount, { body.getLineTop(it) }, { body.getLineBottom(it) }, layout.contentHeightPt)
        val document = PdfDocument()
        try {
            pages.forEachIndexed { index, lines ->
                checkCancelled()
                val info = PdfDocument.PageInfo.Builder(layout.paper.widthPt, layout.paper.heightPt, index + 1).create()
                val page = document.startPage(info)
                drawPage(page.canvas, body, lines)
                document.finishPage(page)
                onPage(index + 1, pages.size)
            }
            document.writeTo(out)
        } finally {
            document.close()
        }
        val lineOf = { offset: Int -> body.getLineForOffset(offset.coerceIn(0, text.length)) }
        return FlowWritten(pages.size, pageMarks(marks, lineOf, pages))
    }

    private fun drawPage(canvas: Canvas, body: Layout, lines: IntRange) {
        if (lines.isEmpty()) return
        val top = body.getLineTop(lines.first).toFloat()
        val bottom = body.getLineBottom(lines.last).toFloat()
        canvas.save()
        canvas.translate(layout.margin.points.toFloat(), layout.margin.points - top)
        canvas.clipRect(0f, top, layout.contentWidthPt.toFloat(), bottom)
        body.draw(canvas)
        canvas.restore()
    }

    private companion object {
        /** The line height as a multiple of the font's natural height: a body set this way is easy to read. */
        const val LINE_SPACING = 1.2f
    }
}

/** What [FlowPdfWriter.writeWithMarks] made: the page count, and the page each outline entry starts on, in the order given. */
data class FlowWritten(val pageCount: Int, val marks: List<FlowPageMark>)

/**
 * Groups consecutive lines into pages. Line `i` runs from [top] to [bottom] in the layout's units, and a page is as many whole lines
 * as fit [pageHeight]. Every line lands on exactly one page, in order, and an empty text is one empty page.
 */
internal fun paginate(
    lineCount: Int,
    top: (Int) -> Int,
    bottom: (Int) -> Int,
    pageHeight: Int,
): List<IntRange> {
    if (lineCount <= 0) return listOf(IntRange.EMPTY)
    val pages = ArrayList<IntRange>()
    var first = 0
    while (first < lineCount) {
        val pageTop = top(first)
        var last = first
        while (last + 1 < lineCount && bottom(last + 1) - pageTop <= pageHeight) last++
        pages += first..last
        first = last + 1
    }
    return pages
}
