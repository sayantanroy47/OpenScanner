// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes a JPEG the right way up (M1 1.3-04).
 *
 * `BitmapFactory` ignores the EXIF orientation tag, and a captured original carries its rotation there: the
 * camera hands over the sensor's picture and says how to turn it. A quad stored as a fraction of the upright
 * picture, a thumbnail and an export all have to agree on what "up" means, and this is the one decoder they
 * share so that they cannot disagree.
 */
object UprightBitmap {
    /**
     * Decodes [jpeg] at no more than [maxEdge] on the long side (0 for full size), turned upright. The result never exceeds
     * [maxEdge]: BitmapFactory samples in powers of two, so the decode may be up to twice that and is then scaled down.
     */
    fun decode(jpeg: ByteArray, maxEdge: Int = 0): Bitmap? {
        val orientation = readOrientation(ByteArrayInputStream(jpeg))
        val bitmap = decodeBytes(jpeg, maxEdge) ?: return null
        return fitAndTurn(bitmap, maxEdge, orientation)
    }

    /** Decodes the JPEG at [path], turned upright. */
    fun decodeFile(path: String, maxEdge: Int = 0): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        val orientation = file.inputStream().use { readOrientation(it) }
        val options = pixelOptions()
        if (maxEdge > 0) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            options.inSampleSize = sampleSizeFor(max(bounds.outWidth, bounds.outHeight), maxEdge)
        }
        val bitmap = BitmapFactory.decodeFile(path, options) ?: return null
        return fitAndTurn(bitmap, maxEdge, orientation)
    }

    /**
     * The width and the height of the picture at [path] once upright, read from its header; null when it cannot be read. A page's
     * own size ([app.openscanner.core.model.Page.width]) is its render's, not this.
     */
    fun sizeOf(path: String): Pair<Int, Int>? {
        val file = File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val onItsSide = degreesOf(file.inputStream().use { readOrientation(it) }) % 180 != 0
        return if (onItsSide) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
    }

    /**
     * The clockwise turn that makes [jpeg] upright, from its EXIF tag: 0, 90, 180 or 270.
     *
     * The mirror cases (2, 4, 5 and 7) are not a turn and are not in this number, but the transposing ones (5 and 7) still turn
     * the picture a quarter, so their 90 or 270 is what a size check needs. [uprightMatrix] carries the mirror as well.
     */
    fun rotationOf(jpeg: ByteArray): Int = degreesOf(readOrientation(ByteArrayInputStream(jpeg)))

    /** The EXIF orientation tag of a stream, or ORIENTATION_NORMAL when it cannot be read. */
    internal fun readOrientation(stream: java.io.InputStream): Int = runCatching {
        ExifInterface(stream).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /** The clockwise quarter-turn part of an EXIF [orientation], in degrees. */
    private fun degreesOf(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270
        else -> 0
    }

    /**
     * The transform that makes a picture with EXIF [orientation] upright, or null when it is already upright. Each mirror is
     * applied after its turn: 5 (transpose) is a quarter turn then a horizontal mirror, and 7 (transverse) a quarter turn then
     * a vertical mirror. A turn alone would leave these four orientations flipped.
     */
    internal fun uprightMatrix(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.postScale(1f, -1f)
            }

            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(90f)
                matrix.postScale(1f, -1f)
            }

            else -> {
                val degrees = degreesOf(orientation)
                if (degrees == 0) return null
                matrix.postRotate(degrees.toFloat())
            }
        }
        return matrix
    }

    /**
     * The decode options for pixels. A Display P3 original (most iPhone photos) is converted to sRGB as it is decoded: every
     * step after this reads the numbers as sRGB (the native filters, the JPEG encoder and the PDF's DeviceRGB), so a wide-gamut
     * bitmap would come out shifted. Without this, BitmapFactory keeps the file's own colour space.
     */
    private fun pixelOptions(): BitmapFactory.Options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    }

    private fun decodeBytes(jpeg: ByteArray, maxEdge: Int): Bitmap? {
        val options = pixelOptions()
        if (maxEdge > 0) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            options.inSampleSize = sampleSizeFor(max(bounds.outWidth, bounds.outHeight), maxEdge)
        }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    }

    /**
     * The largest power-of-two sample that still keeps [longest] at or above [maxEdge], so the decode is never smaller than
     * asked for. It can overshoot [maxEdge] by up to a factor of two, which [fitLongEdge] takes back.
     */
    private fun sampleSizeFor(longest: Int, maxEdge: Int): Int {
        var sample = 1
        while (longest / (sample * 2) >= maxEdge) sample *= 2
        return sample
    }

    /** [bitmap] scaled so its long side is no more than [maxEdge]; [bitmap] itself when it already fits or [maxEdge] is 0. */
    private fun fitLongEdge(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (maxEdge <= 0 || longest <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            max(1, (bitmap.width * scale).roundToInt()),
            max(1, (bitmap.height * scale).roundToInt()),
            true,
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    /**
     * [bitmap] fitted to [maxEdge] and turned upright in one draw. Scaling and then turning made a full-size copy for each
     * step, which for an EXIF-rotated camera original (the usual case) was an extra 37 MB bitmap per decode.
     */
    private fun fitAndTurn(bitmap: Bitmap, maxEdge: Int, orientation: Int): Bitmap {
        val upright = uprightMatrix(orientation) ?: return fitLongEdge(bitmap, maxEdge)
        val longest = max(bitmap.width, bitmap.height)
        val matrix = Matrix()
        if (maxEdge > 0 && longest > maxEdge) {
            val scale = maxEdge.toFloat() / longest
            matrix.setScale(scale, scale)
        }
        matrix.postConcat(upright)
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }
}
