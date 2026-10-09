// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.book

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Book mode (FR-CAP-015).
 *
 * Two things make a book different from a stack of pages, and this mode handles both.
 *
 * **One photograph is two pages.** A spread captured as a single frame is useless as a reading record:
 * the pages have to be separated, and the honest way is two crops of one capture rather than two files.
 * The mode asks the camera for a second page, then gives each of the pair its own crop. Nothing is
 * written over: if the split is wrong the user has two pages with wrong crops, both recoverable on the
 * review screen, rather than one corrupted file.
 *
 * **Reading order is not capture order.** A right-to-left book - Arabic, Hebrew, Japanese manga - has
 * its first page on the right of a spread, so the pair's order has to be reversed after splitting.
 * [RtlBookCaptureMode] is that variant, and it is a separate mode rather than a setting because the
 * direction is a property of the book, not of the app, and a user photographing a manga should not have
 * to find a switch.
 *
 * **Where the spread is cut.** Not at the frame's middle: a person framing a spread by eye is rarely centred on the
 * spine, and a few percent of error puts a column of the other page at the edge of a crop. The [GutterFinder] looks
 * for the shaded valley of the binding in the picture just taken, and the cut goes there. When it finds nothing clear
 * - a flat scan of a pamphlet, a spread with no shading - the cut is the middle, as it was before. The crop's gutter
 * margin is the other number worth explaining: a hardback's pages curve into the spine, so [GUTTER_FRACTION] trims a
 * little from each side of the join, which is what keeps the neighbouring page's edge out of the crop.
 */
open class BookCaptureMode(
    private val rightToLeft: Boolean,
) : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = if (rightToLeft) MODE_ID_RTL else MODE_ID,
            titleKey = if (rightToLeft) {
                "os_capture_book_capture_mode_book_rtl"
            } else {
                "os_capture_book_capture_mode_book"
            },
            defaultFilterId = FilterIds.MAGIC_COLOR,
            defaultDocType = DocumentType.BOOK,
            sourceMode = SourceMode.BOOK,
        ),
        // A book is turned page by page with the phone on a stand (M1 1.17-02).
        pageTurnCapture = true,
    ) {
    /**
     * Splits the captured spread into two pages.
     *
     * Returns true so the camera keeps the capture. The mode does its work here rather than in
     * [onSessionFinished] because the split belongs to the page the user just took: doing it at the end
     * would mean the tray shows one page for a spread until the session ends, which reads as a bug.
     */
    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        val spread = context.lastPageId()
        val pages = context.pageIds()
        val spreadIndex = pages.indexOf(spread)
        if (spreadIndex < 0) return true

        // The left page keeps the original capture; the right page is a new one, because splitting by
        // crop needs two pages to crop and a page's crop is its own.
        val right = context.duplicatePage(spread) ?: return true
        val ordered = pages.toMutableList().apply { add(spreadIndex + 1, right) }
        context.reorderPages(ordered)

        val gutter = context.lumaOf(spread, LOOK_EDGE_PX)?.let(GutterFinder::find) ?: GutterFinder.GUESS
        val leftQuad = halfQuad(Half.LEFT, gutter.fraction)
        val rightQuad = halfQuad(Half.RIGHT, gutter.fraction)
        if (rightToLeft) {
            // The first page of a right-to-left book is the one on the right of the spread, so the page that is first
            // in the order takes the right half and the copy after it takes the left. (An earlier version also
            // moved the copy in front, which put the pages back in left-to-right order.)
            context.setCrop(spread, rightQuad)
            context.setCrop(right, leftQuad)
        } else {
            context.setCrop(spread, leftQuad)
            context.setCrop(right, rightQuad)
        }

        context.setFilter(spread, FilterIds.MAGIC_COLOR)
        context.setFilter(right, FilterIds.MAGIC_COLOR)
        // A page of an open book is curved and held by thumbs: both clean-ups are on by default, and the person can switch
        // either off in review (M1 1.17). Each decides for itself that there is nothing to do, so a flat page is left alone.
        context.setRecipeOps(spread, DEFAULT_OPS)
        context.setRecipeOps(right, DEFAULT_OPS)
        context.setDocumentType(DocumentType.BOOK, confidence = null)
        return true
    }

    /** The crop for one half of a spread, with the gutter trimmed from the join. */
    private fun halfQuad(half: Half, gutter: Float): Quad {
        val left = if (half == Half.LEFT) 0f else gutter + GUTTER_FRACTION
        val right = if (half == Half.LEFT) gutter - GUTTER_FRACTION else 1f
        // Full height: the page's top and bottom are the frame's, because the user has already framed
        // the spread. The detector's own quad, when one was used, is the *spread's* quad and applying
        // it to each half would crop each page twice.
        return Quad(
            topLeft = Point(left, 0f),
            topRight = Point(right, 0f),
            bottomRight = Point(right, 1f),
            bottomLeft = Point(left, 1f),
        )
    }

    private enum class Half { LEFT, RIGHT }

    companion object {
        const val MODE_ID = "book"
        const val MODE_ID_RTL = "book_rtl"

        /** Straighten the lines (found from the text) and take the fingers out of the margins. */
        private val DEFAULT_OPS = listOf(
            RecipeOp(RecipeOpIds.DEWARP, version = 1, parameters = mapOf("mode" to "auto")),
            RecipeOp(RecipeOpIds.FINGER_REMOVAL, version = 1),
        )

        /**
         * How much of the join to trim from each half.
         *
         * A hardback's pages curve into the spine, so the frame's middle is not the text's middle. Two
         * percent is enough to drop the neighbouring page's edge without eating a character.
         */
        const val GUTTER_FRACTION = 0.02f

        /** The size the spread is looked at in: the spine is a wide feature and needs no more detail than this. */
        private const val LOOK_EDGE_PX = 640
    }
}

/** The left-to-right book mode. */
class LtrBookCaptureMode : BookCaptureMode(rightToLeft = false)

/** The right-to-left book mode, for Arabic, Hebrew and manga. */
class RtlBookCaptureMode : BookCaptureMode(rightToLeft = true)

/** The modes as values, for the registry the app builds. */
val bookCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = LtrBookCaptureMode()
val bookRtlCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = RtlBookCaptureMode()
