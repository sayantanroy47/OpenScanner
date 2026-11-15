// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A captured still made upright, and what the caller must report for its bytes (see [ExifOrientation.ensure]).
 */
internal sealed interface Oriented {
    /**
     * The JPEG's own EXIF tag turns it by the rotation the camera reported, so the still is reported with that rotation and the raw
     * picture's own width, height and crop.
     */
    class Tagged(val jpeg: ByteArray) : Oriented

    /**
     * The pixels were turned and written back as an untagged JPEG, which is upright as it is. It is reported with rotation 0, and
     * with this picture's own [width] and [height]; its crop is in the turned picture's coordinates ([ExifOrientation.turnRect]).
     */
    class Turned(val jpeg: ByteArray, val width: Int, val height: Int) : Oriented
}

/**
 * Makes sure a captured JPEG says which way is up (M1 1.3-04).
 *
 * Camera hardware normally writes the orientation into the JPEG, and then the file is self-describing: every
 * decoder that honours EXIF shows it upright and a quad stored as a fraction of the upright picture is right.
 * Some devices leave the tag out or write one that disagrees with the rotation CameraX reports. This reads the
 * tag and, only when it is wrong, rewrites it with the value CameraX reports, which is the one the viewfinder's
 * own crop was computed against. When the tag cannot be rewritten, the pixels are turned instead, so a stored
 * still is never sideways.
 */
internal object ExifOrientation {
    fun degreesOf(jpeg: ByteArray): Int? = runCatching {
        val tag = ExifInterface(ByteArrayInputStream(jpeg))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        when (tag) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrNull()

    /**
     * [jpeg] made upright for a still the camera reports as [rotationDegrees] clockwise from upright. Returns [Oriented.Tagged] when
     * the bytes already say so or the tag could be written, else [Oriented.Turned] when the pixels could be turned, and null when
     * neither could be done: a failed shot, which the caller reports so the person can take it again.
     *
     * The rotation a caller reports goes with the result: a tagged still keeps [rotationDegrees], a turned one is upright and reports 0.
     */
    fun ensure(jpeg: ByteArray, rotationDegrees: Int, scratchDir: File): Oriented? {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (degreesOf(jpeg) == normalized) return Oriented.Tagged(jpeg)
        sweep(scratchDir)
        tagged(jpeg, normalized, scratchDir)?.let { return Oriented.Tagged(it) }
        return turned(jpeg, normalized)
    }

    /**
     * The JPEG with its EXIF tag rewritten to [normalized], read back and checked, or null when the tag could not be written.
     * A rewrite that returns the bytes without the tag counts as a failure too.
     */
    private fun tagged(jpeg: ByteArray, normalized: Int, scratchDir: File): ByteArray? {
        // No scratch file means the tag cannot be rewritten; the pixels are turned instead.
        val scratch = runCatching { File.createTempFile(SCRATCH_PREFIX, SCRATCH_SUFFIX, scratchDir) }.getOrNull() ?: return null
        return try {
            scratch.writeBytes(jpeg)
            val exif = ExifInterface(scratch.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, tagFor(normalized).toString())
            exif.saveAttributes()
            val written = scratch.readBytes()
            written.takeIf { degreesOf(it) == normalized }
        } catch (_: Exception) {
            null
        } finally {
            scratch.delete()
        }
    }

    /**
     * The pixels of [jpeg] turned [normalized] degrees clockwise and written back as an untagged JPEG at [TURNED_QUALITY], or null
     * when they cannot be decoded, turned or written. The bitmaps are released as soon as the bytes are written, and an out of
     * memory is a failed shot rather than a crash: this path is for a rare device, not for every shot.
     */
    private fun turned(jpeg: ByteArray, normalized: Int): Oriented.Turned? {
        val decoded: Bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        var upright: Bitmap? = null
        return try {
            upright = if (normalized == 0) {
                decoded
            } else {
                val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            }
            val out = ByteArrayOutputStream()
            if (!upright.compress(Bitmap.CompressFormat.JPEG, TURNED_QUALITY, out)) return null
            Oriented.Turned(out.toByteArray(), upright.width, upright.height)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            if (upright !== decoded) upright?.recycle()
            decoded.recycle()
        }
    }

    /**
     * The crop rectangle `[left, top, right, bottom]` of a raw picture of [width] x [height], as it lies once the picture is turned
     * clockwise by [rotationDegrees] (0, 90, 180 or 270). Used with a [Oriented.Turned] still, whose crop is in the turned picture.
     */
    internal fun turnRect(left: Int, top: Int, right: Int, bottom: Int, rotationDegrees: Int, width: Int, height: Int): IntArray =
        when (((rotationDegrees % 360) + 360) % 360) {
            90 -> intArrayOf(height - bottom, left, height - top, right)
            180 -> intArrayOf(width - right, height - bottom, width - left, height - top)
            270 -> intArrayOf(top, width - right, bottom, width - left)
            else -> intArrayOf(left, top, right, bottom)
        }

    /** Set once the scratch files of an earlier process have been looked for. */
    private val swept = AtomicBoolean(false)

    /**
     * Deletes the scratch copies a process killed in the middle of a rewrite left in [scratchDir], once per process and
     * before this process makes its first: each is a whole photograph, and nothing else would ever remove it.
     */
    private fun sweep(scratchDir: File) {
        if (!swept.compareAndSet(false, true)) return
        runCatching {
            scratchDir.listFiles { file -> file.name.startsWith(SCRATCH_PREFIX) && file.name.endsWith(SCRATCH_SUFFIX) }
                ?.forEach { it.delete() }
        }
    }

    private const val SCRATCH_PREFIX = "orient"
    private const val SCRATCH_SUFFIX = ".jpg"

    /** The quality a turned still is written at: a page is read from it, so no visible loss. */
    private const val TURNED_QUALITY = 95

    internal fun tagFor(degrees: Int): Int = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
}
