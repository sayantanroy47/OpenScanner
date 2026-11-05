// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How far a page's text lines are from level (FR-EDT-003, M1 1.6-10).
 *
 * A page whose lines run level has rows that are either mostly ink (a line of text) or mostly paper (the gap between
 * lines), so the row-by-row ink count swings widely. Tilt the page and every line smears across several rows, so the
 * counts even out. The angle that makes the counts swing the most is the angle that makes the lines level: a
 * projection-profile search, the classical deskew, and a good one for the few degrees by which a hand-held page is off
 * after the corners have been found.
 *
 * It is deliberately small-angle. Anything beyond [MAX_DEGREES] is a quarter turn the orientation model owns, or a page
 * with no text lines at all, and answering "7 degrees" for a photograph would turn it for no reason.
 */
object Deskew {
    const val MAX_DEGREES = 10f
    private const val STEP_DEGREES = 0.25f
    private const val WORK_EDGE = 360

    /**
     * The clockwise turn, in degrees, that makes the text lines of [page] level, or null when there is nothing to find
     * or the page is already level to within [minimum].
     */
    fun estimate(page: LumaImage, minimum: Float = 0.4f): Float? {
        val scale = WORK_EDGE.toFloat() / maxOf(page.width, page.height)
        val w = maxOf(8, (page.width * minOf(1f, scale)).roundToInt())
        val h = maxOf(8, (page.height * minOf(1f, scale)).roundToInt())
        val ink = darkPixels(page, w, h)
        if (ink.size < MIN_INK) return null

        var bestAngle = 0f
        var bestScore = -1.0
        var levelScore = 0.0
        var angle = -MAX_DEGREES
        while (angle <= MAX_DEGREES + 1e-3f) {
            val score = profileVariance(ink, w, h, angle)
            if (abs(angle) < 1e-3f) levelScore = score
            if (score > bestScore) {
                bestScore = score
                bestAngle = angle
            }
            angle += STEP_DEGREES
        }
        // Real text lines make the best angle clearly better than "no turn"; without that margin the peak is noise. A best
        // angle at the very end of the search is not a peak at all, only a profile still rising where the search stopped: a
        // photograph, a flyer or a page of boxes, never a page of lines.
        if (bestScore < levelScore * MARGIN || abs(bestAngle) < minimum) return null
        if (abs(bestAngle) >= MAX_DEGREES - STEP_DEGREES / 2) return null
        // The profile was taken by turning the ink by `bestAngle`, which is the turn that levels the page.
        return bestAngle
    }

    /** The (x, y) of every dark pixel in a [w] x [h] reduction of the page, dark meaning below the page's own mean. */
    private fun darkPixels(page: LumaImage, w: Int, h: Int): IntArray {
        var sum = 0L
        val samples = IntArray(w * h)
        for (y in 0 until h) {
            val sy = y * page.height / h
            for (x in 0 until w) {
                val v = page.luminance[sy * page.width + x * page.width / w].toInt() and 0xFF
                samples[y * w + x] = v
                sum += v
            }
        }
        val threshold = (sum / (w * h)) * INK_FRACTION
        // Counted first and then filled, so the indices are not boxed one by one into a list.
        var count = 0
        for (value in samples) if (value < threshold) count++
        val out = IntArray(count)
        var at = 0
        for (index in samples.indices) if (samples[index] < threshold) out[at++] = index
        return out
    }

    /** Variance of the row histogram of the ink after turning it by [degrees] about the centre. */
    private fun profileVariance(ink: IntArray, w: Int, h: Int, degrees: Float): Double {
        val radians = Math.toRadians(degrees.toDouble())
        val c = cos(radians)
        val s = sin(radians)
        val cx = w / 2.0
        val cy = h / 2.0
        val rows = DoubleArray(h)
        for (index in ink) {
            val x = index % w - cx
            val y = index / w - cy
            val ty = (x * s + y * c + cy).roundToInt()
            if (ty in 0 until h) rows[ty] += 1.0
        }
        val mean = rows.average()
        return rows.sumOf { (it - mean) * (it - mean) } / h
    }

    private const val MIN_INK = 200
    /**
     * How much better than level the best angle must score. Measured on 1,063 Mendeley page photos and 700 SmartDoc frames
     * (detector, edge refinement, warp, then this): at 1.04 the turn it gave made more pages crooked than it levelled, and
     * pages tilted over 4 degrees went from 11.6 % to 17.3 % on SmartDoc's text pages and from 20.9 % to 32.4 % on Mendeley.
     * At 1.3, with the end-of-search answers refused, it is 11.6 % and 22.3 %.
     */
    private const val MARGIN = 1.3
    private const val INK_FRACTION = 0.7
}
