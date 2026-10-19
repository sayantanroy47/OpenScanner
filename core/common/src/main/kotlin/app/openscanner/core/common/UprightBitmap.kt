// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.max

/**
 * Decodes a JPEG the right way up (M1 1.3-04).
 *
 * `BitmapFactory` ignores the EXIF orientation tag, and a captured original carries its rotation there: the
 * camera hands over the sensor's picture and says how to turn it. A quad stored as a fraction of the upright
 * picture, a thumbnail and an export all have to agree on what "up" means, and this is the one decoder they
 * share so that they cannot disagree.
 */
object UprightBitmap {
    /** Decodes [jpeg] at no more than [maxEdge] on the long side (0 for full size), turned upright. */
    fun decode(jpeg: ByteArray, maxEdge: Int = 0): Bitmap? {
        val rotation = rotationOf(ByteArrayInputStream(jpeg))
        val bitmap = decodeBytes(jpeg, maxEdge) ?: return null
        return turn(bitmap, rotation)
    }

    /** Decodes the JPEG at [path], turned upright. */
    fun decodeFile(path: String, maxEdge: Int = 0): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        val rotation = file.inputStream().use { rotationOf(it) }
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        if (maxEdge > 0) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            options.inSampleSize = sampleSizeFor(max(bounds.outWidth, bounds.outHeight), maxEdge)
        }
        val bitmap = BitmapFactory.decodeFile(path, options) ?: return null
        return turn(bitmap, rotation)
    }

    /** The clockwise turn that makes [jpeg] upright, from its EXIF tag. */
    fun rotationOf(jpeg: ByteArray): Int = rotationOf(ByteArrayInputStream(jpeg))

    internal fun rotationOf(stream: java.io.InputStream): Int = runCatching {
        when (
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        ) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    private fun decodeBytes(jpeg: ByteArray, maxEdge: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        if (maxEdge > 0) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            options.inSampleSize = sampleSizeFor(max(bounds.outWidth, bounds.outHeight), maxEdge)
        }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    }

    private fun sampleSizeFor(longest: Int, maxEdge: Int): Int {
        var sample = 1
        while (longest / (sample * 2) >= maxEdge) sample *= 2
        return sample
    }

    private fun turn(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }
}
