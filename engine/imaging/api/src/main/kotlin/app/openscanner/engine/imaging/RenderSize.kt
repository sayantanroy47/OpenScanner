// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How large a straightened page is drawn (A2-D04): at the page's own resolution in the photograph, never enlarged.
 *
 * A fixed 2,480-pixel width enlarged most pages 1.1 to 2.5 times (a page fills only part of a photograph), which adds no
 * detail and only makes the file larger and the print softer, and it gave an A4 page held sideways 212 dpi against 300
 * for one held upright. Now the page is drawn as wide as it measures where it was best resolved, and only made smaller,
 * never larger: to [maxShortEdgePx] on its short edge, which keeps an A4 page within 2,480 by 3,508 (300 dpi) whichever
 * way it was held, while a long receipt keeps its width and is held to the warp's pixel budget instead.
 */
object RenderSize {
    /** The short edge of an A4 page at 300 dpi: the most a page is drawn at. */
    const val MAX_SHORT_EDGE = 2480

    /** The smallest side a straightened page is given. */
    const val MIN_EDGE = 32

    /**
     * Width and height, in pixels, of the straightened page.
     *
     * @param measuredWidth the page's width in the decoded photograph (the mean of its top and bottom sides)
     * @param measuredHeight its height there (the mean of its left and right sides)
     * @param aspect its true width over height ([PerspectiveGeometry.estimateAspect])
     * @param scale the share of a full render wanted (a review preview asks for less than 1)
     */
    fun native(
        measuredWidth: Float,
        measuredHeight: Float,
        aspect: Float,
        maxShortEdgePx: Int = MAX_SHORT_EDGE,
        scale: Float = 1f,
    ): Pair<Int, Int> {
        val shape = if (aspect.isFinite() && aspect > 0f) aspect else measuredWidth / max(1f, measuredHeight)
        // The direction the photograph resolved best sets the size: a page seen at a slant is foreshortened one way only.
        var width = max(measuredWidth, measuredHeight * shape)
        var height = width / shape
        val short = min(width, height)
        if (short > maxShortEdgePx) {
            width *= maxShortEdgePx / short
            height *= maxShortEdgePx / short
        }
        val w = (width * scale).roundToInt().coerceAtLeast(MIN_EDGE)
        val h = (height * scale).roundToInt().coerceAtLeast(MIN_EDGE)
        return w to h
    }
}
