// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.hypot

/**
 * Steadies the outline drawn over the viewfinder (M1 1.3-03).
 *
 * A detector's answer jitters by a pixel or two from frame to frame, which on screen reads as a trembling
 * outline. An exponential moving average removes that, with two exceptions that matter more than the
 * average itself:
 *
 * - **A jump is not smoothed.** When the page moves a long way between two frames (the user swung the phone to
 *   a new page) an average would drag the outline across the screen behind it. Beyond [jumpThreshold] the
 *   new quad replaces the old at once.
 * - **A loss is not shown immediately.** A single missed frame would make the outline blink, so the last quad
 *   is held for [holdFrames] frames before the outline goes away.
 */
class QuadSmoother(
    /** Weight of the new quad, 0-1. Higher follows faster and shakes more. */
    private val alpha: Float = 0.45f,
    /** Distance, as a fraction of the frame diagonal, beyond which the outline snaps rather than glides. */
    private val jumpThreshold: Float = 0.12f,
    private val holdFrames: Int = 4,
) {
    private var current: Quad? = null
    private var missed = 0

    /** Feeds the next detection (null for "no page this frame") and returns what to draw. */
    fun update(detected: Quad?): Quad? {
        if (detected == null) {
            missed++
            if (missed > holdFrames) current = null
            return current
        }
        missed = 0
        val previous = current
        current = if (previous == null || distance(previous, detected) > jumpThreshold) {
            detected
        } else {
            blend(previous, detected)
        }
        return current
    }

    fun reset() {
        current = null
        missed = 0
    }

    private fun blend(a: Quad, b: Quad): Quad = Quad(
        topLeft = lerp(a.topLeft, b.topLeft),
        topRight = lerp(a.topRight, b.topRight),
        bottomRight = lerp(a.bottomRight, b.bottomRight),
        bottomLeft = lerp(a.bottomLeft, b.bottomLeft),
    )

    private fun lerp(from: Point, to: Point) = Point(from.x + (to.x - from.x) * alpha, from.y + (to.y - from.y) * alpha)

    /** The largest corner movement, as a fraction of the frame diagonal (sqrt 2 in unit coordinates). */
    private fun distance(a: Quad, b: Quad): Float {
        val ap = a.points
        val bp = b.points
        var worst = 0f
        for (i in 0 until 4) worst = maxOf(worst, hypot(ap[i].x - bp[i].x, ap[i].y - bp[i].y))
        return worst / DIAGONAL
    }

    private companion object {
        const val DIAGONAL = 1.41421356f
    }
}
