// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stitch

import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.TextFold
import kotlin.math.roundToInt

/**
 * How much of a lower piece repeats the upper one, read from their text (M1 1.18-02).
 *
 * The pixels find the overlap of two pieces of a till roll by laying one on the other, but a roll of lines that look alike -
 * a column of prices, the same item twice - can fit at more than one place, and the stitcher then refuses rather than guess.
 * The words settle it: the lines at the top of the lower piece are lines at the bottom of the upper one, in the same order,
 * and the longest such run says where the two pieces meet. The answer is a hint for the stitcher, which still checks the
 * pixels there; it never joins on the text alone.
 */
object TextOverlap {
    /**
     * The overlap in rows of the lower piece's picture (both are [upperHeight] and [lowerHeight] rows tall, in the same scale),
     * or null when the text does not show one: too few lines in common, or a run that is not at the upper piece's bottom.
     */
    fun estimate(upper: OcrPageResult, lower: OcrPageResult, upperHeight: Int, lowerHeight: Int): Int? {
        val a = linesOf(upper)
        val b = linesOf(lower)
        if (a.isEmpty() || b.isEmpty()) return null
        var best: Pair<Int, Int>? = null
        var bestRun = 0
        // Each line of the upper piece that could be where one of the lower piece's first lines is. The first line of the
        // lower piece and the last of the upper may be cut through by the frame's edge and read differently, so each may be
        // passed over.
        for (first in 0..minOf(1, b.size - 1)) {
            for (start in a.indices) {
                var run = 0
                while (start + run < a.size && first + run < b.size && a[start + run].text == b[first + run].text) run++
                // The run must reach (nearly) the bottom of the upper piece: below it, the upper piece has nothing the lower
                // piece repeats, so a run that stops short is a coincidence.
                val reachesBottom = start + run >= a.size - 1
                if (run >= MIN_RUN && reachesBottom && run > bestRun) {
                    bestRun = run
                    best = start to first
                }
            }
        }
        val (i, j) = best ?: return null
        // Where the matched line is in each piece: A's row top + r is B's row r, so the overlap is A's height less the gap.
        val yA = a[i].top * upperHeight
        val yB = b[j].top * lowerHeight
        val overlap = (upperHeight - yA + yB).roundToInt()
        return overlap.takeIf { it in 1 until minOf(upperHeight, lowerHeight) }
    }

    private class Line(val text: String, val top: Float)

    /** The page's lines top to bottom, folded so a case or accent read differently in each piece still matches. */
    private fun linesOf(result: OcrPageResult): List<Line> =
        result.lines.mapNotNull { line ->
            val box = line.bounds ?: return@mapNotNull null
            val text = TextFold.of(line.text).filter { !it.isWhitespace() }
            if (text.length < MIN_CHARS) null else Line(text, box[1])
        }.sortedBy { it.top }

    /** Lines in common needed to call it an overlap: one short line can repeat anywhere on a receipt. */
    private const val MIN_RUN = 2

    /** A line shorter than this (a lone price, a dash) says too little to match on. */
    private const val MIN_CHARS = 4
}
