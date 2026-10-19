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
        // Real text lines make the best angle clearly better than "no turn"; without that margin the peak is noise.
        if (bestScore < levelScore * MARGIN || abs(bestAngle) < minimum) return null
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
        val out = ArrayList<Int>()
        for (index in samples.indices) if (samples[index] < threshold) out += index
        return out.toIntArray()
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
    private const val MARGIN = 1.04
    private const val INK_FRACTION = 0.7
}
