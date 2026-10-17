// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.PageBox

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
