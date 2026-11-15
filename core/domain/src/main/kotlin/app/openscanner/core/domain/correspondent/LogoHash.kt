// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import kotlinx.coroutines.CancellationException

/**
 * The perceptual hash of a letterhead (M6 6.1-04, FR-AI-006): a difference hash (dHash) of the top band of the first page.
 *
 * The page is scaled by the imaging engine ([ImageOps.thumbnail]) and decoded by its codec, so the pixels are the engine's. The band is
 * the top fifth of the page, where a sender's logo sits. The hash is 64 bits: the band is averaged into a grid of eight rows by nine
 * columns, and each bit says whether a cell is lighter than the one to its right. Two letterheads of the same sender differ by only a
 * few bits even when one is scanned a little larger or darker; unrelated letterheads differ by about half of them.
 *
 * It is one signal among the correspondent's others and never applies on its own: a logo that looks alike is a reason to propose a
 * correspondent, not a reason to file a document under it.
 */
object LogoHash {
    /** The fraction of the page's height the letterhead band covers, from the top. */
    const val BAND_FRACTION: Float = 0.2f

    /** The longest edge the page is scaled to before hashing. */
    const val THUMB_EDGE: Int = 320

    /** Two hashes at this Hamming distance or less are the same letterhead. Of 64 bits. */
    const val MAX_DISTANCE: Int = 10

    private const val COLUMNS = 9
    private const val ROWS = 8

    /**
     * The least spread, in grey levels, between the brightest and the darkest cell of a band that counts as a letterhead. A band with less
     * is blank or whitened paper: every bit of its hash is the same, so two blank pages would otherwise match each other.
     */
    const val MIN_SPREAD: Int = 12

    /** The difference hash of the top [bandRows] rows of [image], or of the whole picture when [bandRows] is larger than it. */
    fun dHash(image: PixelImage, bandRows: Int = image.height): Long = hashOf(cellsOf(image, bandRows))

    private fun cellsOf(image: PixelImage, bandRows: Int): Array<IntArray> {
        val rows = bandRows.coerceIn(1, image.height)
        val cells = Array(ROWS) { IntArray(COLUMNS) }
        for (row in 0 until ROWS) {
            val y0 = row * rows / ROWS
            val y1 = maxOf(y0 + 1, (row + 1) * rows / ROWS)
            for (column in 0 until COLUMNS) {
                val x0 = column * image.width / COLUMNS
                val x1 = maxOf(x0 + 1, (column + 1) * image.width / COLUMNS)
                var sum = 0
                var count = 0
                for (y in y0 until minOf(y1, rows)) {
                    for (x in x0 until minOf(x1, image.width)) {
                        sum += image.grey(x, y)
                        count++
                    }
                }
                cells[row][column] = if (count == 0) 0 else sum / count
            }
        }
        return cells
    }

    private fun hashOf(cells: Array<IntArray>): Long {
        var bits = 0L
        for (row in 0 until ROWS) {
            for (column in 0 until COLUMNS - 1) {
                bits = (bits shl 1) or (if (cells[row][column] > cells[row][column + 1]) 1L else 0L)
            }
        }
        return bits
    }

    /** How many of the 64 bits differ between two hashes. */
    fun distance(a: Long, b: Long): Int = (a xor b).countOneBits()

    /** True when [a] and [b] are the same letterhead by the threshold. */
    fun same(a: Long, b: Long): Boolean = distance(a, b) <= MAX_DISTANCE

    /**
     * The letterhead hash of a page given as a JPEG: scaled by [images], decoded by [codec], and hashed over its top band. Null when
     * the page cannot be scaled or decoded, or when its top band is blank ([MIN_SPREAD]): a page with no hash rather than an error.
     */
    suspend fun ofFirstPage(jpeg: ByteArray, images: ImageOps, codec: PixelCodec): Long? {
        // A cancelled caller must stop here: a cancellation is not a page that cannot be hashed, so it is not swallowed.
        val scaled = try {
            images.thumbnail(jpeg, THUMB_EDGE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return null
        }
        val pixels = codec.decode(scaled.jpeg) ?: return null
        return bandHash(pixels, bandRows = (pixels.height * BAND_FRACTION).toInt().coerceAtLeast(1))
    }

    /** The hash of the top [bandRows] rows, or null when the band is blank: its cells are all within [MIN_SPREAD] of each other. */
    internal fun bandHash(image: PixelImage, bandRows: Int): Long? {
        val cells = cellsOf(image, bandRows)
        val brightest = cells.maxOf { row -> row.max() }
        val darkest = cells.minOf { row -> row.min() }
        return if (brightest - darkest < MIN_SPREAD) null else hashOf(cells)
    }
}
