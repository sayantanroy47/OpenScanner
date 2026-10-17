// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.PdfBookmark

/**
 * One page of a result, in its new place.
 *
 * [sourceIndex] is the page in its file, or [BLANK_PAGE_INDEX] for a blank page. [document] names the library document the page
 * comes from when it was inserted from another PDF; null means the document being edited. [rotation] is the rotation it shows.
 */
data class OutputPage(val sourceIndex: Int, val rotation: Int, val document: DocumentId? = null) {
    /** A blank page: nothing to copy, only a place in the order. */
    val isBlank: Boolean get() = sourceIndex == BLANK_PAGE_INDEX

    /** A page of the document being edited, which is what an in-place edit can keep. */
    val isOwn: Boolean get() = document == null && !isBlank
}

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
 * The page list an edit produces is the whole list of pages the result should have, in order. A page that is listed twice is
 * written twice (a duplicate), and a blank page or a page from another document can be listed too; only a save in place is
 * limited to the document's own pages, each kept once.
 */
object PagePlan {
    /**
     * Whether [pages] is a usable result for a [pageCount]-page document: not empty, every own page in range, every rotation a
     * quarter turn. Blank pages and pages from other documents are checked when they are written, not here.
     */
    fun isValid(pageCount: Int, pages: List<OutputPage>): Boolean {
        if (pages.isEmpty()) return false
        return pages.all { page ->
            page.rotation in PageRotation.VALUES &&
                (page.isBlank || page.document != null || page.sourceIndex in 0 until pageCount)
        }
    }

    /** The pages of a [pageCount]-page file that [pages] leaves out. */
    fun removed(pageCount: Int, pages: List<OutputPage>): Set<Int> =
        (0 until pageCount).toSet() - pages.filter { it.isOwn }.map { it.sourceIndex }.toSet()

    /**
     * Whether the result can be saved in place (FR-PDF-008): every page is one of the document's own, each kept once, so that only
     * the page tree and the rotated pages change and the file grows by those changes alone.
     */
    fun isInPlaceResult(pages: List<OutputPage>): Boolean =
        pages.all { it.isOwn } && pages.map { it.sourceIndex }.distinct().size == pages.size

    /**
     * Whether the edit can be saved as an incremental update (FR-PDF-008): it is an in-place result, and no removed page is the
     * target of a bookmark. A removed page that a bookmark opens would leave the bookmark opening nothing; such an edit is written as
     * a new file instead, with that bookmark dropped.
     */
    fun canSaveIncrementally(removed: Set<Int>, bookmarks: List<PdfBookmark>): Boolean =
        bookmarks.none { it.pageIndex in removed }

    /** The new index of every kept page, keyed by its index in the file. */
    fun newIndexOf(pages: List<OutputPage>): Map<Int, Int> = pages.withIndex().associate { (position, page) -> page.sourceIndex to position }

    /**
     * Where each of the document's own pages first appears in the result, keyed by its index in the file. A page that appears twice
     * keeps its first place for bookmarks; blank pages and pages from other documents are left out.
     */
    fun ownPositions(pages: List<OutputPage>): Map<Int, Int> =
        pages.withIndex().reversed().filter { it.value.isOwn }.associate { it.value.sourceIndex to it.index }
}
