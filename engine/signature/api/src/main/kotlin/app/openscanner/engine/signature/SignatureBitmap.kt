// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

/**
 * A picture with transparency: [width] by [height] pixels, each one an ARGB int with straight (not premultiplied) alpha, rows
 * from the top (M3 3.4, FR-SIG-001).
 *
 * This is what every signature is once it has been drawn, typed, imported or photographed and cleaned up. It is plain data, so
 * the algorithms that work on it run on the host, and the platform bitmap is only a conversion at the edges.
 */
class SignatureBitmap(
    val width: Int,
    val height: Int,
    val argb: IntArray,
) {
    init {
        require(width > 0 && height > 0) { "A signature has positive dimensions, got ${width}x$height" }
        require(argb.size == width * height) { "Expected ${width * height} pixels for ${width}x$height, got ${argb.size}" }
    }

    /** The alpha of one pixel, 0 (see-through) to 255 (ink). */
    fun alphaAt(x: Int, y: Int): Int = argb[y * width + x] ushr ALPHA_SHIFT

    /** The red, green and blue of one pixel as 0xRRGGBB. */
    fun colourAt(x: Int, y: Int): Int = argb[y * width + x] and RGB_MASK

    /** True when no pixel has any alpha worth keeping. */
    fun isBlank(minAlpha: Int = 1): Boolean = argb.none { it ushr ALPHA_SHIFT >= minAlpha }

    /**
     * The picture cut down to the box that holds its ink, with [marginPx] of transparent border on each side (clipped to the
     * picture). Null when nothing reaches [minAlpha]: an image with no ink has no signature in it.
     */
    fun cropToInk(marginPx: Int = DEFAULT_MARGIN_PX, minAlpha: Int = DEFAULT_MIN_ALPHA): SignatureBitmap? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (argb[row + x] ushr ALPHA_SHIFT >= minAlpha) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    bottom = y
                }
            }
        }
        if (right < 0) return null
        val l = (left - marginPx).coerceAtLeast(0)
        val t = (top - marginPx).coerceAtLeast(0)
        val r = (right + marginPx).coerceAtMost(width - 1)
        val b = (bottom + marginPx).coerceAtMost(height - 1)
        val cropWidth = r - l + 1
        val cropHeight = b - t + 1
        val pixels = IntArray(cropWidth * cropHeight)
        for (y in 0 until cropHeight) {
            System.arraycopy(argb, (t + y) * width + l, pixels, y * cropWidth, cropWidth)
        }
        return SignatureBitmap(cropWidth, cropHeight, pixels)
    }

    /**
     * The same picture with every inked pixel set to [rgb] (0xRRGGBB). The alpha of each pixel is kept, so the ink's softness and
     * the transparent paper are unchanged; only the colour of the ink moves (FR-SIG-003: colour recolours the ink).
     */
    fun recoloured(rgb: Int): SignatureBitmap {
        require(rgb in 0..RGB_MASK) { "A colour is 0xRRGGBB" }
        val out = IntArray(argb.size) { i ->
            val alpha = argb[i] ushr ALPHA_SHIFT
            if (alpha == 0) 0 else (alpha shl ALPHA_SHIFT) or rgb
        }
        return SignatureBitmap(width, height, out)
    }

    /** The aspect ratio, width over height. */
    val aspect: Float get() = width.toFloat() / height.toFloat()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SignatureBitmap) return false
        return width == other.width && height == other.height && argb.contentEquals(other.argb)
    }

    override fun hashCode(): Int = (31 * (31 * width + height)) + argb.contentHashCode()

    companion object {
        const val ALPHA_SHIFT: Int = 24
        const val RGB_MASK: Int = 0xFFFFFF
        const val DEFAULT_MARGIN_PX: Int = 4
        const val DEFAULT_MIN_ALPHA: Int = 8

        /** A transparent picture of the given size. */
        fun transparent(width: Int, height: Int): SignatureBitmap = SignatureBitmap(width, height, IntArray(width * height))

        /**
         * A picture from RGBA bytes, four a pixel with straight alpha, rows from the top: the layout the PDF engine's tiles use.
         * [rgba] must hold exactly `width * height * 4` bytes.
         */
        fun fromRgba(width: Int, height: Int, rgba: ByteArray): SignatureBitmap {
            require(rgba.size == width * height * 4) { "An RGBA picture of ${width}x$height needs ${width * height * 4} bytes" }
            val pixels = IntArray(width * height)
            for (i in pixels.indices) {
                val at = i * 4
                pixels[i] = argb(
                    alpha = rgba[at + 3].toInt() and 0xFF,
                    red = rgba[at].toInt() and 0xFF,
                    green = rgba[at + 1].toInt() and 0xFF,
                    blue = rgba[at + 2].toInt() and 0xFF,
                )
            }
            return SignatureBitmap(width, height, pixels)
        }

        /** The ARGB int for one pixel, from its parts. Alpha and each channel are clamped to 0..255. */
        fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
            (alpha.coerceIn(0, 255) shl ALPHA_SHIFT) or
                (red.coerceIn(0, 255) shl 16) or
                (green.coerceIn(0, 255) shl 8) or
                blue.coerceIn(0, 255)
    }
}
