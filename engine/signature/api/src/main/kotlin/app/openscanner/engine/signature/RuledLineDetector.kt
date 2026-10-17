// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import kotlin.math.max
import kotlin.math.min

/** A horizontal rule found on a page raster: columns [left] until [right] (exclusive), with its lowest row at [bottom]. */
data class RasterLine(val left: Int, val right: Int, val bottom: Int) {
    init {
        require(right > left) { "A line has width" }
    }
}

/**
 * Finds the horizontal lines on a rendered page, so a signature can sit on one (M3 3.4, FR-SIG-003: "snap to signature lines").
 *
 * A line is a run of dark pixels, long compared with the picture and a few rows thick, that holds its shape from one row to
 * the next. The lowest row is reported, because a signature sits on a line: its bottom edge is the rule's bottom edge. Text,
 * photographs and bars are rejected by the length and the thickness.
 */
object RuledLineDetector {
    /**
     * @param darkLevel pixels with a grey level below this are ink on the page (0 to 255).
     * @param minRunFraction a run must be this fraction of the picture's width to be a line.
     * @param maxThicknessPx rows a line may span; a thicker dark band is a bar, not a rule.
     */
    fun horizontalLines(
        page: SignatureBitmap,
        darkLevel: Int = DEFAULT_DARK_LEVEL,
        minRunFraction: Float = DEFAULT_MIN_RUN_FRACTION,
        maxThicknessPx: Int = DEFAULT_MAX_THICKNESS_PX,
    ): List<RasterLine> {
        require(darkLevel in 0..255) { "A grey level is 0 to 255" }
        require(minRunFraction in 0.02f..1f) { "A run fraction is 0.02 to 1" }
        val width = page.width
        val minRun = max(MIN_RUN_PX, (width * minRunFraction).toInt())
        val result = ArrayList<RasterLine>()
        var open = ArrayList<OpenLine>()
        for (y in 0 until page.height) {
            val runs = runsOf(page, y, darkLevel, minRun)
            val used = BooleanArray(runs.size)
            val next = ArrayList<OpenLine>()
            for (line in open) {
                val match = if (line.bottom == y - 1) {
                    runs.indices.firstOrNull { !used[it] && overlaps(line, runs[it]) }
                } else {
                    null
                }
                if (match == null) {
                    close(line, maxThicknessPx, minRun, result)
                } else {
                    used[match] = true
                    val run = runs[match]
                    line.left = min(line.left, run.first)
                    line.right = max(line.right, run.second)
                    line.bottom = y
                    next.add(line)
                }
            }
            for (i in runs.indices) {
                if (!used[i]) next.add(OpenLine(runs[i].first, runs[i].second, y, y))
            }
            open = next
        }
        for (line in open) close(line, maxThicknessPx, minRun, result)
        return result
    }

    private class OpenLine(var left: Int, var right: Int, val top: Int, var bottom: Int)

    private fun close(line: OpenLine, maxThicknessPx: Int, minRun: Int, out: MutableList<RasterLine>) {
        val thickness = line.bottom - line.top + 1
        if (thickness > maxThicknessPx) return
        if (line.right - line.left < minRun) return
        out.add(RasterLine(line.left, line.right, line.bottom))
    }

    /** Two runs continue each other when they share most of their length. */
    private fun overlaps(line: OpenLine, run: Pair<Int, Int>): Boolean {
        val shared = min(line.right, run.second) - max(line.left, run.first)
        val shorter = min(line.right - line.left, run.second - run.first)
        return shorter > 0 && shared * OVERLAP_DENOMINATOR >= shorter * OVERLAP_NUMERATOR
    }

    /** The [left, right) spans of dark pixels in row [y] that are at least [minRun] long. */
    private fun runsOf(page: SignatureBitmap, y: Int, darkLevel: Int, minRun: Int): List<Pair<Int, Int>> {
        val runs = ArrayList<Pair<Int, Int>>()
        var x = 0
        while (x < page.width) {
            if (!isDark(page, x, y, darkLevel)) {
                x++
                continue
            }
            val start = x
            while (x < page.width && isDark(page, x, y, darkLevel)) x++
            if (x - start >= minRun) runs.add(start to x)
        }
        return runs
    }

    private fun isDark(page: SignatureBitmap, x: Int, y: Int, darkLevel: Int): Boolean {
        val argb = page.argb[y * page.width + x]
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * LUMA_R + g * LUMA_G + b * LUMA_B) shr LUMA_SHIFT < darkLevel
    }

    const val DEFAULT_DARK_LEVEL: Int = 170
    const val DEFAULT_MIN_RUN_FRACTION: Float = 0.15f
    const val DEFAULT_MAX_THICKNESS_PX: Int = 6
    private const val MIN_RUN_PX = 16
    private const val OVERLAP_NUMERATOR = 7
    private const val OVERLAP_DENOMINATOR = 10
    private const val LUMA_R = 77
    private const val LUMA_G = 150
    private const val LUMA_B = 29
    private const val LUMA_SHIFT = 8
}
