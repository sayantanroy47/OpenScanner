// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfBookmark

/** One page of a PDF in its new place: which page of the file it is, and the rotation it is shown at (0, 90, 180 or 270). */
data class OutputPage(val sourceIndex: Int, val rotation: Int)

/** Rotation in whole quarter turns, kept to the four values a page can show. */
object PageRotation {
    val VALUES: Set<Int> = setOf(0, 90, 180, 270)

    /** [current] turned by [quarterTurns] clockwise quarter turns, normalised to 0 to 359. */
    fun turn(current: Int, quarterTurns: Int): Int = (((current + quarterTurns * QUARTER) % FULL) + FULL) % FULL

    const val QUARTER = 90
    const val FULL = 360
}

/**
 * The rules for editing an existing PDF's pages (FR-PDF-001).
 *
 * The page list an edit produces is the whole list of pages the file should keep, in order. A page left out of it is
 * removed; a page listed twice is refused, because a PDF page is one object and cannot appear twice in its own file.
 */
object PagePlan {
    /** Whether [pages] is a usable edit of a [pageCount]-page file: not empty, every index in range and used once, every rotation valid. */
    fun isValid(pageCount: Int, pages: List<OutputPage>): Boolean {
        if (pages.isEmpty()) return false
        if (pages.any { it.sourceIndex !in 0 until pageCount || it.rotation !in PageRotation.VALUES }) return false
        return pages.map { it.sourceIndex }.distinct().size == pages.size
    }

    /** The pages of a [pageCount]-page file that [pages] leaves out. */
    fun removed(pageCount: Int, pages: List<OutputPage>): Set<Int> =
        (0 until pageCount).toSet() - pages.map { it.sourceIndex }.toSet()

    /**
     * Whether the edit can be saved as an incremental update (FR-PDF-008): only the page tree and the rotated pages change, so
     * the file grows by those changes alone. It cannot when a removed page is still the target of a bookmark, because the
     * bookmark would then open nothing; such an edit is written as a new file instead, with the bookmark dropped.
     */
    fun canSaveIncrementally(removed: Set<Int>, bookmarks: List<PdfBookmark>): Boolean =
        bookmarks.none { it.pageIndex in removed }

    /** The new index of every kept page, keyed by its index in the file. */
    fun newIndexOf(pages: List<OutputPage>): Map<Int, Int> = pages.withIndex().associate { (position, page) -> page.sourceIndex to position }
}
