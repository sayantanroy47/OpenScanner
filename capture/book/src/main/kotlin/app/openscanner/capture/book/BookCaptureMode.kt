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
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Book mode (FR-CAP-015).
 *
 * Two things make a book different from a stack of pages, and this mode handles both.
 *
 * **One photograph is two pages.** A spread captured as a single frame is useless as a reading record:
 * the pages have to be separated, and the honest way is two crops of one capture rather than two files.
 * The mode copies the spread into a second page (`duplicatePage`), then gives each of the pair its own
 * crop. Nothing is written over: if the split is wrong the user has two pages with wrong crops, both
 * recoverable on the review screen, rather than one corrupted file.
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
    /** The halves are cut at the gutter from the whole frame, so the crop check's outline would never be used (A1-013). */
    override val cutsOwnCrop: Boolean get() = true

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

        // The spread is split inside the part of the picture the person framed (the camera's crop for this shot), not across
        // the whole sensor picture: on a tall screen the viewfinder shows only the middle of it, and the halves took in a
        // strip of desk on each side that nobody saw.
        val frame = Frame.of(context.cropOf(spread))
        // The finder reads the picture's columns, so it runs off the thread that took the shot.
        val gutter = context.lumaOf(spread, LOOK_EDGE_PX)
            ?.let { look -> withContext(Dispatchers.Default) { GutterFinder.find(frame.cut(look)) } }
            ?: GutterFinder.GUESS
        val leftQuad = halfQuad(Half.LEFT, gutter.fraction, frame)
        val rightQuad = halfQuad(Half.RIGHT, gutter.fraction, frame)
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

    /**
     * The crop for one half of a spread, with the gutter trimmed from the join. [gutter] and the trim are fractions of
     * [frame]'s width; the result is in fractions of the whole picture.
     */
    private fun halfQuad(half: Half, gutter: Float, frame: Frame): Quad {
        val left = if (half == Half.LEFT) 0f else gutter + GUTTER_FRACTION
        val right = if (half == Half.LEFT) gutter - GUTTER_FRACTION else 1f
        // Full height of the frame: the page's top and bottom are the frame's, because the user has already framed
        // the spread. The detector's own quad, when one was used, is the *spread's* quad and applying
        // it to each half would crop each page twice.
        val x0 = frame.left + left * frame.width
        val x1 = frame.left + right * frame.width
        return Quad(
            topLeft = Point(x0, frame.top),
            topRight = Point(x1, frame.top),
            bottomRight = Point(x1, frame.bottom),
            bottomLeft = Point(x0, frame.bottom),
        )
    }

    private enum class Half { LEFT, RIGHT }

    /** The box, as fractions of the picture, that the spread is split inside: the shot's crop, or the whole picture. */
    internal class Frame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left

        /** [look], a picture of the whole shot, cut to this box; [look] itself when the box is the whole picture or too small. */
        fun cut(look: LumaImage): LumaImage {
            val x0 = (left * look.width).toInt().coerceIn(0, look.width - 1)
            val y0 = (top * look.height).toInt().coerceIn(0, look.height - 1)
            val x1 = kotlin.math.ceil(right * look.width).toInt().coerceIn(x0 + 1, look.width)
            val y1 = kotlin.math.ceil(bottom * look.height).toInt().coerceIn(y0 + 1, look.height)
            if (x0 == 0 && y0 == 0 && x1 == look.width && y1 == look.height) return look
            val w = x1 - x0
            val h = y1 - y0
            if (w < MIN_LOOK_PX || h < MIN_LOOK_PX) return look
            val out = ByteArray(w * h)
            for (y in 0 until h) {
                System.arraycopy(look.luminance, (y0 + y) * look.width + x0, out, y * w, w)
            }
            return LumaImage(w, h, out)
        }

        companion object {
            private const val MIN_LOOK_PX = 16

            /** The axis-aligned box round [crop], kept inside the picture; the whole picture when there is none or it is empty. */
            fun of(crop: Quad?): Frame {
                val points = crop?.points ?: return Frame(0f, 0f, 1f, 1f)
                val left = points.minOf { it.x }.coerceIn(0f, 1f)
                val top = points.minOf { it.y }.coerceIn(0f, 1f)
                val right = points.maxOf { it.x }.coerceIn(0f, 1f)
                val bottom = points.maxOf { it.y }.coerceIn(0f, 1f)
                if (right - left < MIN_SHARE || bottom - top < MIN_SHARE) return Frame(0f, 0f, 1f, 1f)
                return Frame(left, top, right, bottom)
            }

            /** A crop narrower than this share of the picture is not a frame to split in. */
            private const val MIN_SHARE = 0.1f
        }
    }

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
