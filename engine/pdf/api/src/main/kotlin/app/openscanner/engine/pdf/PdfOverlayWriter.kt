// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.engine.pdf.viewer.PdfRect
import java.io.File

/**
 * Writes pictures onto the pages of an existing PDF (M3 3.4, FR-SIG-004: finalising placed signatures).
 *
 * The writer never edits the file in place. It works on a copy, and replaces the original with the copy only when every
 * picture went in and the save succeeded. A failure at any step leaves the original exactly as it was.
 */
interface PdfOverlayWriter {
    /**
     * Draws each of [overlays] on its page of [source], saved as an incremental update so the document's earlier content and
     * history stay in the file. Throws [PdfWriteException] when the document cannot be written; [source] is then unchanged.
     */
    suspend fun apply(source: File, overlays: List<PdfOverlay>)
}

/**
 * Something drawn on one page of a PDF: a picture ([PdfImageOverlay]), filled vector shapes ([PdfPathOverlay]) or a line of text
 * ([PdfTextOverlay]).
 */
sealed interface PdfOverlay {
    val pageIndex: Int
    val rect: PdfRect
    val rotationDegrees: Float
}

/**
 * Filled vector shapes on one page: a drawn signature, kept as paths so it stays sharp at any zoom (A12a-011).
 *
 * Each polygon in [polygons] is one shape, as a flat array of x and y pairs with at least three points. Its points are in the unit
 * square of [rect]: x runs 0 to 1 across the rectangle and y 0 to 1 down, from its top-left corner, so the shapes scale and turn with the
 * rectangle exactly as a [PdfImageOverlay] picture does. [rect] is in points from the page's top-left corner and [rotationDegrees] turns it
 * about its centre, clockwise. The shapes are filled in [rgb] (0xRRGGBB) with the non-zero winding rule, so shapes that overlap stay solid.
 */
class PdfPathOverlay(
    override val pageIndex: Int,
    val polygons: List<FloatArray>,
    override val rect: PdfRect,
    override val rotationDegrees: Float = 0f,
    val rgb: Int = 0,
) : PdfOverlay {
    init {
        require(pageIndex >= 0) { "A page index is never negative, got $pageIndex" }
        require(polygons.isNotEmpty()) { "A path overlay needs at least one shape" }
        require(polygons.all { it.size >= MIN_POINTS * 2 && it.size % 2 == 0 && it.all { value -> value.isFinite() } }) {
            "Each shape is at least three points, with finite coordinates"
        }
        require(!rect.isEmpty) { "A path overlay needs a rectangle with area" }
        require(rotationDegrees.isFinite()) { "A rotation is a finite number of degrees" }
        require(rgb in 0..RGB_MASK) { "A colour is 0xRRGGBB" }
    }

    private companion object {
        const val MIN_POINTS = 3
        const val RGB_MASK = 0xFFFFFF
    }
}

/**
 * One line of text drawn on a page, in Helvetica (one of the PDF's standard fonts, so no font is embedded). [text] must be printable
 * ASCII, which is what the date stamps are made of. The text is laid out in [rect] (in points from the page's top-left corner): it
 * starts at the rectangle's left edge, sits on a baseline near its bottom, and is sized to the rectangle's height. [rgb] is the
 * colour, 0xRRGGBB.
 */
class PdfTextOverlay(
    override val pageIndex: Int,
    val text: String,
    override val rect: PdfRect,
    override val rotationDegrees: Float = 0f,
    val rgb: Int = 0,
) : PdfOverlay {
    init {
        require(pageIndex >= 0) { "A page index is never negative, got $pageIndex" }
        require(text.isNotEmpty() && text.all { it in ' '..'~' }) { "A text overlay is printable ASCII, got \"$text\"" }
        require(!rect.isEmpty) { "A text overlay needs a rectangle with area" }
        require(rotationDegrees.isFinite()) { "A rotation is a finite number of degrees" }
        require(rgb in 0..RGB_MASK) { "A colour is 0xRRGGBB" }
    }

    private companion object {
        const val RGB_MASK = 0xFFFFFF
    }
}

/**
 * One picture to draw on one page.
 *
 * [png] is the picture with its alpha, so a transparent background stays transparent on the page. [rect] is where it goes, in
 * points from the top-left corner of the page's visible box, and [rotationDegrees] turns it about the rectangle's centre,
 * clockwise as the screen shows it.
 */
class PdfImageOverlay(
    override val pageIndex: Int,
    val png: ByteArray,
    override val rect: PdfRect,
    override val rotationDegrees: Float = 0f,
) : PdfOverlay {
    init {
        require(pageIndex >= 0) { "A page index is never negative, got $pageIndex" }
        require(png.isNotEmpty()) { "An overlay needs picture bytes" }
        require(!rect.isEmpty) { "An overlay needs a rectangle with area" }
        require(rotationDegrees.isFinite()) { "A rotation is a finite number of degrees" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PdfImageOverlay) return false
        return pageIndex == other.pageIndex &&
            png.contentEquals(other.png) &&
            rect == other.rect &&
            rotationDegrees == other.rotationDegrees
    }

    override fun hashCode(): Int {
        var result = pageIndex
        result = 31 * result + png.contentHashCode()
        result = 31 * result + rect.hashCode()
        result = 31 * result + rotationDegrees.hashCode()
        return result
    }
}

/** Why the document could not be written. The message is for the developer's log, not for the screen. */
class PdfWriteException(message: String) : Exception(message)
