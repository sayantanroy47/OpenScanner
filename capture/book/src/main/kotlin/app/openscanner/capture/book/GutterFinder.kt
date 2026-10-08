// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.book

import app.openscanner.engine.imaging.LumaImage

/**
 * Where the two pages of an open book meet (M1 1.7-04).
 *
 * A book lying open is two flat-ish sheets that dip into the spine, so the join shows up in two ways at once: a vertical
 * **valley of shade** - the paper curves away from the light and darkens toward the binding - and, in most books, a
 * thin line of ink-free margin where the two printed areas stop. Cutting a photographed spread at the frame's middle
 * is right only when the book was centred, which a person framing a spread by eye almost never manages; a few
 * percent of error puts the gutter inside one of the halves and a column of the neighbouring page at the edge of the other.
 *
 * The finder reads the picture the way a person would look for the spine: it averages every column over the middle
 * band of the page's height (the top and bottom edges are table), smooths the profile, and looks for the column that is
 * darker than the paper on **both** sides of it by a clear margin. "Darker than both sides" is the point: a page that
 * is lit from one side is darker at one end of the picture, and a single-sided slope is a ramp, not a valley.
 *
 * It only looks in the middle of the picture ([SEARCH_FROM], [SEARCH_TO]) because a spread is framed with the spine
 * roughly central, and a darker column at 15 % is a margin or a hand, not the binding.
 */
object GutterFinder {
    /** Where the gutter is, as a fraction of the picture's width, and how sure the finder is. */
    data class Gutter(val fraction: Float, val depth: Float, val found: Boolean)

    /** The answer when nothing in the picture looks like a binding: the middle, flagged as a guess. */
    val GUESS = Gutter(fraction = 0.5f, depth = 0f, found = false)

    /**
     * The gutter of [spread], or [GUESS] when no column is clearly a valley.
     *
     * @param minDepth how much darker than the paper beside it a column must be, as a fraction of full scale; a
     *   flat-lit page with a faint shadow still has a depth of a few percent, an even page has none.
     */
    fun find(spread: LumaImage, minDepth: Float = MIN_DEPTH): Gutter {
        val w = spread.width
        val h = spread.height
        if (w < MIN_WIDTH || h < MIN_HEIGHT) return GUESS

        val profile = columnProfile(spread)
        val smooth = smooth(profile, radius = maxOf(1, w / SMOOTH_DIVISOR))
        val side = maxOf(2, (w * SIDE_FRACTION).toInt())

        var best = -1
        var bestDepth = 0f
        val from = (w * SEARCH_FROM).toInt().coerceAtLeast(side)
        val to = (w * SEARCH_TO).toInt().coerceAtMost(w - side - 1)
        for (x in from..to) {
            val left = mean(smooth, x - side * 2, x - side)
            val right = mean(smooth, x + side, x + side * 2)
            // The shallower side sets the depth: a ramp is deep on one side only and scores nothing.
            val depth = minOf(left - smooth[x], right - smooth[x]) / FULL_SCALE
            if (depth > bestDepth) {
                bestDepth = depth
                best = x
            }
        }
        if (best < 0 || bestDepth < minDepth) return GUESS
        return Gutter(fraction = (best + 0.5f) / w, depth = bestDepth, found = true)
    }

    /** The mean luminance of each column over the middle of the page's height, ignoring the table above and below. */
    private fun columnProfile(spread: LumaImage): FloatArray {
        val w = spread.width
        val h = spread.height
        val top = (h * BAND_FROM).toInt()
        val bottom = (h * BAND_TO).toInt().coerceAtLeast(top + 1)
        val profile = FloatArray(w)
        for (x in 0 until w) {
            var sum = 0L
            for (y in top until bottom) sum += spread.luminance[y * w + x].toInt() and 0xFF
            profile[x] = sum.toFloat() / (bottom - top)
        }
        return profile
    }

    private fun smooth(values: FloatArray, radius: Int): FloatArray {
        val out = FloatArray(values.size)
        for (i in values.indices) {
            val lo = maxOf(0, i - radius)
            val hi = minOf(values.size - 1, i + radius)
            out[i] = mean(values, lo, hi)
        }
        return out
    }

    private fun mean(values: FloatArray, from: Int, to: Int): Float {
        val lo = from.coerceAtLeast(0)
        val hi = to.coerceAtMost(values.size - 1)
        if (hi < lo) return 0f
        var sum = 0f
        for (i in lo..hi) sum += values[i]
        return sum / (hi - lo + 1)
    }

    private const val MIN_DEPTH = 0.04f
    private const val MIN_WIDTH = 32
    private const val MIN_HEIGHT = 16
    private const val SEARCH_FROM = 0.3f
    private const val SEARCH_TO = 0.7f
    private const val BAND_FROM = 0.2f
    private const val BAND_TO = 0.8f
    private const val SMOOTH_DIVISOR = 60
    private const val SIDE_FRACTION = 0.04f
    private const val FULL_SCALE = 255f
}
