// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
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
 * - **A JPEG that fits is kept byte for byte**, when it is already upright and in colours every reader here can decode. It is
 *   already what the app stores, and encoding it again would lose quality for nothing. A JPEG whose EXIF asks for a turn or a
 *   mirror is decoded and written upright instead: a PDF embeds the bytes as they are and ignores the tag, so a kept portrait
 *   photo came out on its side. A CMYK or YCCK JPEG (scanner output) is written again in RGB, because the native codec the
 *   recipe operations read through cannot decode it and those operations then did nothing.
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
            // Only a JPEG can be kept, so only a JPEG is read whole: a large PNG or HEIC is decoded from the file.
            if (startsLikeJpeg(file)) {
                keepJpeg(file.readBytes(), maxLongEdgePx) ?: fromBitmap(decode(file, maxLongEdgePx))
            } else {
                fromBitmap(decode(file, maxLongEdgePx))
            }
        }.getOrNull()
    }

    /**
     * The JPEG as it is, when it already fits, is upright and is three-channel; null when it must be scaled, turned or
     * converted (or cannot be measured).
     */
    private fun keepJpeg(bytes: ByteArray, maxLongEdgePx: Int): ImportedImage? {
        if (!isJpeg(bytes) || componentCount(bytes) == CMYK_COMPONENTS) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (!isUpright(bytes)) return null
        // A JPEG tagged with a wider gamut (an iPhone's Display P3, a camera's Adobe RGB) is written again in sRGB: every
        // operation and every PDF the page goes into reads the numbers as sRGB, and kept as it was its colours came out dull.
        if (!isSrgb(bounds.outColorSpace)) return null
        val width = bounds.outWidth
        val height = bounds.outHeight
        return if (max(width, height) <= maxLongEdgePx) ImportedImage(bytes, width, height) else null
    }

    /** True when [bytes] carry no EXIF turn or mirror; an unreadable tag counts as upright, as every decoder here treats it. */
    private fun isUpright(bytes: ByteArray): Boolean {
        val orientation = runCatching {
            ExifInterface(bytes.inputStream()).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED
    }

    private fun startsLikeJpeg(file: File): Boolean {
        val head = ByteArray(JPEG_MAGIC_LENGTH)
        val read = file.inputStream().use { input -> input.read(head) }
        return read == JPEG_MAGIC_LENGTH && isJpeg(head)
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
            // Converted to sRGB while it is read, for the reason given in keepJpeg: a Display P3 HEIC otherwise kept its P3
            // numbers in a JPEG that the filters, the PDF writer and other apps read as sRGB.
            // An sRGB source is unchanged by this.
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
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

    /** True when [space] is sRGB, or unknown, which every decoder here treats as sRGB. */
    private fun isSrgb(space: ColorSpace?): Boolean = space == null || space.isSrgb

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= JPEG_MAGIC_LENGTH && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    private companion object {
        const val JPEG_MAGIC_LENGTH = 3

        /** A JPEG frame with four components is CMYK or YCCK. */
        const val CMYK_COMPONENTS = 4

        /** An imported picture is encoded once, as an original, so it is kept close to what the source held. */
        const val JPEG_QUALITY = 95

        /** A JPEG is roughly a tenth of its bitmap; a smaller starting buffer avoids a large empty allocation. */
        const val COMPRESSION_GUESS = 8
    }
}

/**
 * The number of colour components in [jpeg]'s frame header (3 for RGB, 4 for CMYK or YCCK), or -1 when no frame header is found
 * before the scan starts. Only the marker headers are walked, so this costs a few reads at the start of the file.
 */
internal fun componentCount(jpeg: ByteArray): Int {
    var at = 2
    while (at + 3 < jpeg.size) {
        if (jpeg[at] != 0xFF.toByte()) return -1
        val marker = jpeg[at + 1].toInt() and 0xFF
        when {
            marker == 0xFF -> {
                at++
            }

            marker == 0x01 || marker == 0xD8 || marker in 0xD0..0xD7 -> {
                at += 2
            }

            marker == 0xDA || marker == 0xD9 -> {
                return -1
            }

            marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC -> {
                return if (at + 9 < jpeg.size) jpeg[at + 9].toInt() and 0xFF else -1
            }

            else -> {
                val length = ((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF)
                if (length < 2) return -1
                at += 2 + length
            }
        }
    }
    return -1
}
