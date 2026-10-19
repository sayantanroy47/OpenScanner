// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.PageBox

/** A word's place in a line's text: the characters [start] until [end], and the box the word sits in on the page. */
internal class TextSpan(val start: Int, val end: Int, val box: PageBox)

/**
 * A line of a page's recognised text, as one string with the box of every word in it (M6 6.3).
 *
 * The same construction the naming stage uses to find where a value was read, kept in one place so the date reader and the
 * action reader ground their values the same way. A word with no usable box is left out, as it is there.
 */
internal class TextLine(
    val page: ExtractionPage,
    val text: String,
    val spans: List<TextSpan>,
) {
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

/** The lines of [page], top to bottom, each with the words that have a usable box. */
internal fun linesOf(page: ExtractionPage): List<TextLine> = page.text.lines.mapNotNull { ocrLine ->
    val words = ocrLine.words.filter { it.text.isNotBlank() && it.hasUsableBox }
    if (words.isEmpty()) return@mapNotNull null
    val text = StringBuilder()
    val spans = ArrayList<TextSpan>(words.size)
    words.forEachIndexed { index, word ->
        if (index > 0) text.append(' ')
        val start = text.length
        text.append(word.text.trim())
        val b = word.bounds
        spans += TextSpan(start, text.length, PageBox(b[0], b[1], b[2], b[3]))
    }
    TextLine(page, text.toString(), spans)
}
