// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** How much bigger the loupe shows the page than the screen does (FR-FRM-002). */
internal const val LOUPE_MAGNIFICATION: Float = 2.5f

/**
 * The loupe on screen: its centre in screen pixels, and the region it shows once drawn ([image] is null until the first render is ready,
 * and then keeps the last one while a new render is on its way).
 */
data class FillLoupeUi(
    val screenX: Float,
    val screenY: Float,
    val image: Bitmap? = null,
)

/**
 * What the screen asks of the loupe while a finger is down after a long press (FR-FRM-002): the page point under the finger, where the
 * finger is on screen, the scale the page is shown at and the loupe's diameter in pixels. [render] is true when the region under the
 * finger must be drawn again; false when the finger has moved so little that only the loupe itself moves.
 */
data class LoupeRequest(
    val page: Int,
    val pageX: Float,
    val pageY: Float,
    val screenX: Float,
    val screenY: Float,
    val pixelsPerPoint: Float,
    val diameterPx: Int,
    val render: Boolean,
)

/**
 * Decides when the loupe draws again (FR-FRM-002): a region is drawn at the first point and then only once the finger has moved more
 * than [thresholdPx] from the point the last region was drawn at. Smaller moves are measured from that same point, so a slow drift
 * still draws again once it has gone far enough.
 */
internal class LoupeThrottle(private val thresholdPx: Float) {
    private var lastX: Float? = null
    private var lastY: Float? = null

    /** True when a region must be drawn for the finger at ([x], [y]); the point is then the one later moves are measured from. */
    fun shouldRender(x: Float, y: Float): Boolean {
        val fromX = lastX
        val fromY = lastY
        if (fromX != null && fromY != null) {
            val dx = x - fromX
            val dy = y - fromY
            if (dx * dx + dy * dy <= thresholdPx * thresholdPx) return false
        }
        lastX = x
        lastY = y
        return true
    }

    /** Forgets the last point, so the next call draws. */
    fun reset() {
        lastX = null
        lastY = null
    }
}

/**
 * Where the loupe's top-left corner goes, in screen pixels, for a finger at ([fingerX], [fingerY]): centred on the finger and hanging
 * [gapPx] above it, so the finger does not cover it. A finger so near the top of the screen that the loupe would be cut off goes below
 * it instead.
 */
internal fun loupeOrigin(fingerX: Float, fingerY: Float, diameterPx: Int, gapPx: Int): Pair<Int, Int> {
    val left = (fingerX - diameterPx / 2f).roundToInt()
    val above = (fingerY - diameterPx - gapPx).roundToInt()
    val top = if (above < 0) (fingerY + gapPx).roundToInt() else above
    return left to top
}

/** The region the loupe shows, as a render of the page (FR-FRM-002: drawn sharply at a higher scale than the screen's). */
internal object LoupeRegion {
    /** The pixels per point the loupe's region is drawn at: the screen's scale times [LOUPE_MAGNIFICATION]. */
    fun renderScale(pixelsPerPoint: Float): Float = pixelsPerPoint * LOUPE_MAGNIFICATION

    /**
     * The tile that draws the square of [page] centred on the point ([pointX], [pointY]), in points, at [renderScale]. The square is kept
     * inside the page when the point is near an edge, so the render never asks for a part of the page that is not there.
     */
    fun tileFor(
        page: Int,
        pointX: Float,
        pointY: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        pixelsPerPoint: Float,
        diameterPx: Int,
    ): TileRequest {
        val scale = renderScale(pixelsPerPoint)
        // A page smaller than the loupe at this scale still has room for the square: the square then sits in its top-left corner.
        val pageWidthPx = max(diameterPx, ceil(pageWidthPt * scale).toInt())
        val pageHeightPx = max(diameterPx, ceil(pageHeightPt * scale).toInt())
        val left = (pointX * scale - diameterPx / 2f).roundToInt().coerceIn(0, pageWidthPx - diameterPx)
        val top = (pointY * scale - diameterPx / 2f).roundToInt().coerceIn(0, pageHeightPx - diameterPx)
        return TileRequest(page = page, scale = scale, left = left, top = top, width = diameterPx, height = diameterPx)
    }
}
