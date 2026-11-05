// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult

/**
 * A line of recognised text with the box each piece of it sits in, so a value read from the line can be grounded on the page
 * (NFR-AI-001). The line's text is its words joined by one space, and each [Span] maps one word back to its box.
 */
internal class ReceiptLine(
    val page: ExtractionPage,
    val text: String,
    /** The top edge of the line's highest word, as a fraction of the page: 0 at the top, 1 at the bottom. */
    val top: Float,
    private val spans: List<Span>,
) {
    /** A word's place in [text] and the box it was recognised in. */
    class Span(val start: Int, val end: Int, val box: PageBox)

    /** The box that holds the words the range [start, end) of [text] touches, or null when none does. */
    fun boxOf(start: Int, end: Int): PageBox? {
        val hit = spans.filter { it.start < end && start < it.end }
        if (hit.isEmpty()) return null
        return PageBox(
            left = hit.minOf { it.box.left },
            top = hit.minOf { it.box.top },
            right = hit.maxOf { it.box.right },
            bottom = hit.maxOf { it.box.bottom },
        )
    }
}

/** Splits the recognised text of [pages] into lines, in reading order, and drops words that have no usable box. */
internal fun receiptLinesOf(pages: List<ExtractionPage>): List<ReceiptLine> =
    pages.sortedBy { it.pageIndex }.flatMap { page ->
        page.text.lines.mapNotNull { ocrLine ->
            val words = ocrLine.words.filter { it.text.isNotBlank() && it.hasUsableBox }
            if (words.isEmpty()) return@mapNotNull null
            val text = StringBuilder()
            val spans = ArrayList<ReceiptLine.Span>(words.size)
            words.forEachIndexed { index, word ->
                if (index > 0) text.append(' ')
                val start = text.length
                text.append(word.text.trim())
                val b = word.bounds
                spans += ReceiptLine.Span(start, text.length, PageBox(b[0], b[1], b[2], b[3]))
            }
            ReceiptLine(
                page = page,
                text = text.toString(),
                top = spans.minOf { it.box.top },
                spans = spans,
            )
        }
    }

/** One recognised line, with the vertical extent of its words. */
private class RowPiece(val line: OcrLine, val top: Float, val bottom: Float, val left: Float)

/**
 * The share of the shorter piece's height two pieces must overlap by to sit on one row. A printed row's label and its amount overlap
 * nearly all of their height, while two neighbouring rows overlap only at their edges (A12c-107).
 */
private const val ROW_OVERLAP: Float = 0.4f

/**
 * [page] with the pieces of each printed row joined into one line, left to right.
 *
 * A recogniser that finds text region by region (PP-OCR does) reports a receipt's `Subtotal ...... 14.00` as two lines, the label
 * in one column and the amount in another, and a reader that takes a line at a time then never sees a label beside its amount.
 * Two pieces are one row when they overlap vertically by at least [ROW_OVERLAP] of the shorter one's height. A photo taken a few
 * degrees off level moves a row's far end down the page, so the test is on overlap rather than on each piece's middle, which a
 * slanted row pulls out of the other's height. The words keep their own boxes, so a value read from a row is grounded exactly as
 * before; only the grouping changes.
 */
internal fun rowsOf(page: OcrPageResult): OcrPageResult {
    val pieces = page.lines.mapNotNull { line ->
        val words = line.words.filter { it.hasUsableBox }
        if (words.isEmpty()) return@mapNotNull null
        val boxes = words.map { it.bounds }
        RowPiece(line, boxes.minOf { it[1] }, boxes.maxOf { it[3] }, boxes.minOf { it[0] })
    }
    // Words with no box cannot be placed on a row; they are not lost, they stay as lines of their own after the rows.
    val unplaced = page.lines.filter { line -> line.words.none { it.hasUsableBox } }
    val rows = ArrayList<MutableList<RowPiece>>()
    for (piece in pieces.sortedBy { it.top }) {
        val row = rows.firstOrNull { row -> row.any { other -> sharesRow(piece, other) } }
        if (row != null) row += piece else rows += mutableListOf(piece)
    }
    val joined = rows.mapIndexed { index, row ->
        OcrLine(words = row.sortedBy { it.left }.flatMap { it.line.words }, blockIndex = index)
    }
    return page.copy(lines = joined + unplaced)
}

/** True when [a] and [b] overlap vertically by at least [ROW_OVERLAP] of the shorter one's height. */
private fun sharesRow(a: RowPiece, b: RowPiece): Boolean {
    val overlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    val shorter = minOf(a.bottom - a.top, b.bottom - b.top)
    return shorter > 0f && overlap >= ROW_OVERLAP * shorter
}
