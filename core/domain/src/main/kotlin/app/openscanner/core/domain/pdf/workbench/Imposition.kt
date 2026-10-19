// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

/**
 * The order pages go onto printed sheets (FR-PDF-015): N-up puts several pages on one sheet, and a booklet puts pages on the two
 * faces of folded sheets so that the folded stack reads in order.
 *
 * Pages are named by their zero-based index in the source; `null` is an empty place on a sheet, which the writer leaves blank.
 */
object Imposition {
    /**
     * The sheets of an N-up layout: [columns] by [rows] pages on each sheet, read left to right then top to bottom. The last sheet
     * is padded with empty places, so every sheet has the same number of places.
     */
    fun nUp(pageCount: Int, columns: Int, rows: Int): List<List<Int?>> {
        require(pageCount >= 0) { "a page count cannot be negative" }
        require(columns in 1..MAX_GRID && rows in 1..MAX_GRID) { "an N-up sheet is 1 to $MAX_GRID pages each way" }
        val perSheet = columns * rows
        val sheets = ArrayList<List<Int?>>()
        var page = 0
        while (page < pageCount) {
            sheets += List(perSheet) { place -> (page + place).takeIf { it < pageCount } }
            page += perSheet
        }
        return sheets
    }

    /**
     * A folded booklet: each sheet has a [BookletSide] front and back, and each side has a left and a right page. The pages are
     * grouped into signatures of [pagesPerSignature] (a multiple of four; null for one signature), and each signature is ordered on
     * its own, so the folded signatures stack in reading order.
     *
     * The last signature is padded with empty places to a multiple of four. For eight pages in one signature the first sheet is
     * front 8|1 and back 2|7; the second is front 6|3 and back 4|5.
     */
    fun booklet(pageCount: Int, pagesPerSignature: Int? = null): List<BookletSheet> {
        require(pageCount >= 0) { "a page count cannot be negative" }
        val size = pagesPerSignature ?: roundUpToFour(pageCount).coerceAtLeast(MIN_SIGNATURE)
        require(size >= MIN_SIGNATURE && size % SHEET_PAGES == 0) { "a signature is a multiple of four pages, at least four" }
        if (pageCount == 0) return emptyList()
        val sheets = ArrayList<BookletSheet>()
        var base = 0
        while (base < pageCount) {
            val signature = size
            for (sheet in 0 until signature / SHEET_PAGES) {
                val lastOfSignature = base + signature - 1
                val front = BookletSide(
                    left = (lastOfSignature - 2 * sheet).valid(pageCount),
                    right = (base + 2 * sheet).valid(pageCount),
                )
                val back = BookletSide(
                    left = (base + 2 * sheet + 1).valid(pageCount),
                    right = (lastOfSignature - 2 * sheet - 1).valid(pageCount),
                )
                sheets += BookletSheet(front = front, back = back)
            }
            base += signature
        }
        return sheets
    }

    /** One printed sheet of a booklet. */
    data class BookletSheet(val front: BookletSide, val back: BookletSide)

    /** One face of a sheet: the page on its left and the page on its right, either of which may be empty. */
    data class BookletSide(val left: Int?, val right: Int?)

    private fun Int.valid(pageCount: Int): Int? = takeIf { it in 0 until pageCount }

    private fun roundUpToFour(count: Int): Int = (count + SHEET_PAGES - 1) / SHEET_PAGES * SHEET_PAGES

    /** The most pages an N-up sheet carries in either direction. */
    const val MAX_GRID = 8

    /** A booklet sheet carries four pages: two on each face. */
    const val SHEET_PAGES = 4

    /** The smallest signature: one folded sheet. */
    const val MIN_SIGNATURE = 4
}
