// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import androidx.exifinterface.media.ExifInterface
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import java.io.ByteArrayInputStream

/**
 * [PixelCodec] on libjpeg-turbo ([JpegCodec]): the one every recipe operation reads and writes through (M1 1.17-01).
 *
 * A picture is decoded **upright**: a camera's JPEG keeps its turn in its EXIF tag, which libjpeg-turbo does not read, and an
 * untouched page's render is its original (`PageRenderer` writes nothing when no step changed it). Without the turn, the ID
 * photo maker, a stitch and a glare fusion were handed a phone photograph lying on its side. What this codec writes has no
 * tag, so a picture it made comes back as it was.
 */
object NativePixelCodec : PixelCodec {
    override fun decode(jpeg: ByteArray): PixelImage? {
        val image =
            JpegCodec.decode(jpeg).getOrNull()?.let { PixelImage(it.width, it.height, it.pixels) } ?: return null
        return oriented(image, orientationOf(jpeg))
    }

    /**
     * [jpeg] decoded at no more than [maxLongEdgePx] on its long side (A12c-316): the platform decoder samples while it reads,
     * so the full-size picture never exists, and the result is upright and in sRGB like every other decode in the app
     * ([UprightBitmap]). Read into RGB a row at a time. A picture that decoder refuses goes through the full decode instead.
     */
    override fun decode(jpeg: ByteArray, maxLongEdgePx: Int): PixelImage? {
        if (maxLongEdgePx <= 0) return decode(jpeg)
        val bitmap = UprightBitmap.decode(jpeg, maxLongEdgePx) ?: return decode(jpeg)?.scaledToLongEdge(maxLongEdgePx)
        try {
            val width = bitmap.width
            val height = bitmap.height
            val rgb = ByteArray(width * height * PixelImage.CHANNELS)
            val row = IntArray(width)
            for (y in 0 until height) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                var at = y * width * PixelImage.CHANNELS
                for (pixel in row) {
                    rgb[at] = (pixel shr RED_SHIFT).toByte()
                    rgb[at + 1] = (pixel shr GREEN_SHIFT).toByte()
                    rgb[at + 2] = pixel.toByte()
                    at += PixelImage.CHANNELS
                }
            }
            return PixelImage(width, height, rgb)
        } finally {
            bitmap.recycle()
        }
    }

    /** The EXIF orientation tag of [jpeg], or ORIENTATION_NORMAL when it cannot be read. */
    private fun orientationOf(jpeg: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(jpeg)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /**
     * [image] made upright from its EXIF [orientation], the same picture `UprightBitmap` makes on the Android side: the quarter
     * turn first, then the mirror. The mirror orientations (2, 4, 5 and 7) are not turns, and without them those pictures came
     * out reversed.
     */
    internal fun oriented(image: PixelImage, orientation: Int): PixelImage {
        val (degrees, mirrorX, mirrorY) = when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Triple(0, true, false)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> Triple(0, false, true)
            ExifInterface.ORIENTATION_TRANSPOSE -> Triple(90, true, false)
            ExifInterface.ORIENTATION_TRANSVERSE -> Triple(90, false, true)
            ExifInterface.ORIENTATION_ROTATE_90 -> Triple(90, false, false)
            ExifInterface.ORIENTATION_ROTATE_180 -> Triple(180, false, false)
            ExifInterface.ORIENTATION_ROTATE_270 -> Triple(270, false, false)
            else -> Triple(0, false, false)
        }
        return mirrored(turned(image, degrees), mirrorX, mirrorY)
    }

    /** [image] flipped across its width when [mirrorX] and across its height when [mirrorY]; [image] itself when neither. */
    private fun mirrored(image: PixelImage, mirrorX: Boolean, mirrorY: Boolean): PixelImage {
        if (!mirrorX && !mirrorY) return image
        val w = image.width
        val h = image.height
        val src = image.rgb
        val out = ByteArray(w * h * PixelImage.CHANNELS)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val nx = if (mirrorX) w - 1 - x else x
                val ny = if (mirrorY) h - 1 - y else y
                val from = (y * w + x) * PixelImage.CHANNELS
                val to = (ny * w + nx) * PixelImage.CHANNELS
                out[to] = src[from]
                out[to + 1] = src[from + 1]
                out[to + 2] = src[from + 2]
            }
        }
        return PixelImage(w, h, out)
    }

    override fun encode(image: PixelImage, quality: Int): ByteArray? =
        JpegCodec.encode(RgbImage(image.width, image.height, image.rgb), quality).getOrNull()

    /** [image] turned [degrees] clockwise (0, 90, 180 or 270). */
    internal fun turned(image: PixelImage, degrees: Int): PixelImage {
        val quarters = ((degrees / QUARTER) % 4 + 4) % 4
        if (quarters == 0) return image
        val w = image.width
        val h = image.height
        val outW = if (quarters % 2 == 1) h else w
        val outH = if (quarters % 2 == 1) w else h
        val src = image.rgb
        val out = ByteArray(outW * outH * PixelImage.CHANNELS)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Plain Int arithmetic per case: a Pair here was two boxed Integers and a Pair for every pixel of a 12 MP page.
                val target = when (quarters) {
                    1 -> x * outW + (h - 1 - y)
                    2 -> (h - 1 - y) * outW + (w - 1 - x)
                    else -> (w - 1 - x) * outW + y
                }
                val from = (y * w + x) * PixelImage.CHANNELS
                val to = target * PixelImage.CHANNELS
                out[to] = src[from]
                out[to + 1] = src[from + 1]
                out[to + 2] = src[from + 2]
            }
        }
        return PixelImage(outW, outH, out)
    }

    private const val QUARTER = 90
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
}
