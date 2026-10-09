// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage

/** [PixelCodec] on libjpeg-turbo ([JpegCodec]): the one every recipe operation reads and writes through (M1 1.17-01). */
object NativePixelCodec : PixelCodec {
    override fun decode(jpeg: ByteArray): PixelImage? =
        JpegCodec.decode(jpeg).getOrNull()?.let { PixelImage(it.width, it.height, it.pixels) }

    override fun encode(image: PixelImage, quality: Int): ByteArray? =
        JpegCodec.encode(RgbImage(image.width, image.height, image.rgb), quality).getOrNull()
}
