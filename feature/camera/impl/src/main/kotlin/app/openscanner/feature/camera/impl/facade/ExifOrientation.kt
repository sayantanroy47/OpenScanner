// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Makes sure a captured JPEG says which way is up (M1 1.3-04).
 *
 * Camera hardware normally writes the orientation into the JPEG, and then the file is self-describing: every
 * decoder that honours EXIF shows it upright and a quad stored as a fraction of the upright picture is right.
 * Some devices leave the tag out or write one that disagrees with the rotation CameraX reports. This reads the
 * tag and, only when it is wrong, rewrites it with the value CameraX reports, which is the one the viewfinder's
 * own crop was computed against.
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

    /** Returns [jpeg] unchanged when its tag already matches [rotationDegrees], else a copy that does. */
    fun ensure(jpeg: ByteArray, rotationDegrees: Int, scratchDir: File): ByteArray {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (degreesOf(jpeg) == normalized) return jpeg
        val scratch = File.createTempFile("orient", ".jpg", scratchDir)
        return try {
            scratch.writeBytes(jpeg)
            val exif = ExifInterface(scratch.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, tagFor(normalized).toString())
            exif.saveAttributes()
            scratch.readBytes()
        } catch (_: Exception) {
            // A file we could not rewrite is still a valid original; the quad's geometry is the cost.
            jpeg
        } finally {
            scratch.delete()
        }
    }

    internal fun tagFor(degrees: Int): Int = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
}
