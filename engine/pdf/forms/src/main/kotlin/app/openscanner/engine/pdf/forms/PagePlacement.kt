// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * Where a picture or a stamp goes on a page, and the overlays that draw it on every page it is applied to (M4 4.1, FR-SIG-005).
 *
 * A placement is a centre given as a fraction of the page (0 to 1 across and down), so the same place on pages of different sizes is
 * the same place on each, and a size in points that does not change from page to page. The overlays are the writer's input.
 */
data class PagePlacement(
    /** The centre across the page, from 0 at the left edge to 1 at the right edge. */
    val centreX: Float,
    /** The centre down the page, from 0 at the top edge to 1 at the bottom edge. */
    val centreY: Float,
    /** The width of the picture or the stamp, in points. */
    val widthPt: Float,
    /** The height of the picture or the stamp, in points. */
    val heightPt: Float,
) {
    init {
        require(centreX in 0f..1f && centreY in 0f..1f) { "A placement's centre is on the page" }
        require(widthPt > 0f && heightPt > 0f) { "A placement has a size" }
    }

    /** The rectangle on a page that is [pageWidth] by [pageHeight] points, in points from its top-left corner. */
    fun rectOn(pageWidth: Float, pageHeight: Float): PdfRect {
        val cx = centreX * pageWidth
        val cy = centreY * pageHeight
        return PdfRect(cx - widthPt / 2f, cy - heightPt / 2f, cx + widthPt / 2f, cy + heightPt / 2f)
    }

    companion object {
        /**
         * The placement that fits a picture, [aspect] wide over high, inside [box] (a rectangle in points on a page that is [pageWidth] by
         * [pageHeight]). The picture keeps its proportions, fills the box across or down as far as the box allows, and is centred in it, so a
         * signature never stretches to the shape of its field. A box with no area, or a page with no size, has nowhere to go: null.
         */
        fun fittingIn(box: PdfRect, aspect: Float, pageWidth: Float, pageHeight: Float): PagePlacement? {
            if (box.width <= 0f || box.height <= 0f || pageWidth <= 0f || pageHeight <= 0f) return null
            val ratio = if (aspect > 0f) aspect else 1f
            var width = box.width
            var height = width / ratio
            if (height > box.height) {
                height = box.height
                width = height * ratio
            }
            val centreX = ((box.left + box.right) / 2f / pageWidth).coerceIn(0f, 1f)
            val centreY = ((box.top + box.bottom) / 2f / pageHeight).coerceIn(0f, 1f)
            return PagePlacement(centreX, centreY, width, height)
        }
    }
}

/**
 * The overlays that draw one picture on each of [pages] at [placement]: [png] is the picture with its alpha, and [pageSizes] gives each
 * page's size in points, by page index. A page missing from [pageSizes] is skipped, so the writer never guesses a size.
 */
fun pictureOverlays(
    pages: List<Int>,
    png: ByteArray,
    placement: PagePlacement,
    pageSizes: Map<Int, Pair<Float, Float>>,
): List<PdfOverlay> = pages.mapNotNull { page ->
    val (width, height) = pageSizes[page] ?: return@mapNotNull null
    PdfImageOverlay(pageIndex = page, png = png, rect = placement.rectOn(width, height))
}

/**
 * The overlays that draw a stamp line of [text] on each of [pages], with [placement] giving the box of the line. Only printable ASCII can
 * be drawn (the standard fonts), so a [text] that is not is refused by the overlay's own check.
 */
fun textOverlays(
    pages: List<Int>,
    text: String,
    placement: PagePlacement,
    pageSizes: Map<Int, Pair<Float, Float>>,
    rgb: Int = 0,
): List<PdfOverlay> = pages.mapNotNull { page ->
    val (width, height) = pageSizes[page] ?: return@mapNotNull null
    PdfTextOverlay(pageIndex = page, text = text, rect = placement.rectOn(width, height), rgb = rgb)
}
