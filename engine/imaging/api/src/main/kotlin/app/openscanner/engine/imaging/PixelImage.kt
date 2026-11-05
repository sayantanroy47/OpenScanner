// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

/**
 * A picture as pixels: [width] by [height], three bytes a pixel (red, green, blue), row by row (M1 1.17-01).
 *
 * The recipe's operations (`core/domain: ops`) work on this and not on a JPEG, so each is plain arithmetic that a host test
 * can run on a handful of pixels; the platform's decoder and encoder are behind [PixelCodec].
 */
class PixelImage(
    val width: Int,
    val height: Int,
    val rgb: ByteArray,
) {
    init {
        require(width > 0 && height > 0) { "an image must have positive dimensions, got ${width}x$height" }
        require(rgb.size == width * height * CHANNELS) {
            "expected ${width * height * CHANNELS} bytes for ${width}x$height RGB, got ${rgb.size}"
        }
    }

    fun red(x: Int, y: Int): Int = rgb[(y * width + x) * CHANNELS].toInt() and BYTE

    fun green(x: Int, y: Int): Int = rgb[(y * width + x) * CHANNELS + 1].toInt() and BYTE

    fun blue(x: Int, y: Int): Int = rgb[(y * width + x) * CHANNELS + 2].toInt() and BYTE

    /** The grey of a pixel, 0 to 255, by the usual weights. */
    fun grey(x: Int, y: Int): Int = (red(x, y) * R + green(x, y) * G + blue(x, y) * B) shr SHIFT

    fun set(x: Int, y: Int, red: Int, green: Int, blue: Int) {
        val at = (y * width + x) * CHANNELS
        rgb[at] = red.toByte()
        rgb[at + 1] = green.toByte()
        rgb[at + 2] = blue.toByte()
    }

    fun copy(): PixelImage = PixelImage(width, height, rgb.copyOf())

    /**
     * This picture no larger than [maxLongEdge] on its long side, each new pixel the average of the pixels it covers (an area
     * average, so print stays solid when it shrinks a lot); this picture itself when it already fits or [maxLongEdge] is 0.
     */
    fun scaledToLongEdge(maxLongEdge: Int): PixelImage {
        val longest = maxOf(width, height)
        if (maxLongEdge <= 0 || longest <= maxLongEdge) return this
        val scale = maxLongEdge.toDouble() / longest
        val outWidth = maxOf(1, kotlin.math.round(width * scale).toInt())
        val outHeight = maxOf(1, kotlin.math.round(height * scale).toInt())
        val out = ByteArray(outWidth * outHeight * CHANNELS)
        for (y in 0 until outHeight) {
            val top = (y.toLong() * height / outHeight).toInt()
            val bottom = maxOf(top + 1, ((y + 1).toLong() * height / outHeight).toInt())
            for (x in 0 until outWidth) {
                val left = (x.toLong() * width / outWidth).toInt()
                val right = maxOf(left + 1, ((x + 1).toLong() * width / outWidth).toInt())
                var red = 0
                var green = 0
                var blue = 0
                for (sy in top until bottom) {
                    var at = (sy * width + left) * CHANNELS
                    for (sx in left until right) {
                        red += rgb[at].toInt() and BYTE
                        green += rgb[at + 1].toInt() and BYTE
                        blue += rgb[at + 2].toInt() and BYTE
                        at += CHANNELS
                    }
                }
                val count = (bottom - top) * (right - left)
                val to = (y * outWidth + x) * CHANNELS
                out[to] = ((red + count / 2) / count).toByte()
                out[to + 1] = ((green + count / 2) / count).toByte()
                out[to + 2] = ((blue + count / 2) / count).toByte()
            }
        }
        return PixelImage(outWidth, outHeight, out)
    }

    companion object {
        const val CHANNELS = 3
        private const val BYTE = 0xFF
        private const val R = 77
        private const val G = 150
        private const val B = 29
        private const val SHIFT = 8

        /** A picture of one colour. */
        fun filled(width: Int, height: Int, red: Int, green: Int, blue: Int): PixelImage {
            val image = PixelImage(width, height, ByteArray(width * height * CHANNELS))
            for (y in 0 until height) for (x in 0 until width) image.set(x, y, red, green, blue)
            return image
        }
    }
}

/** Turns a JPEG into pixels and back. The platform's is native and fast; a test's may be anything that round-trips. */
interface PixelCodec {
    /** The pixels of [jpeg], or null when it cannot be decoded. */
    fun decode(jpeg: ByteArray): PixelImage?

    /**
     * The pixels of [jpeg] at no more than [maxLongEdgePx] on the long side (A12c-316). The platform's codec decodes at that
     * size, so a 50-megapixel photograph is never held at full size; the default decodes in full and then shrinks.
     */
    fun decode(jpeg: ByteArray, maxLongEdgePx: Int): PixelImage? = decode(jpeg)?.scaledToLongEdge(maxLongEdgePx)

    /** [image] as a JPEG at [quality] (0 to 100), or null when it cannot be encoded. */
    fun encode(image: PixelImage, quality: Int): ByteArray?
}
