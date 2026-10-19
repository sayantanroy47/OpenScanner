// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad

/**
 * Where the viewfinder's picture sits inside a captured still (M1 1.3-04).
 *
 * The camera's analysis stream and its still capture share one view port, so they show the same part of the
 * world, but they are delivered differently: the analysis stream is cropped and turned upright before the
 * detector sees it, while the still is a full-sensor JPEG with a rotation tag and a crop rectangle riding
 * beside it. A quad found in the analysis frame is therefore a fraction of the *viewfinder*, and the page's
 * recipe wants a fraction of the *upright still*. This is the arithmetic between the two.
 */
object StillGeometry {
    /** A rectangle as fractions of the upright still, so it survives any resolution. */
    data class FractionRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top

        /** The viewfinder as a quad: what a page with nothing detected is cropped to. */
        fun asQuad(): Quad = Quad(
            topLeft = Point(left, top),
            topRight = Point(right, top),
            bottomRight = Point(right, bottom),
            bottomLeft = Point(left, bottom),
        )

        companion object {
            val FULL = FractionRect(0f, 0f, 1f, 1f)
        }
    }

    /**
     * The crop rectangle [cropLeft]..[cropBottom] of a raw `width x height` still, turned clockwise by
     * [rotationDegrees] to upright, as fractions of the upright still.
     */
    fun uprightViewport(
        width: Int,
        height: Int,
        cropLeft: Int,
        cropTop: Int,
        cropRight: Int,
        cropBottom: Int,
        rotationDegrees: Int,
    ): FractionRect {
        val w = width.toFloat()
        val h = height.toFloat()
        val corners = listOf(
            cropLeft / w to cropTop / h,
            cropRight / w to cropBottom / h,
        ).map { (x, y) ->
            when (((rotationDegrees % 360) + 360) % 360) {
                90 -> (1f - y) to x
                180 -> (1f - x) to (1f - y)
                270 -> y to (1f - x)
                else -> x to y
            }
        }
        return FractionRect(
            left = minOf(corners[0].first, corners[1].first).coerceIn(0f, 1f),
            top = minOf(corners[0].second, corners[1].second).coerceIn(0f, 1f),
            right = maxOf(corners[0].first, corners[1].first).coerceIn(0f, 1f),
            bottom = maxOf(corners[0].second, corners[1].second).coerceIn(0f, 1f),
        )
    }

    /** Re-expresses a quad found in the viewfinder as a quad of the upright still. */
    fun toStill(detected: Quad, viewport: FractionRect): Quad {
        fun map(p: Point) = Point(viewport.left + p.x * viewport.width, viewport.top + p.y * viewport.height)
        return Quad(
            topLeft = map(detected.topLeft),
            topRight = map(detected.topRight),
            bottomRight = map(detected.bottomRight),
            bottomLeft = map(detected.bottomLeft),
        )
    }
}
