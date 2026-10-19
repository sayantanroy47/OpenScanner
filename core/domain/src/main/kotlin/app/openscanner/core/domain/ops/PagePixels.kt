// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.engine.imaging.PixelImage
import kotlin.math.max
import kotlin.math.min

/**
 * Shared arithmetic of the clean-up operations (M1 1.19-01): what the paper is, where the ink is, and how to look at a big
 * picture without touching all of it.
 */
internal object PagePixels {
    /** The grey of every pixel, 0 to 255, row by row. */
    fun grey(image: PixelImage): ByteArray {
        val out = ByteArray(image.width * image.height)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                out[y * image.width + x] =
                    image.grey(x, y).toByte()
            }
        }
        return out
    }

    /**
     * The paper's brightness under each pixel: the picture's own large-scale lightness, found by a box average over a window
     * of [radius] on a shrunk copy and grown back, with the ink taken out of it by working on the lighter half of each block.
     * A shadow across a page or a faded yellowing shows up here and is what a flat-field correction divides out.
     */
    fun background(grey: ByteArray, width: Int, height: Int, radius: Int): FloatArray {
        // Blocks wide enough that a rule or a stroke of a few pixels never fills one, so each still has paper in it.
        val block = max(2, radius / BLOCK_DIVISOR)
        val bw = (width + block - 1) / block
        val bh = (height + block - 1) / block
        // Each block is represented by a high percentile of its pixels: paper, not ink.
        val coarse = FloatArray(bw * bh)
        val histogram = IntArray(256)
        for (by in 0 until bh) {
            for (bx in 0 until bw) {
                histogram.fill(0)
                var count = 0
                for (y in by * block until min(height, (by + 1) * block)) {
                    for (x in bx * block until min(width, (bx + 1) * block)) {
                        histogram[grey[y * width + x].toInt() and 0xFF]++
                        count++
                    }
                }
                var seen = 0
                var level = 255
                val target = count * PAPER_PERCENTILE
                while (level > 0 && seen < count - target) seen += histogram[level--]
                coarse[by * bw + bx] = level.toFloat()
            }
        }
        // Smooth the blocks with a box average, then read each pixel from them by bilinear interpolation.
        val smooth = boxBlur(coarse, bw, bh, max(1, radius / block))
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            val fy = ((y + 0.5f) / block - 0.5f).coerceIn(0f, bh - 1f)
            val y0 = fy.toInt()
            val y1 = min(bh - 1, y0 + 1)
            val ty = fy - y0
            for (x in 0 until width) {
                val fx = ((x + 0.5f) / block - 0.5f).coerceIn(0f, bw - 1f)
                val x0 = fx.toInt()
                val x1 = min(bw - 1, x0 + 1)
                val tx = fx - x0
                val top = smooth[y0 * bw + x0] * (1 - tx) + smooth[y0 * bw + x1] * tx
                val bottom = smooth[y1 * bw + x0] * (1 - tx) + smooth[y1 * bw + x1] * tx
                out[y * width + x] = top * (1 - ty) + bottom * ty
            }
        }
        return out
    }

    fun boxBlur(source: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val horizontal = FloatArray(w * h)
        for (y in 0 until h) {
            var sum = 0f
            var count = 0
            for (x in 0 until min(w, radius)) {
                sum += source[y * w + x]
                count++
            }
            for (x in 0 until w) {
                val enter = x + radius
                val leave = x - radius - 1
                if (enter < w) {
                    sum += source[y * w + enter]
                    count++
                }
                if (leave >= 0) {
                    sum -= source[y * w + leave]
                    count--
                }
                horizontal[y * w + x] = sum / count
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            var sum = 0f
            var count = 0
            for (y in 0 until min(h, radius)) {
                sum += horizontal[y * w + x]
                count++
            }
            for (y in 0 until h) {
                val enter = y + radius
                val leave = y - radius - 1
                if (enter < h) {
                    sum += horizontal[enter * w + x]
                    count++
                }
                if (leave >= 0) {
                    sum -= horizontal[leave * w + x]
                    count--
                }
                out[y * w + x] = sum / count
            }
        }
        return out
    }

    /** True where a pixel is clearly darker than the paper under it: [share] of the paper's brightness or less. */
    fun inkMask(grey: ByteArray, background: FloatArray, share: Float): BooleanArray =
        BooleanArray(grey.size) { (grey[it].toInt() and 0xFF) < background[it] * share }

    private const val BLOCK_DIVISOR = 3
    private const val PAPER_PERCENTILE = 0.88f
}
