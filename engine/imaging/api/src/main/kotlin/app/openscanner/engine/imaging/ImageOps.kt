// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.Quad

/**
 * What the imaging path must do (ARD 8), in one interface.
 *
 * The operations are the ones the recipe records, so a render is a pure function of
 * `(original bytes, recipe, engine version)`. That is what makes the non-destructive model work:
 * nothing here mutates a file, and the cache key is the recipe's own hash (ARD 7.4).
 */
interface ImageOps {
    /** The engine's version, part of every render cache key (ARD 7.4). */
    val engineVersion: String

    /**
     * Straightens [jpeg] into the quad's rectangle.
     *
     * @param outWidthPx the requested output width; an implementation may produce a different size
     *   when the page's aspect ratio makes that impossible, and reports what it produced.
     */
    suspend fun warp(jpeg: ByteArray, quad: Quad, outWidthPx: Int): WarpResult

    /**
     * Looks at the page at a small size and reports what an automatic enhancement needs to decide (M1 1.6-03): the
     * luminance plane for the histogram, and the two chroma planes for "does this page have colour in it".
     */
    suspend fun analyse(jpeg: ByteArray): PageAnalysis

    /**
     * Turns the picture clockwise by [degrees] (a multiple of 90); the page's rotation in the recipe (FR-EDT-003).
     * Lossless in effect for the viewer, but it is a decode and an encode, so a page with no rotation never calls it.
     */
    suspend fun rotate(jpeg: ByteArray, degrees: Int): WarpResult

    /**
     * Turns the picture by a small angle, [degrees] clockwise, keeping its size; the corners the turn uncovers are paper
     * white. This is the deskew (FR-EDT-003), not the quarter turn, which is [rotate].
     */
    suspend fun straighten(jpeg: ByteArray, degrees: Float): WarpResult

    /** Applies the page's adjustments and colour filter (Phase 7). */
    suspend fun applyFilter(jpeg: ByteArray, filter: FilterRef, adjust: Adjustments): WarpResult

    /** Composes the page onto [pageSize]'s paper, or leaves it alone when the preset is `AUTO`. */
    suspend fun compose(jpeg: ByteArray, pageSize: PageSize): WarpResult

    /**
     * Lays [pieces] onto a white sheet of [widthPx] x [heightPx], each stretched to its own rectangle (M1 1.7-03).
     * The sheet is the page: nothing here knows what the pieces are, only where each one goes.
     */
    suspend fun composeSheet(widthPx: Int, heightPx: Int, pieces: List<SheetPiece>): WarpResult

    /**
     * A small thumbnail for the tray and the library.
     *
     * Kept separate from the render because a thumbnail is produced once per page while a render is
     * produced whenever the recipe changes.
     */
    suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int): WarpResult
}

/** One picture and the rectangle of the sheet it fills, in the sheet's pixels. */
class SheetPiece(
    val jpeg: ByteArray,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

/** The bytes an imaging operation produced, with the size it actually made. */
class WarpResult(
    val jpeg: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WarpResult) return false
        return jpeg.contentEquals(other.jpeg) &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx
    }

    override fun hashCode(): Int {
        var result = jpeg.contentHashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        return result
    }
}

/** A small picture of a page, split into the planes an automatic enhancement reads. */
class PageAnalysis(
    val width: Int,
    val height: Int,
    /** One byte of luminance per pixel, row-major, `width * height` long. */
    val luminance: ByteArray,
    /** Blue-difference chroma, 128 for neutral, one per pixel. */
    val uChroma: ByteArray,
    /** Red-difference chroma, 128 for neutral, one per pixel. */
    val vChroma: ByteArray,
)
