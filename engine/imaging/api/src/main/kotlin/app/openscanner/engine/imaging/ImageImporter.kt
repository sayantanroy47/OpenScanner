// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import java.io.File

/**
 * Brings a picture file in as a scan page (M1 1.12-03).
 *
 * Whatever format a picture arrives in - a camera JPEG, a PNG screenshot, a WebP from a messenger, a HEIC from another phone,
 * a GIF - what comes out is a JPEG that is **upright**: the orientation the file asked for has been applied, so every
 * quad and every box downstream is a fraction of the picture the person sees.
 */
interface ImageImporter {
    /**
     * Reads [file] and returns it as a JPEG no larger than [maxLongEdgePx] on its long side, or null when the platform
     * cannot decode it (a corrupt file, or a format this device has no decoder for).
     *
     * A JPEG that already fits is returned as it is, without being encoded a second time.
     */
    suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage?
}

/** A picture that has been imported: a JPEG and the size of the upright picture it holds. */
class ImportedImage(
    val jpeg: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImportedImage) return false
        return jpeg.contentEquals(other.jpeg) && widthPx == other.widthPx && heightPx == other.heightPx
    }

    override fun hashCode(): Int {
        var result = jpeg.contentHashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        return result
    }
}
