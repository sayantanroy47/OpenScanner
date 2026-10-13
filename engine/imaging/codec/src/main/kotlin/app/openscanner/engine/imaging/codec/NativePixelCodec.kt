// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage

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
        return turned(image, UprightBitmap.rotationOf(jpeg))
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
                val (nx, ny) = when (quarters) {
                    1 -> (h - 1 - y) to x
                    2 -> (w - 1 - x) to (h - 1 - y)
                    else -> y to (w - 1 - x)
                }
                val from = (y * w + x) * PixelImage.CHANNELS
                val to = (ny * outW + nx) * PixelImage.CHANNELS
                out[to] = src[from]
                out[to + 1] = src[from + 1]
                out[to + 2] = src[from + 2]
            }
        }
        return PixelImage(outW, outH, out)
    }

    private const val QUARTER = 90
}
