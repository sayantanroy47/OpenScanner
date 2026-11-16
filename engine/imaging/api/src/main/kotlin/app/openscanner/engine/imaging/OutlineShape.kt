// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot

/**
 * Whether an outline could be a page at all (audit3 S7): the shape a sheet of paper takes in a photograph, whatever its angle.
 *
 * A detector that has lost the page can still hand back four corners: a sliver along a shadow's edge with its corners bunched on
 * one side (D5's shadow_hand_b), a crossed outline, a speck. Offered as the suggested crop, the person keeps it with one tap and
 * gets a strip of rotated text. Such an outline is not offered: the picture is kept whole and the crop check says plainly that no
 * page edge was found.
 *
 * The bounds come from S1's held-out photographs: of the 525 outlines the app's still chain finds there, one fails them, and it is
 * on the wrong object (its corners 72 % of the page away); every labelled page that fails them is a labelling error. A rectangle
 * seen in perspective keeps every corner above 45 degrees until the phone is nearly flat along the page, and only a long receipt
 * is five times longer than wide, with its corners near square.
 */
object OutlineShape {
    /** The smallest corner a page may show, in degrees. */
    const val MIN_CORNER_DEGREES = 45.0

    /** A shortest side under this share of the longest is a sliver unless every corner is at least [SLIVER_CORNER_DEGREES]. */
    const val SLIVER_SIDES = 0.2

    /** The smallest corner a sliver-shaped outline (a receipt) may show, in degrees. */
    const val SLIVER_CORNER_DEGREES = 60.0

    /** The smallest share of the picture an outline may cover. */
    const val MIN_AREA = 0.005

    /** True when [quad] (fractions of a [width] x [height] picture) has a shape a page can have in a photograph. */
    fun isPlausible(quad: Quad, width: Int, height: Int): Boolean {
        val x = DoubleArray(4) { quad.points[it].x.toDouble() * width }
        val y = DoubleArray(4) { quad.points[it].y.toDouble() * height }
        var sign = 0
        var area = 0.0
        var smallest = Double.MAX_VALUE
        var shortest = Double.MAX_VALUE
        var longest = 0.0
        for (i in 0 until 4) {
            val prev = (i + 3) % 4
            val next = (i + 1) % 4
            val cross = (x[next] - x[i]) * (y[(i + 2) % 4] - y[next]) - (y[next] - y[i]) * (x[(i + 2) % 4] - x[next])
            if (abs(cross) < 1e-9) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0)
                sign = s
            else if (s != sign)
                return false
            area += x[i] * y[next] - x[next] * y[i]
            val ax = x[prev] - x[i]
            val ay = y[prev] - y[i]
            val bx = x[next] - x[i]
            val by = y[next] - y[i]
            val la = hypot(ax, ay)
            val lb = hypot(bx, by)
            if (la < 1e-9 || lb < 1e-9) return false
            smallest = minOf(smallest, Math.toDegrees(acos(((ax * bx + ay * by) / (la * lb)).coerceIn(-1.0, 1.0))))
            shortest = minOf(shortest, lb)
            longest = maxOf(longest, lb)
        }
        if (abs(area) / 2 < MIN_AREA * width * height) return false
        if (smallest < MIN_CORNER_DEGREES) return false
        return !(shortest < SLIVER_SIDES * longest && smallest < SLIVER_CORNER_DEGREES)
    }
}
