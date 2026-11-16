// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * The eraser's magic wand (M1 1.19-02): a tap on a mark selects the mark - every pixel joined to the one tapped whose colour is
 * within [tolerance] of it - and the selection becomes ordinary eraser strokes, so it is filled from the paper around it like a
 * brushed one, stored the same way and undone the same way.
 *
 * The selection is turned into strokes a band of rows at a time: each run of selected pixels in a band is one stroke across it,
 * as wide as the band, so the strokes cover the selection and spill only a band's height past its edges. A selection that is
 * most of the picture (the paper itself was tapped) is refused: erasing the page is not what a tap means.
 */
object MagicWand {
    /** What a tap selected: the strokes that cover it, or why it selected nothing that can be erased. */
    sealed interface Outcome {
        class Selected(val strokes: List<BrushStroke>) : Outcome

        /** The tap selected more than the wand is for: the paper itself, which a tap is not meant to erase. */
        data object TooMuch : Outcome

        /** There was no picture to tap, or the tap was outside it. */
        data object NoPicture : Outcome
    }

    /**
     * The strokes that cover what a tap at ([seedX], [seedY]) in thousandths selects in an [argb] picture of [width] x [height],
     * or an empty list when it selects nothing or too much. [outcome] says which, so the screen can tell the person.
     */
    fun select(
        width: Int,
        height: Int,
        argb: IntArray,
        seedX: Int,
        seedY: Int,
        tolerance: Int = DEFAULT_TOLERANCE,
    ): List<BrushStroke> = (outcome(width, height, argb, seedX, seedY, tolerance) as? Outcome.Selected)?.strokes.orEmpty()

    /** [select], with the reason a tap selects nothing that can be erased. */
    fun outcome(
        width: Int,
        height: Int,
        argb: IntArray,
        seedX: Int,
        seedY: Int,
        tolerance: Int = DEFAULT_TOLERANCE,
    ): Outcome {
        if (width <= 0 || height <= 0 || argb.size < width * height) return Outcome.NoPicture
        val sx = (seedX * (width - 1) / BrushPaths.THOUSAND).coerceIn(0, width - 1)
        val sy = (seedY * (height - 1) / BrushPaths.THOUSAND).coerceIn(0, height - 1)
        val seed = argb[sy * width + sx]
        val selected = BooleanArray(width * height)
        val queue = IntArray(width * height)
        var head = 0
        var tail = 0
        queue[tail++] = sy * width + sx
        selected[sy * width + sx] = true
        val limit = (width * height * MAX_SHARE).toInt()
        var count = 1
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            // Left, right, up, down. Written out, so the fill makes no pair of coordinates for each pixel it reaches.
            for (direction in 0 until 4) {
                val nx = if (direction == 0)
                    x - 1
                else if (direction == 1)
                    x + 1
                else
                    x
                val ny = if (direction == 2)
                    y - 1
                else if (direction == 3)
                    y + 1
                else
                    y
                if (nx !in 0 until width || ny !in 0 until height) continue
                val next = ny * width + nx
                if (selected[next] || !near(argb[next], seed, tolerance)) continue
                selected[next] = true
                queue[tail++] = next
                if (++count > limit) return Outcome.TooMuch
            }
        }
        return Outcome.Selected(strokes(width, height, selected))
    }

    private fun strokes(width: Int, height: Int, selected: BooleanArray): List<BrushStroke> {
        val band = max(1, height / BANDS)
        // A disc a band and a half across covers its band's rows wherever the stroke's centre line runs.
        val radius = ceil(band * RADIUS_PER_BAND * BrushPaths.THOUSAND / width).toInt()
            .coerceIn(1, BrushPaths.MAX_RADIUS)
        val out = ArrayList<BrushStroke>()
        var top = 0
        while (top < height) {
            val rows = top until minOf(height, top + band)
            val column = BooleanArray(width) { x -> rows.any { y -> selected[y * width + x] } }
            val y = (top + band / 2).coerceAtMost(height - 1) * BrushPaths.THOUSAND / (height - 1).coerceAtLeast(1)
            var x = 0
            while (x < width) {
                if (!column[x]) {
                    x++
                    continue
                }
                val start = x
                while (x < width && column[x]) x++
                val from = start * BrushPaths.THOUSAND / (width - 1).coerceAtLeast(1)
                val to = (x - 1) * BrushPaths.THOUSAND / (width - 1).coerceAtLeast(1)
                out += BrushStroke(radius, listOf(from to y, to to y))
            }
            top += band
        }
        return out
    }

    private fun near(a: Int, b: Int, tolerance: Int): Boolean =
        abs((a shr RED and BYTE) - (b shr RED and BYTE)) <= tolerance &&
            abs((a shr GREEN and BYTE) - (b shr GREEN and BYTE)) <= tolerance &&
            abs((a and BYTE) - (b and BYTE)) <= tolerance

    const val DEFAULT_TOLERANCE = 40

    /** The most of the picture a tap may select. */
    private const val MAX_SHARE = 0.35f
    private const val BANDS = 120
    private const val RADIUS_PER_BAND = 0.75f
    private const val RED = 16
    private const val GREEN = 8
    private const val BYTE = 0xFF
}
