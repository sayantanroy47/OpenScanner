// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How far a page's text lines are from level (FR-EDT-003, M1 1.6-10).
 *
 * A page whose lines run level has rows that are either mostly ink (a line of text) or mostly paper (the gap between
 * lines), so the row-by-row ink count swings widely. Tilt the page and every line smears across several rows, so the
 * counts even out. The angle that makes the counts swing the most is the angle that makes the lines level: a
 * projection-profile search, the classical deskew.
 *
 * Three things make it accurate to a few hundredths of a degree on a 640-pixel page (R4 F1, measured on DocUNet's scans and
 * photographs turned by known angles):
 * - every turn is judged alike: the ink is counted in quarter rows and the count smoothed by a tent one row wide. Counted in
 *   whole rows, "no turn" kept each pixel in its row while every other turn spread them, so level always won by a margin and
 *   pages tilted 1 or 2 degrees were left as they were;
 * - a coarse search in half degrees, then a fine one in twentieths around the best, read between its steps by a parabola;
 * - ink is what is darker than 0.7 of the brightest pixel near it, so a shadowed or dim page has ink everywhere, not only
 *   where its light is good.
 *
 * A page without text lines (a photograph, a blank page) has no sharp peak: the best turn must beat the median turn by
 * [SHARPNESS], or there is no answer. A best turn at the very end of the search is no peak either.
 */
object Deskew {
    const val MAX_DEGREES = 15f
    private const val COARSE_STEP = 0.5
    private const val FINE_STEP = 0.05
    private const val FINE_SPAN = 11
    private const val WORK_EDGE = 800
    private const val SUB = 4
    private val TENT = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 3.0, 2.0, 1.0)

    /**
     * The clockwise turn, in degrees, that makes the text lines of [page] level, or null when there is nothing to find
     * or the page is already level to within [minimum].
     */
    fun estimate(page: LumaImage, minimum: Float = DEFAULT_MINIMUM): Float? {
        val work = reduced(page)
        val h = work.height
        val ink = inkOf(work)
        if (ink.size / 2 < MIN_INK) return null
        val steps = (MAX_DEGREES / COARSE_STEP).toInt()
        val coarse = DoubleArray(2 * steps + 5) { score(ink, h, (it - steps - 2) * COARSE_STEP) }
        var best = 0
        for (k in coarse.indices) if (coarse[k] > coarse[best]) best = k
        val bestAngle = (best - steps - 2) * COARSE_STEP
        // Still rising past the end of the search: a band or a picture, never a page of lines.
        if (abs(bestAngle) > MAX_DEGREES) return null
        val fine = DoubleArray(2 * FINE_SPAN + 1) { score(ink, h, bestAngle + (it - FINE_SPAN) * FINE_STEP) }
        var top = 0
        for (k in fine.indices) if (fine[k] > fine[top]) top = k
        val peak = fine[top]
        val at = top.coerceIn(1, fine.size - 2)
        val before = fine[at - 1]
        val here = fine[at]
        val after = fine[at + 1]
        val curve = before - 2 * here + after
        val offset = if (curve < 0) (0.5 * (before - after) / curve).coerceIn(-0.5, 0.5) else 0.0
        val angle = bestAngle + (at - FINE_SPAN) * FINE_STEP + offset * FINE_STEP
        if (peak < median(coarse) * SHARPNESS) return null
        if (abs(angle) < minimum) return null
        // A small turn must be the page's, not one region's: a curled or pasted-up page has a corner whose lines lean while the
        // rest are level, and its peak follows that corner (DocUNet photographs 19_1, 19_2, 29_1 were turned 0.2-0.6 degrees
        // that way). The quarters of the page, each measured alone, must agree with the turn; under GATE_TIGHT_BELOW not one of
        // them may stray far from it. A refusal leaves the page as it was, which is never worse than a wrong turn.
        if (abs(angle) < GATE_BELOW) {
            val quarters = quarterAngles(work, ink, angle).filterNotNull()
            if (quarters.size < GATE_NEED) return null
            if (abs(median(quarters.toDoubleArray()) - angle) > GATE_SPREAD) return null
            if (abs(angle) < GATE_TIGHT_BELOW && quarters.any { abs(it - angle) > GATE_DEVIATION }) return null
        }
        return angle.toFloat()
    }

    /**
     * The turn measured on each quarter of [page] alone (top left, top right, bottom left, bottom right), searched within a
     * degree of [around]; null for a quarter with too little ink or whose best turn is at the edge of that search.
     */
    internal fun quarterAngles(page: LumaImage, ink: DoubleArray, around: Double): List<Double?> {
        val w = page.width
        val h = page.height
        val splitX = w / 2 - w / 2.0 + 0.5
        val splitY = h / 2 - h / 2.0 + 0.5
        val steps = (QUARTER_SPAN / FINE_STEP).roundToInt()
        return listOf(false to false, true to false, false to true, true to true).map { (right, bottom) ->
            var n = 0
            var i = 0
            while (i < ink.size) {
                if ((ink[i] >= splitX) == right && (ink[i + 1] >= splitY) == bottom) n++
                i += 2
            }
            if (n < QUARTER_MIN_INK) return@map null
            val part = DoubleArray(n * 2)
            var at = 0
            i = 0
            while (i < ink.size) {
                if ((ink[i] >= splitX) == right && (ink[i + 1] >= splitY) == bottom) {
                    part[at++] = ink[i]
                    part[at++] = ink[i + 1]
                }
                i += 2
            }
            val scores = DoubleArray(2 * steps + 1) { score(part, h, around + (it - steps) * FINE_STEP) }
            var top = 0
            for (k in scores.indices) if (scores[k] > scores[top]) top = k
            if (top == 0 || top == scores.size - 1) return@map null
            val curve = scores[top - 1] - 2 * scores[top] + scores[top + 1]
            val offset = if (curve < 0) (0.5 * (scores[top - 1] - scores[top + 1]) / curve).coerceIn(-0.5, 0.5) else 0.0
            around + (top - steps) * FINE_STEP + offset * FINE_STEP
        }
    }

    /** [quarterAngles] of [page] about [around], for a test that checks it against the measured Python copy. */
    internal fun quarterAngles(page: LumaImage, around: Double): List<Double?> = quarterAngles(reduced(page), inkOf(reduced(page)), around)

    /** [page] itself, or its box average by a whole factor when it is larger than [WORK_EDGE]. */
    private fun reduced(page: LumaImage): LumaImage {
        val factor = (max(page.width, page.height) + WORK_EDGE - 1) / WORK_EDGE
        if (factor <= 1) return page
        val w = page.width / factor
        val h = page.height / factor
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0
                for (dy in 0 until factor) {
                    val row = (y * factor + dy) * page.width + x * factor
                    for (dx in 0 until factor) sum += page.luminance[row + dx].toInt() and 0xFF
                }
                out[y * w + x] = (sum / (factor * factor)).toByte()
            }
        }
        return LumaImage(w, h, out)
    }

    /**
     * The ink of [page] as (x, y) pairs about its centre: every pixel darker than [INK_RATIO] of the brightest within a sixtieth
     * of the short side, where that brightest is paper at all ([MIN_PAPER]).
     */
    private fun inkOf(page: LumaImage): DoubleArray {
        val w = page.width
        val h = page.height
        val radius = max(2, min(w, h) / LIGHT_DIVISOR)
        val values = IntArray(w * h) { page.luminance[it].toInt() and 0xFF }
        val across = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = 0
                for (k in max(0, x - radius)..min(w - 1, x + radius)) m = max(m, values[row + k])
                across[row + x] = m
            }
        }
        var count = 0
        val isInk = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var m = 0
                for (k in max(0, y - radius)..min(h - 1, y + radius)) m = max(m, across[k * w + x])
                val i = y * w + x
                if (m > MIN_PAPER && values[i] < INK_RATIO * m) {
                    isInk[i] = true
                    count++
                }
            }
        }
        val out = DoubleArray(count * 2)
        var at = 0
        for (i in isInk.indices) {
            if (!isInk[i]) continue
            out[at++] = i % w - w / 2.0 + 0.5
            out[at++] = i / w - h / 2.0 + 0.5
        }
        return out
    }

    /** The sum of squares of the ink's row profile after turning it by [degrees]: quarter rows, smoothed by [TENT]. */
    private fun score(ink: DoubleArray, h: Int, degrees: Double): Double {
        val radians = Math.toRadians(degrees)
        val c = cos(radians)
        val s = sin(radians)
        val bins = h * SUB
        val rows = DoubleArray(bins)
        val centre = h / 2.0
        var i = 0
        while (i < ink.size) {
            val t = floor((ink[i] * s + ink[i + 1] * c + centre) * SUB).toInt()
            if (t in 0 until bins) rows[t] += 1.0
            i += 2
        }
        val half = TENT.size / 2
        var sum = 0.0
        for (b in 0 until bins) {
            var v = 0.0
            for (k in -half..half) {
                val j = b + k
                if (j in 0 until bins) v += rows[j] * TENT[k + half]
            }
            sum += v * v
        }
        return sum
    }

    private fun median(values: DoubleArray): Double {
        val sorted = values.sortedArray()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }

    private const val DEFAULT_MINIMUM = 0.2f

    /**
     * The agreement gate (R4 F1): under [GATE_BELOW] degrees at least [GATE_NEED] quarters must measure a turn and their median must
     * be within [GATE_SPREAD] of the page's; under [GATE_TIGHT_BELOW] every quarter must be within [GATE_DEVIATION]. Measured on
     * DocUNet's 130 scans and 130 aligned photographs turned by 23 known angles: level pages made worse (> 0.1 degree) 2 and 6
     * without it, 0 and 0 with it; the scans' median and p95 residual 0.022 and 0.300 degrees without it, 0.022 and 0.305 with it.
     */
    private const val GATE_BELOW = 1.0
    private const val GATE_NEED = 2
    private const val GATE_SPREAD = 0.15
    private const val GATE_TIGHT_BELOW = 0.4
    private const val GATE_DEVIATION = 0.6
    private const val QUARTER_SPAN = 1.0
    private const val QUARTER_MIN_INK = 100
    private const val MIN_INK = 200
    private const val LIGHT_DIVISOR = 60
    private const val MIN_PAPER = 48
    private const val INK_RATIO = 0.7

    /** How much the best turn's profile must beat the median turn's; measured on text pages and on photographs (R4 F1). */
    private const val SHARPNESS = 1.15
}
