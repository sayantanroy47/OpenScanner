// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.openscanner.engine.imaging.PixelImage
import java.io.File

/**
 * A page's picture decoded small, for the page fingerprint and the blank check (M6 6.3, FR-AI-016).
 *
 * The picture is usually the page's thumbnail, which is a WebP; the native codec reads JPEG only, so it gave nothing for every
 * page, no fingerprint was ever kept, and no duplicate could be found. The platform decoder reads both, and it is asked for a
 * picture no larger than it needs, so a render or an original that stands in for a missing thumbnail costs little memory.
 */
internal object PagePixels {
    /** The longest edge decoded; a fingerprint is nine by eight samples, and the blank check needs no more than this. */
    private const val MAX_EDGE_PX = 512

    fun decode(file: File, maxEdgePx: Int = MAX_EDGE_PX): PixelImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdgePx) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            val argb = IntArray(width * height)
            bitmap.getPixels(argb, 0, width, 0, 0, width, height)
            val rgb = ByteArray(argb.size * PixelImage.CHANNELS)
            argb.forEachIndexed { index, colour ->
                val at = index * PixelImage.CHANNELS
                rgb[at] = (colour shr 16).toByte()
                rgb[at + 1] = (colour shr 8).toByte()
                rgb[at + 2] = colour.toByte()
            }
            PixelImage(width, height, rgb)
        } finally {
            bitmap.recycle()
        }
    }
}
