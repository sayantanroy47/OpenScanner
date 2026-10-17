// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

/**
 * A place in flowed text where an outline entry starts (FR-CNV-011): a chapter of a book, or a section heading of an FB2 file.
 *
 * [offset] is the character of the text where the entry's text begins, and [depth] is its level below the top of the outline (0 for
 * a chapter, 1 for a section inside it, and so on).
 */
data class FlowMark(val title: String, val offset: Int, val depth: Int)

/** An outline entry placed on a page: [pageIndex] is zero-based, the page the entry's text starts on. */
data class FlowPageMark(val title: String, val pageIndex: Int, val depth: Int)

/** Flowed text with the outline entries that start in it, in reading order. [marks] is empty when the source has no outline. */
class FlowContent(val text: CharSequence, val marks: List<FlowMark> = emptyList())

/**
 * The entries in [marks] placed on the pages [pages], where [lineOf] gives the layout line each character offset falls on.
 *
 * An entry takes the page its line is on. Depths are kept to what an outline can show: the first entry is at depth 0, and no entry is
 * more than one level below the one before it, so an outline never has a gap in its levels. Entries stay in reading order.
 */
internal fun pageMarks(marks: List<FlowMark>, lineOf: (Int) -> Int, pages: List<IntRange>): List<FlowPageMark> {
    val out = ArrayList<FlowPageMark>(marks.size)
    var previousDepth = -1
    for (mark in marks) {
        val depth = mark.depth.coerceIn(0, previousDepth + 1)
        out += FlowPageMark(mark.title, pageOfLine(pages, lineOf(mark.offset)), depth)
        previousDepth = depth
    }
    return out
}

/**
 * The index of the page that holds [line], given the pages as line ranges in order. A line past the last page is on the last page, and
 * an empty set of pages is page 0, so every entry has a page.
 */
internal fun pageOfLine(pages: List<IntRange>, line: Int): Int {
    if (pages.isEmpty()) return 0
    val index = pages.indexOfFirst { !it.isEmpty() && line <= it.last }
    return if (index >= 0) index else pages.lastIndex
}
