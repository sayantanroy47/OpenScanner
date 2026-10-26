// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
        sweep(scratchDir)
        // No scratch file means the original is kept, as it is when the tag cannot be rewritten below.
        val scratch = runCatching { File.createTempFile(SCRATCH_PREFIX, SCRATCH_SUFFIX, scratchDir) }.getOrNull() ?: return jpeg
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

    internal fun tagFor(degrees: Int): Int = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
}
