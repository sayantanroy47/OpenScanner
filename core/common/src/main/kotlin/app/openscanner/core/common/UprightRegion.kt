// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.Closeable
import java.io.File

/**
 * Decodes a small region of a large JPEG at full detail, the right way up (M1 1.5-07).
 *
 * The crop editor's magnifier loupe shows a few hundred pixels of the original around the finger, enlarged. The
 * editor itself holds a screen-sized bitmap, so enlarging *that* would be blurry exactly where the user needs to see
 * the corner. `BitmapRegionDecoder` reads only the requested tiles from the file, so a 48-megapixel original costs a
 * few hundred kilobytes here instead of a few hundred megabytes.
 *
 * Regions are given as fractions of the **upright** picture, the same space the crop quad lives in; the EXIF turn is
 * undone on the way in (the decoder reads raw pixels) and applied on the way out.
 */
class UprightRegion private constructor(
    private val decoder: BitmapRegionDecoder,
    /** The EXIF orientation tag: the turn and the mirror that make the raw picture upright. */
    private val orientation: Int,
) : Closeable {
    /** The raw picture's size, which is the upright size swapped when the turn is a quarter. */
    private val rawWidth = decoder.width
    private val rawHeight = decoder.height
    private val lock = Any()
    private var closed = false

    /**
     * The region [left]..[bottom] (fractions of the upright picture), decoded so that it is about [targetPx] wide.
     * The result may be a little larger than asked: the decoder only subsamples by powers of two.
     */
    fun decode(left: Float, top: Float, right: Float, bottom: Float, targetPx: Int): Bitmap? = synchronized(lock) {
        // A region read after close() is a read from recycled native memory, so it is refused rather than attempted.
        if (closed) null else decodeOpen(left, top, right, bottom, targetPx)
    }

    private fun decodeOpen(left: Float, top: Float, right: Float, bottom: Float, targetPx: Int): Bitmap? {
        val raw = toRaw(left, top, right, bottom)
        val rect = Rect(
            (raw[0] * rawWidth).toInt().coerceIn(0, rawWidth - 1),
            (raw[1] * rawHeight).toInt().coerceIn(0, rawHeight - 1),
            (raw[2] * rawWidth).toInt().coerceIn(1, rawWidth),
            (raw[3] * rawHeight).toInt().coerceIn(1, rawHeight),
        )
        if (rect.width() <= 0 || rect.height() <= 0) return null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // A target below one pixel is asked for as one pixel, and the doubling stops at the largest sample the decoder takes (an
            // unbounded doubling overflowed to zero, and the division by it threw, on a zero or negative target).
            val target = maxOf(1, targetPx)
            var sample = 1
            while (sample < MAX_SAMPLE && rect.width() / (sample * 2) >= target) sample *= 2
            inSampleSize = sample
        }
        val bitmap = runCatching { decoder.decodeRegion(rect, options) }.getOrNull() ?: return null
        val matrix = UprightBitmap.uprightMatrix(orientation) ?: return bitmap
        val turned = Bitmap.createBitmap(
            bitmap,
            0,
            0,
            bitmap.width,
            bitmap.height,
            matrix,
            true,
        )
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    /**
     * An upright rectangle as a raw one: the inverse of the turn and mirror the EXIF tag asks for. Each case maps the
     * upright corners back through [UprightBitmap.uprightMatrix], so a mirrored picture is cut from the side it shows.
     */
    private fun toRaw(l: Float, t: Float, r: Float, b: Float): FloatArray = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> floatArrayOf(t, 1f - r, b, 1f - l)
        ExifInterface.ORIENTATION_ROTATE_180 -> floatArrayOf(1f - r, 1f - b, 1f - l, 1f - t)
        ExifInterface.ORIENTATION_ROTATE_270 -> floatArrayOf(1f - b, l, 1f - t, r)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> floatArrayOf(1f - r, t, 1f - l, b)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> floatArrayOf(l, 1f - b, r, 1f - t)
        ExifInterface.ORIENTATION_TRANSPOSE -> floatArrayOf(t, l, b, r)
        ExifInterface.ORIENTATION_TRANSVERSE -> floatArrayOf(1f - b, 1f - r, 1f - t, 1f - l)
        else -> floatArrayOf(l, t, r, b)
    }

    /**
     * Frees the decoder. The loupe closes its region on the main thread while a decode may still run on its worker, and a
     * recycle under a running decode is a read from freed native memory. So the close waits for the decode in flight (at most
     * one region, a few milliseconds) and every later read is refused.
     */
    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                decoder.recycle()
            }
        }
    }

    companion object {
        /** The largest sample size a region decode asks for: far beyond any picture, and well inside an Int. */
        private const val MAX_SAMPLE = 1 shl 15

        /** Opens [path] for region reads, or null if it is not a decodable image. */
        fun open(path: String): UprightRegion? {
            val file = File(path)
            if (!file.isFile) return null
            val orientation = file.inputStream().use { UprightBitmap.readOrientation(it) }
            val decoder = runCatching { newDecoder(path) }.getOrNull() ?: return null
            return UprightRegion(decoder, orientation)
        }

        /**
         * The path overload arrived in API 31; before it the only way in was the overload whose second argument,
         * "shareable", the platform has since deprecated and ignores. The deprecation is the platform's, and the
         * minimum API level here (26) is the reason the old call cannot simply be dropped.
         */
        @Suppress("DEPRECATION")
        private fun newDecoder(path: String): BitmapRegionDecoder = if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.S
        ) {
            BitmapRegionDecoder.newInstance(path)
        } else {
            BitmapRegionDecoder.newInstance(path, false)
        }
    }
}
