// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Finding the lines that draw a table's grid, from the picture (M1 1.22-01).
 *
 * A ruled line is **a long, thin run of ink**. The picture's grey is split into ink and paper by Otsu's method (the level that
 * best separates the two peaks of its histogram, so a dim photograph and a bright scan both work), each row is scanned for
 * runs of ink at least [MIN_LENGTH] of the page long (a gap of a few pixels is bridged, because a line crossed by a letter or a
 * JPEG blemish is still a line), and runs that sit one above the next are one line. Columns are scanned the same way for
 * vertical lines. Text is not mistaken for a line: its letters are separated by gaps wider than the bridge.
 *
 * **A photographed page is never quite square to the camera** (A3-007, round 3). A rule tilted by half a degree climbs a pixel every
 * 115 pixels, so no single scan line holds a long run of it and the rule was not found at all: the drawn grid of a table photographed
 * a little askew was lost from 0.5 degrees of tilt on, and the table fell back to being guessed from the words. So the page's tilt is
 * found first, from the ink itself ([slopeOf]: the shear that makes the rows of ink sharpest, up to [MAX_TILT_DEGREES]), and the scan
 * lines follow that slope. A rule is then reported where it crosses its own middle.
 *
 * It finds straight lines only; a curled page's lines are curved and are not found (the dewarp op, M1 1.17, is the answer there).
 */
object RulingDetector {
    /** [grey] is one byte per pixel, row by row, [width] x [height]. */
    fun detect(grey: ByteArray, width: Int, height: Int): Ruling {
        require(grey.size == width * height) { "grey must hold width * height bytes" }
        val threshold = otsu(grey)
        fun ink(x: Int, y: Int) = x in 0 until width && y in 0 until height && (grey[y * width + x].toInt() and 0xFF) <= threshold
        // How far a horizontal rule drops per pixel across; a vertical one moves left by as much per pixel down.
        val slope = slopeOf(width, height, ::ink)
        val bridge = max(2, (width * BRIDGE).toInt())
        val horizontals = joined(
            lines(height, width, bridge, (width * MIN_LENGTH).toInt()) { along, across ->
                ink(along, across + (along * slope).roundToInt())
            },
            bridge,
        )
        val bridgeV = max(2, (height * BRIDGE).toInt())
        val verticals = joined(
            lines(width, height, bridgeV, (height * MIN_LENGTH).toInt()) { along, across ->
                ink(across - (along * slope).roundToInt(), along)
            },
            bridgeV,
        )
        return Ruling(
            horizontals = horizontals.map {
                val at = it.at + (it.from + it.to) / 2f * slope
                RuleLine(at / height, it.from.toFloat() / width, it.to.toFloat() / width)
            },
            verticals = verticals.map {
                val at = it.at - (it.from + it.to) / 2f * slope
                RuleLine(at / width, it.from.toFloat() / height, it.to.toFloat() / height)
            },
        )
    }

    /**
     * The page's tilt, as the drop of a horizontal line per pixel across: the shear, in steps of [TILT_STEP_DEGREES] up to
     * [MAX_TILT_DEGREES] either way, under which the ink's row profile is most peaked (the sum of its squares), on a sample of every
     * [SAMPLE_STEP]th pixel. Rows of text and rules both line up best when the shear matches the page; an untilted page wins a tie.
     */
    private fun slopeOf(width: Int, height: Int, ink: (Int, Int) -> Boolean): Float {
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        for (y in 0 until height step SAMPLE_STEP) {
            for (x in 0 until width step SAMPLE_STEP) {
                if (ink(x, y)) {
                    xs.add(x)
                    ys.add(y)
                }
            }
        }
        if (xs.size < MIN_TILT_SAMPLES) return 0f
        val rows = height / SAMPLE_STEP + 1
        val profile = IntArray(rows)
        var best = -1.0
        var bestSlope = 0f
        val steps = (MAX_TILT_DEGREES / TILT_STEP_DEGREES).roundToInt()
        // 0, then +1, -1, +2, -2, ...: on a tie the straighter shear is kept.
        for (k in (0..steps).flatMap { if (it == 0) listOf(0) else listOf(it, -it) }) {
            val slope = tan(Math.toRadians(k * TILT_STEP_DEGREES)).toFloat()
            profile.fill(0)
            for (i in xs.indices) {
                val row = ((ys[i] - xs[i] * slope) / SAMPLE_STEP).roundToInt()
                if (row in 0 until rows) profile[row]++
            }
            var score = 0.0
            for (count in profile) score += count.toDouble() * count
            if (score > best) {
                best = score
                bestSlope = slope
            }
        }
        return bestSlope
    }

    /**
     * Lines that are one rule found in pieces joined back into one: within [NEAR] pixels of each other across, and touching or
     * overlapping along (within [bridge]). Where the scan lines step across a tilted rule's own pixel steps, a rule is found once
     * whole and again as pieces on the scan line beside it; the longest is taken first and swallows its pieces.
     */
    private fun joined(found: List<Found>, bridge: Int): List<Found> {
        val out = ArrayList<Found>()
        for (line in found.sortedByDescending { it.to - it.from }) {
            val index = out.indexOfFirst {
                abs(it.at - line.at) <= NEAR && line.from <= it.to + bridge && line.to >= it.from - bridge
            }
            if (index < 0) {
                out.add(line)
            } else {
                val kept = out[index]
                val keptLength = (kept.to - kept.from).toFloat()
                val lineLength = (line.to - line.from).toFloat()
                val at = (kept.at * keptLength + line.at * lineLength) / max(1f, keptLength + lineLength)
                out[index] = Found(at, minOf(kept.from, line.from), maxOf(kept.to, line.to))
            }
        }
        return out.sortedBy { it.at }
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

    /** The steepest tilt looked for, either way: a page askew by more than this needs its crop fixed, not its rules found. */
    internal const val MAX_TILT_DEGREES = 3.0
    internal const val TILT_STEP_DEGREES = 0.1

    /** The tilt is measured on every this-many-th pixel each way. */
    internal const val SAMPLE_STEP = 4

    /** With fewer inked samples than this there is nothing to measure a tilt on. */
    internal const val MIN_TILT_SAMPLES = 50

    /** Pieces of one rule lie within this many pixels of each other across it. */
    private const val NEAR = 3f
}
