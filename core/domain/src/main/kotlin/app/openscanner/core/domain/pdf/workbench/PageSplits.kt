// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

/** One part of a page: the column and row it is in, of a grid of [columns] by [rows] equal parts. */
data class PageCell(val column: Int, val row: Int, val columns: Int, val rows: Int) {
    /** The rectangle of this part inside [page], in the same user space. */
    fun boxIn(page: Box): Box {
        val w = page.width / columns
        val h = page.height / rows
        val x0 = page.x0 + column * w
        val y0 = page.y0 + (rows - 1 - row) * h
        return Box(x0, y0, x0 + w, y0 + h)
    }
}

/** What happens to the separator page when a document is cut at one. */
enum class BreakPage {
    /** The separator is a divider only and is left out of every part. */
    DROP,

    /** The separator opens the part that follows it, so a cover sheet travels with its document. */
    KEEP_WITH_NEXT,
}

/**
 * Splits pages into parts (FR-PDF-011): book spreads in halves, pages in a grid, a document at separator sheets, and the removal
 * of blank pages. The splits that cut a page (halves and grids) return the part's region, and the writer turns that region into the
 * page's crop box, so the result stays a vector page with the rest of the sheet still in the file.
 */
object PageSplits {
    /**
     * The parts of a page cut into [columns] by [rows], in reading order: left to right then top to bottom, or right to left
     * when [rightToLeft] is set (a book in a right-to-left script). A book spread is `grid(columns = 2, rows = 1)`.
     */
    fun grid(columns: Int, rows: Int, rightToLeft: Boolean = false): List<PageCell> {
        require(columns in 1..MAX_PARTS && rows in 1..MAX_PARTS) { "a grid is 1 to $MAX_PARTS parts each way" }
        val cells = ArrayList<PageCell>(columns * rows)
        for (row in 0 until rows) {
            for (position in 0 until columns) {
                val column = if (rightToLeft) columns - 1 - position else position
                cells += PageCell(column = column, row = row, columns = columns, rows = rows)
            }
        }
        return cells
    }

    /**
     * Cuts [pages] into sections at the pages [isBreak] names. A section is the run of pages between two breaks; a break that opens
     * or closes the document, or two breaks in a row, leaves no empty section behind. [breakPage] says whether a break itself is
     * kept, and where.
     */
    fun <T> atBreaks(pages: List<T>, breakPage: BreakPage, isBreak: (T) -> Boolean): List<List<T>> {
        val keep = breakPage == BreakPage.KEEP_WITH_NEXT
        val sections = ArrayList<List<T>>()
        // The section being built. When breaks are kept, it may hold only breaks until its first body page arrives.
        var current = ArrayList<T>()
        var hasBody = false
        for (page in pages) {
            if (isBreak(page)) {
                if (hasBody) sections += current
                if (hasBody || !keep) {
                    current = if (keep) arrayListOf(page) else ArrayList()
                } else {
                    current.add(page)
                }
                hasBody = false
            } else {
                current.add(page)
                hasBody = true
            }
        }
        // A trailing break with nothing after it is kept as a section of its own when breaks are kept, so no page is lost.
        if (hasBody || (keep && current.isNotEmpty())) sections += current
        return sections
    }

    /** [pages] without the ones [isBlank] names, in their order. */
    fun <T> withoutBlanks(pages: List<T>, isBlank: (T) -> Boolean): List<T> = pages.filterNot(isBlank)

    /** The largest number of parts a page is cut into either way. */
    const val MAX_PARTS = 8
}
