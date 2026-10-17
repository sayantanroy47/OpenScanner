// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.engine.imaging.PixelImage

/**
 * A picture shrunk to a small grid of grey values, each the mean of the block of pixels it covers (M6 6.3).
 *
 * The blocks are whole-number ranges, so a 1000-pixel side and a 9-cell grid give blocks of 111 or 112 pixels, and every pixel
 * is in exactly one cell. Shrinking first is what makes the hashes and the ink count cheap and steady: the same page scanned at
 * two resolutions gives the same grid.
 */
object GreyGrid {
    /** The grey values of [image] on a [columns] by [rows] grid, row by row. */
    fun of(image: PixelImage, columns: Int, rows: Int): IntArray {
        require(columns > 0 && rows > 0) { "a grid needs cells, got ${columns}x$rows" }
        val out = IntArray(columns * rows)
        for (row in 0 until rows) {
            val y0 = row * image.height / rows
            val y1 = maxOf(y0 + 1, (row + 1) * image.height / rows)
            for (column in 0 until columns) {
                val x0 = column * image.width / columns
                val x1 = maxOf(x0 + 1, (column + 1) * image.width / columns)
                var sum = 0L
                var count = 0
                for (y in y0 until minOf(y1, image.height)) {
                    for (x in x0 until minOf(x1, image.width)) {
                        sum += image.grey(x, y)
                        count++
                    }
                }
                out[row * columns + column] = if (count == 0) 0 else (sum / count).toInt()
            }
        }
        return out
    }
}

/**
 * The difference hash of a page's picture (M6 6.3, FR-AI-016): 64 bits, one for each cell that is lighter than the cell to its right,
 * taken on a nine by nine grid, so eight comparisons on each of eight rows. Two scans of the same page differ in a few bits; two
 * different pages differ in about half.
 * It is not changed by a brighter or darker scan, because only the differences between neighbouring cells are kept.
 */
object PerceptualHash {
    fun dHash(image: PixelImage): Long {
        val grid = GreyGrid.of(image, COLUMNS, ROWS)
        var hash = 0L
        var bit = 0
        for (row in 0 until ROWS - 1) {
            for (column in 0 until COLUMNS - 1) {
                val here = grid[row * COLUMNS + column]
                val right = grid[row * COLUMNS + column + 1]
                if (here > right) hash = hash or (1L shl bit)
                bit++
            }
        }
        return hash
    }

    /** How many bits two hashes differ in: 0 for the same picture, about 32 for unrelated ones. */
    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    private const val COLUMNS = 9
    private const val ROWS = 9
}

/**
 * Whether a page is blank (M6 6.3, FR-AI-016): no text was read from it and almost no pixel of its middle differs from the
 * paper. The paper is the most common grey in the middle of the page, so a grey page, a cream page or a yellowed one is judged
 * against its own background. The margins are ignored: a scanner's edge is dark on every page and is not ink.
 *
 * A page with any recognised word is never blank, so a short note, a signature or a single line is kept.
 */
object BlankPages {
    /** How far a pixel's grey must be from the paper to count as ink. */
    const val INK_DIFFERENCE: Int = 60

    /** The most ink, as a fraction of the middle of the page, that a blank page may have. */
    const val MAX_INK_FRACTION: Double = 0.002

    /**
     * The least grey the paper may be and still be paper. A page that is dark all over is a photograph or a frame, not a sheet
     * someone forgot to write on, so it is never blank.
     */
    const val MIN_PAPER_GREY: Int = 150

    private const val COLUMNS = 96
    private const val ROWS = 128
    private const val MARGIN = 0.06

    fun isBlank(image: PixelImage, wordCount: Int): Boolean {
        if (wordCount > 0) return false
        val grid = GreyGrid.of(image, COLUMNS, ROWS)
        val left = (COLUMNS * MARGIN).toInt()
        val right = COLUMNS - left
        val top = (ROWS * MARGIN).toInt()
        val bottom = ROWS - top
        val middle = ArrayList<Int>((right - left) * (bottom - top))
        for (row in top until bottom) for (column in left until right) middle += grid[row * COLUMNS + column]
        val paper = middle.sorted()[middle.size / 2]
        if (paper < MIN_PAPER_GREY) return false
        val ink = middle.count { kotlin.math.abs(it - paper) > INK_DIFFERENCE }
        return ink.toDouble() / middle.size < MAX_INK_FRACTION
    }
}
