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
     * Turns the picture clockwise by [degrees] (a multiple of 90); the page's rotation in the recipe (FR-EDT-003).
     * Lossless in effect for the viewer, but it is a decode and an encode, so a page with no rotation never calls it.
     */
    suspend fun rotate(jpeg: ByteArray, degrees: Int): WarpResult

    /** Applies the page's adjustments and colour filter (Phase 7). */
    suspend fun applyFilter(jpeg: ByteArray, filter: FilterRef, adjust: Adjustments): WarpResult

    /** Composes the page onto [pageSize]'s paper, or leaves it alone when the preset is `AUTO`. */
    suspend fun compose(jpeg: ByteArray, pageSize: PageSize): WarpResult

    /**
     * A small thumbnail for the tray and the library.
     *
     * Kept separate from the render because a thumbnail is produced once per page while a render is
     * produced whenever the recipe changes.
     */
    suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int): WarpResult
}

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
