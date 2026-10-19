// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Picture files in, upright JPEGs out (M1 1.12-03).
 *
 * - **A JPEG that fits is kept byte for byte.** It is already what the app stores, and encoding it again would lose quality
 *   for nothing. Its size is the *upright* size: a JPEG whose EXIF says "turn 90 degrees" is reported with width and height
 *   swapped, which is what every reader of the page will see.
 * - **Anything else is decoded by the platform** - `ImageDecoder` from Android 9, which reads PNG, WebP, GIF (the first
 *   frame), BMP, and where the device has a decoder HEIC and AVIF, applying orientation itself; `BitmapFactory` before that.
 *   The picture is then written as a JPEG once. A picture with transparency is laid on white first, because a JPEG has no
 *   alpha and the encoder would otherwise paint transparent areas black.
 * - **Nothing is decoded larger than asked.** A 48-megapixel picture is sampled down while it is read, not after.
 */
class AndroidImageImporter(
    private val dispatchers: AppDispatchers,
) : ImageImporter {
    override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? = withContext(dispatchers.io) {
        runCatching {
            if (!file.isFile || file.length() == 0L) return@runCatching null
            val bytes = file.readBytes()
            if (isJpeg(bytes))
                keepJpeg(bytes, maxLongEdgePx) ?: fromBitmap(decode(file, maxLongEdgePx))
            else
                fromBitmap(decode(file, maxLongEdgePx))
        }.getOrNull()
    }

    /** The JPEG as it is, when its upright size already fits; null when it must be scaled (or cannot be measured). */
    private fun keepJpeg(bytes: ByteArray, maxLongEdgePx: Int): ImportedImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val turned = UprightBitmap.rotationOf(bytes) % HALF_TURN != 0
        val width = if (turned) bounds.outHeight else bounds.outWidth
        val height = if (turned) bounds.outWidth else bounds.outHeight
        return if (max(width, height) <= maxLongEdgePx) ImportedImage(bytes, width, height) else null
    }

    private fun decode(file: File, maxLongEdgePx: Int): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodeWithImageDecoder(file, maxLongEdgePx)
        } else {
            UprightBitmap.decodeFile(file.absolutePath, maxLongEdgePx)
        }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(file: File, maxLongEdgePx: Int): Bitmap? {
        val source = ImageDecoder.createSource(file)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            // Software memory so the bitmap can be drawn on and encoded; a hardware bitmap cannot be read back.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > maxLongEdgePx) {
                val factor = maxLongEdgePx.toFloat() / longest
                decoder.setTargetSize(
                    max(1, (info.size.width * factor).roundToInt()),
                    max(1, (info.size.height * factor).roundToInt()),
                )
            }
        }
    }

    private fun fromBitmap(decoded: Bitmap?): ImportedImage? {
        val bitmap = decoded ?: return null
        val flat = flattened(bitmap)
        return try {
            val out = ByteArrayOutputStream(flat.byteCount / COMPRESSION_GUESS)
            if (!flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return null
            ImportedImage(out.toByteArray(), flat.width, flat.height)
        } finally {
            if (flat !== bitmap) flat.recycle()
            bitmap.recycle()
        }
    }

    /** [bitmap] on white when it has transparency; the same bitmap when it has none. */
    private fun flattened(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val flat = createBitmap(bitmap.width, bitmap.height)
        val canvas = Canvas(flat)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return flat
    }

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    private companion object {
        const val HALF_TURN = 180

        /** An imported picture is encoded once, as an original, so it is kept close to what the source held. */
        const val JPEG_QUALITY = 95

        /** A JPEG is roughly a tenth of its bitmap; a smaller starting buffer avoids a large empty allocation. */
        const val COMPRESSION_GUESS = 8
    }
}
