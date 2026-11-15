// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import kotlin.math.max
import kotlin.math.sqrt

/**
 * How much ink each column of a line's strip holds (round 4, DT7-C1).
 *
 * A column that crosses a letter has dark and light pixels in it; a column in the space between two words has only paper. The
 * spread of a column's brightness says which, whatever the paper's colour and whether the writing is dark on light or light on
 * dark, and a shadow or a ruled line that runs along the whole line raises every column alike. [WordSpan] finds the spaces between
 * words from it.
 */
internal object ColumnInk {
    /** Rows left out at the top and the bottom of the strip: the line's box takes in the tails of the lines above and below it. */
    private const val SKIP_ROWS_SHARE = 0.08f

    /**
     * The spread (standard deviation) of each column of the strip's green plane, one value per pixel of [width]. [planes] is the
     * strip as the recogniser is given it: three planes of [height] rows, each value in -1..1.
     */
    fun measure(planes: FloatArray, width: Int, height: Int): FloatArray {
        val out = FloatArray(width)
        val skip = (height * SKIP_ROWS_SHARE).toInt()
        val rows = height - 2 * skip
        if (rows <= 1) return out
        val green = height * width
        for (x in 0 until width) {
            var sum = 0f
            var squares = 0f
            for (y in skip until height - skip) {
                val v = planes[green + y * width + x]
                sum += v
                squares += v * v
            }
            val mean = sum / rows
            out[x] = sqrt(max(0f, squares / rows - mean * mean))
        }
        return out
    }
}
