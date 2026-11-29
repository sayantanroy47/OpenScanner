// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A colour picture as the recogniser sees it: [argb] is `width * height` packed pixels, row by row.
 *
 * It exists so the engine runs on the host as well as on a phone. On a device the pixels come from a decoded bitmap, in a
 * host test from a PNG; nothing in the engine knows which.
 */
internal class PixelImage(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size >= width * height) { "A ${width}x$height picture needs ${width * height} pixels" }
    }

    fun red(x: Int, y: Int) = argb[y * width + x] shr RED_SHIFT and BYTE
    fun green(x: Int, y: Int) = argb[y * width + x] shr GREEN_SHIFT and BYTE
    fun blue(x: Int, y: Int) = argb[y * width + x] and BYTE

    /**
     * The picture resized to [newWidth] x [newHeight] as three planes of floats in **blue, green, red** order - the order
     * PaddleOCR's own pipeline feeds its models, because it reads pictures with OpenCV - each value `(v / 255 - mean) / std`.
     *
     * Shrinking averages the source pixels each output pixel covers, so a thin stroke does not vanish or alias; enlarging
     * is bilinear.
     *
     * Only the rows [rowStart] to [rowEnd] (exclusive) of the resized picture are made, so a detector run in bands holds one band at
     * a time. They are returned channel-first, `3 * newWidth * (rowEnd - rowStart)` values, in a direct buffer in the platform's
     * byte order, which ONNX Runtime takes as it is rather than copying it into one of its own.
     */
    fun toPlanes(
        newWidth: Int,
        newHeight: Int,
        mean: FloatArray,
        std: FloatArray,
        rowStart: Int = 0,
        rowEnd: Int = newHeight,
    ): FloatBuffer {
        require(rowStart in 0 until rowEnd && rowEnd <= newHeight) { "Rows $rowStart to $rowEnd are not in a picture $newHeight high" }
        val rows = rowEnd - rowStart
        val plane = newWidth * rows
        val out = ByteBuffer.allocateDirect(CHANNELS * plane * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val scaleX = width.toFloat() / newWidth
        val scaleY = height.toFloat() / newHeight
        val colour = FloatArray(CHANNELS)
        for (oy in rowStart until rowEnd) {
            for (ox in 0 until newWidth) {
                sample(ox, oy, scaleX, scaleY, colour)
                val index = (oy - rowStart) * newWidth + ox
                // colour holds R, G, B; the model wants B, G, R.
                out.put(index, (colour[2] / MAX - mean[0]) / std[0])
                out.put(plane + index, (colour[1] / MAX - mean[1]) / std[1])
                out.put(2 * plane + index, (colour[0] / MAX - mean[2]) / std[2])
            }
        }
        return out
    }

    private fun sample(ox: Int, oy: Int, scaleX: Float, scaleY: Float, out: FloatArray) {
        if (scaleX > 1f || scaleY > 1f) {
            val x0 = floor(ox * scaleX).toInt().coerceIn(0, width - 1)
            val x1 = max(x0 + 1, min(width, ceil((ox + 1) * scaleX).toInt()))
            val y0 = floor(oy * scaleY).toInt().coerceIn(0, height - 1)
            val y1 = max(y0 + 1, min(height, ceil((oy + 1) * scaleY).toInt()))
            var r = 0
            var g = 0
            var b = 0
            for (y in y0 until y1) {
                val row = y * width
                for (x in x0 until x1) {
                    val p = argb[row + x]
                    r += p shr RED_SHIFT and BYTE
                    g += p shr GREEN_SHIFT and BYTE
                    b += p and BYTE
                }
            }
            val n = ((x1 - x0) * (y1 - y0)).toFloat()
            out[0] = r / n
            out[1] = g / n
            out[2] = b / n
        } else {
            bilinear((ox + HALF) * scaleX - HALF, (oy + HALF) * scaleY - HALF, out)
        }
    }

    /** The colour at a fractional position, bilinearly; the edge pixel is repeated outside the picture. */
    fun bilinear(x: Float, y: Float, out: FloatArray) {
        val fx = x.coerceIn(0f, (width - 1).toFloat())
        val fy = y.coerceIn(0f, (height - 1).toFloat())
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val ax = fx - x0
        val ay = fy - y0
        for (channel in 0 until CHANNELS) {
            val shift = RED_SHIFT - channel * GREEN_SHIFT
            val c00 = argb[y0 * width + x0] shr shift and BYTE
            val c10 = argb[y0 * width + x1] shr shift and BYTE
            val c01 = argb[y1 * width + x0] shr shift and BYTE
            val c11 = argb[y1 * width + x1] shr shift and BYTE
            out[channel] = (c00 * (1 - ax) + c10 * ax) * (1 - ay) + (c01 * (1 - ax) + c11 * ax) * ay
        }
    }

    /** A copy of the [width] x [height] part of this picture whose top-left corner is ([left], [top]). */
    fun crop(left: Int, top: Int, width: Int, height: Int): PixelImage {
        val out = IntArray(width * height)
        for (y in 0 until height) System.arraycopy(argb, (top + y) * this.width + left, out, y * width, width)
        return PixelImage(width, height, out)
    }

    companion object {
        const val CHANNELS = 3
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val BYTE = 0xFF
        private const val MAX = 255f
        private const val HALF = 0.5f
    }
}
