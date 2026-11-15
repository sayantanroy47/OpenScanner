// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Whether the page in a still runs to the picture's border on every side, so that the outline found inside it is print, not paper
 * (S10): a flatbed scan, a screenshot, a page photographed so close that the print runs to the frame. Such a picture is kept whole
 * ([Quad.FULL]): no side cuts the print and no warp turns a level page.
 *
 * On those pictures the detector's outline lands on what is printed: a text column's edge, a footer strip, a ruled box, a picture.
 * A line that has paper beyond it is not a paper edge. Each side of the outline is read at [STATIONS] places along it, from the
 * line out to the picture's border along the picture's own axis:
 * - the paper's level is the 95th percentile of a band just inside the line ([INNER_BAND] of the picture across, at least 6 px);
 * - a dark run at the border (a scanner's lid, an edge shadow, darker than the paper by [DARK]) is left out of the strip;
 * - the strip is paper at that place when its 90th percentile is within [TOLERANCE] grey levels below the paper's (or at most
 *   [BRIGHTER] above): what is printed in it is darker, but the paper between the print is the same paper.
 * A side is on paper when at least [PAPER_SHARE] of its places are. The outline is the whole picture when every side is within
 * [NEAR] of the border, on paper, or within [THIN] of the border (a dark scanner band, a printed bar along the edge: a thin strip
 * kept is far better than print cut), and the outline covers at least [MIN_AREA] of the picture.
 *
 * Measured with the app's own still chain on pictures that are the page (`R4/reports/S10.json`: the DT3 imports, 199 FUNSD form
 * scans, 40 DocUNet pages photographed close, 60 held-out photos cut to their page, and FUNSD with a dark scanner band, on grey or
 * coloured paper and cut tight): a side ending more than 1 % inside the page went from 85 % of pictures to 7 %. On S8's held-out
 * photographs of pages on tables, walls and boards (525) no outline changed. A single side is never moved on its own: on those
 * photographs a strip beyond one side that looks like paper (a white wall, a board of other notices) was too often a real edge.
 *
 * An outline that covers at least [WIDE_AREA] of the picture reads the paper's level from the whole side as well (DT5, 2026-11-15):
 * where the band inside the line lies on a printed picture or a headline, its level is the print's, and the paper beyond it reads
 * as "brighter than the paper", as a white table beyond a page does. The strip may then be up to [BRIGHTER] above the side's own
 * paper level, the 90th percentile of the levels along it. This was found on the phone, whose decode of a large picture (JPEG
 * sample size, then a bilinear fit) differs from the area mean the first sets were made with: text_01, kept whole on those, was
 * cut on the device. With the sets decoded as the phone decodes them, of 373 full-frame pictures that reach this rule 340 -> 350
 * are kept whole (text_01 among them); of 521 photographs of pages on tables and walls none becomes the whole picture, before or
 * after, and of 90 with one side off the frame one, before and after. Below [WIDE_AREA] the same reading took a card on lined
 * paper and a sheet on a pale desk for the whole picture, so it is not used there.
 */
object PageBorder {
    /** A side this close to the border, as a share of the picture across it, already is on it. */
    const val NEAR = 0.02f

    /** A side that is not on paper may still be this close to the border: the strip is kept rather than read as a page edge. */
    const val THIN = 0.06f

    /** An outline smaller than this share of the picture is a page on something, never the picture itself. */
    const val MIN_AREA = 0.1f

    /** An outline at least this share of the picture also reads the paper's level from the whole side. */
    const val WIDE_AREA = 0.5f

    /** How far below the paper's level the strip's light level may be, in grey levels. */
    const val TOLERANCE = 8f

    /** How far above the paper's level the strip's light level may be, in grey levels. */
    const val BRIGHTER = 30f

    /** How much darker than the paper a run at the border must be to be left out as a band. */
    const val DARK = 50f

    /** The share of a side's places that must show paper beyond the line. */
    const val PAPER_SHARE = 0.8f

    const val STATIONS = 32
    private const val MIN_STATIONS = 8
    private const val FIRST = 0.05f
    private const val SPAN = 0.9f
    private const val INNER_BAND = 0.03f
    private const val MIN_INNER_PX = 6
    private const val INNER_START_PX = 2
    private const val MAX_READ_PX = 400
    private const val MIN_REST_PX = 3
    private const val PAPER_PERCENTILE = 95.0
    private const val STRIP_PERCENTILE = 90.0
    private const val SIDE_PERCENTILE = 90.0

    /** True when [quad] (fractions of [still], the still at about 1,280 pixels) should be the whole picture. */
    fun runsToBorder(still: LumaImage, quad: Quad): Boolean {
        val area = areaOf(quad)
        if (area < MIN_AREA) return false
        val wide = area >= WIDE_AREA
        for (side in 0 until 4) {
            if (classify(still, quad, side, wide) == Side.FAR) return false
        }
        return true
    }

    internal enum class Side { NEAR, PAPER, THIN, FAR }

    /**
     * What lies beyond side [side] (0 top, 1 right, 2 bottom, 3 left) of [quad]. With [wide], a strip may be as bright as the side's
     * own paper level allows, not only the level just inside the line at that place.
     */
    internal fun classify(still: LumaImage, quad: Quad, side: Int, wide: Boolean = false): Side {
        val w = still.width
        val h = still.height
        val a = quad.points[side]
        val b = quad.points[(side + 1) % 4]
        val ax = a.x * w
        val ay = a.y * h
        val bx = b.x * w
        val by = b.y * h
        val dim = if (side % 2 == 0) h else w
        val (dx, dy) = OUTWARD[side]
        val nIn = maxOf(MIN_INNER_PX, (INNER_BAND * dim).toInt())
        val inner = FloatArray(nIn)
        val outer = FloatArray(MAX_READ_PX)
        // Per place read: the paper's level just inside the line, and the strip's light level (NaN where only a dark band lies beyond).
        val levels = FloatArray(STATIONS)
        val strips = FloatArray(STATIONS)
        var gapMax = Float.NEGATIVE_INFINITY
        var read = 0
        for (k in 0 until STATIONS) {
            val t = FIRST + SPAN * k / (STATIONS - 1)
            val px = ax + (bx - ax) * t
            val py = ay + (by - ay) * t
            val dist = when (side) {
                0 -> py
                1 -> w - 1 - px
                2 -> h - 1 - py
                else -> px
            }
            gapMax = maxOf(gapMax, dist / dim)
            val nOut = minOf(MAX_READ_PX, floor(maxOf(0f, dist)).toInt())
            if (nOut < 1) continue
            for (d in 0 until nIn) inner[d] = pixel(still, px - dx * (d + INNER_START_PX), py - dy * (d + INNER_START_PX))
            for (d in 0 until nOut) outer[d] = pixel(still, px + dx * (d + 1), py + dy * (d + 1))
            val level = percentile(inner, nIn, PAPER_PERCENTILE)
            var end = nOut
            while (end > 0 && outer[end - 1] < level - DARK) end--
            levels[read] = level
            strips[read] = if (end < MIN_REST_PX) Float.NaN else percentile(outer, end, STRIP_PERCENTILE)
            read++
        }
        if (gapMax <= NEAR) return Side.NEAR
        val sideLevel = if (wide && read > 0) percentile(levels.copyOf(read), read, SIDE_PERCENTILE) else Float.NEGATIVE_INFINITY
        var paper = 0
        for (i in 0 until read) {
            val strip = strips[i]
            if (strip.isNaN()) continue
            if (strip >= levels[i] - TOLERANCE && strip <= maxOf(levels[i], sideLevel) + BRIGHTER) paper++
        }
        if (read >= MIN_STATIONS && paper >= PAPER_SHARE * read) return Side.PAPER
        return if (gapMax <= THIN) Side.THIN else Side.FAR
    }

    /** The outward direction of each side along the picture's axes: up, right, down, left. */
    private val OUTWARD = arrayOf(0f to -1f, 1f to 0f, 0f to 1f, -1f to 0f)

    private fun pixel(still: LumaImage, x: Float, y: Float): Float {
        val xi = x.roundToInt().coerceIn(0, still.width - 1)
        val yi = y.roundToInt().coerceIn(0, still.height - 1)
        return (still.luminance[yi * still.width + xi].toInt() and 0xFF).toFloat()
    }

    /** The [p]th percentile of the first [n] of [values], interpolated between the two nearest ranks. [values] is reordered. */
    private fun percentile(values: FloatArray, n: Int, p: Double): Float {
        java.util.Arrays.sort(values, 0, n)
        val position = p / 100.0 * (n - 1)
        val low = floor(position).toInt()
        val high = minOf(low + 1, n - 1)
        return (values[low] + (values[high] - values[low]) * (position - low)).toFloat()
    }

    private fun areaOf(quad: Quad): Float {
        val p = quad.points
        var sum = 0f
        for (i in 0 until 4) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }
}
