// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import kotlin.math.max

/**
 * Finding the lines that draw a table's grid, from the picture (M1 1.22-01).
 *
 * A ruled line is **a long, thin run of ink**. The picture's grey is split into ink and paper by Otsu's method (the level that
 * best separates the two peaks of its histogram, so a dim photograph and a bright scan both work), each row is scanned for
 * runs of ink at least [MIN_LENGTH] of the page long (a gap of a few pixels is bridged, because a line crossed by a letter or a
 * JPEG blemish is still a line), and runs that sit one above the next are one line. Columns are scanned the same way for
 * vertical lines. Text is not mistaken for a line: its letters are separated by gaps wider than the bridge.
 *
 * It finds straight lines only; a curled page's lines are curved and are not found (the dewarp op, M1 1.17, is the answer there).
 */
object RulingDetector {
    /** [grey] is one byte per pixel, row by row, [width] x [height]. */
    fun detect(grey: ByteArray, width: Int, height: Int): Ruling {
        require(grey.size == width * height) { "grey must hold width * height bytes" }
        val threshold = otsu(grey)
        fun ink(x: Int, y: Int) = (grey[y * width + x].toInt() and 0xFF) <= threshold
        val bridge = max(2, (width * BRIDGE).toInt())
        val horizontals =
            lines(height, width, bridge, (width * MIN_LENGTH).toInt()) { along, across -> ink(along, across) }
        val bridgeV = max(2, (height * BRIDGE).toInt())
        val verticals =
            lines(width, height, bridgeV, (height * MIN_LENGTH).toInt()) { along, across -> ink(across, along) }
        return Ruling(
            horizontals = horizontals.map {
                RuleLine(it.at / height, it.from.toFloat() / width, it.to.toFloat() / width)
            },
            verticals = verticals.map { RuleLine(it.at / width, it.from.toFloat() / height, it.to.toFloat() / height) },
        )
    }

    private class Found(val at: Float, val from: Int, val to: Int)

    /** A line being followed down the scan lines: where it runs and the first and last scan line it was seen on. */
    private class Run(var from: Int, var to: Int, var firstRow: Int, var lastRow: Int)

    /**
     * Lines along one axis. [across] is how many scan lines there are, [along] how long each is; [isInk] takes the position along
     * the scan line first and the scan line's own index second.
     */
    private inline fun lines(
        across: Int,
        along: Int,
        bridge: Int,
        minLength: Int,
        isInk: (Int, Int) -> Boolean,
    ): List<Found> {
        val open = ArrayList<Run>()
        val done = ArrayList<Run>()
        for (row in 0 until across) {
            // The runs of ink in this scan line, with gaps up to `bridge` filled.
            val runs = ArrayList<IntArray>()
            var start = -1
            var lastInk = -1
            for (x in 0 until along) {
                if (isInk(x, row)) {
                    if (start < 0) start = x
                    lastInk = x
                } else if (start >= 0 && x - lastInk > bridge) {
                    if (lastInk - start + 1 >= minLength) runs.add(intArrayOf(start, lastInk))
                    start = -1
                }
            }
            if (start >= 0 && lastInk - start + 1 >= minLength) runs.add(intArrayOf(start, lastInk))
            // A run that overlaps one open from the row above is the same line one pixel lower.
            val stillOpen = ArrayList<Run>()
            val taken = BooleanArray(open.size)
            for (run in runs) {
                val index = open.indices.firstOrNull { i ->
                    !taken[i] && open[i].lastRow == row - 1 && run[0] <= open[i].to && run[1] >= open[i].from
                }
                if (index != null) {
                    taken[index] = true
                    open[index].from = minOf(open[index].from, run[0])
                    open[index].to = maxOf(open[index].to, run[1])
                    open[index].lastRow = row
                    stillOpen.add(open[index])
                } else {
                    stillOpen.add(Run(run[0], run[1], row, row))
                }
            }
            open.forEachIndexed { i, run -> if (!taken[i]) done.add(run) }
            open.clear()
            open.addAll(stillOpen)
        }
        done.addAll(open)
        // A line is thin: a block of ink taller than a few pixels is a filled area, not a rule.
        val maxThickness = max(MAX_THICKNESS_PX, (across * MAX_THICKNESS_SHARE).toInt())
        return done
            .filter { it.lastRow - it.firstRow + 1 <= maxThickness }
            .map { Found((it.firstRow + it.lastRow + 1) / 2f, it.from, it.to + 1) }
            .sortedBy { it.at }
    }

    /** Otsu's threshold: the level that best splits [grey] into dark and light. */
    internal fun otsu(grey: ByteArray): Int {
        val histogram = IntArray(256)
        for (b in grey) histogram[b.toInt() and 0xFF]++
        val total = grey.size.toDouble()
        var sum = 0.0
        for (t in 0 until 256) sum += t * histogram[t]
        var sumBackground = 0.0
        var weightBackground = 0.0
        var best = 0.0
        var threshold = 127
        for (t in 0 until 256) {
            weightBackground += histogram[t]
            if (weightBackground == 0.0) continue
            val weightForeground = total - weightBackground
            if (weightForeground == 0.0) break
            sumBackground += t * histogram[t]
            val meanBackground = sumBackground / weightBackground
            val meanForeground = (sum - sumBackground) / weightForeground
            val between =
                weightBackground * weightForeground * (meanBackground - meanForeground) *
                    (meanBackground - meanForeground)
            if (between > best) {
                best = between
                threshold = t
            }
        }
        return threshold
    }

    /** The shortest line, as a share of the page's width or height. */
    private const val MIN_LENGTH = 0.08f

    /** The widest gap in a line that is bridged, as a share of the page. */
    private const val BRIDGE = 0.004f
    private const val MAX_THICKNESS_PX = 6
    private const val MAX_THICKNESS_SHARE = 0.004f
}
