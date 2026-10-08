// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import android.graphics.Bitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionHints
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.LumaImage
import kotlinx.coroutines.withContext

/** What a screen needs from still-picture detection, so a test can supply the answer. */
fun interface StillPageDetector {
    suspend fun detect(path: String, hints: DetectionHints): Detection?
}

/** The picture at [path] with no mode hints: what the review screen asks. */
suspend fun StillPageDetector.detect(path: String): Detection? = detect(path, DetectionHints.NONE)

/**
 * Finds the page in a still picture, the way the viewfinder finds it in a frame (M1 1.5-06).
 *
 * The review screen's Auto button and its corner snapping need to know where the page is in the *original*, and the
 * camera's detector is the same detector: the original is decoded upright at about the size of a preview frame,
 * turned into luminance, and handed to the registry. Running the same code means Auto agrees with what the outline
 * showed at capture, rather than being a second opinion from a different algorithm.
 */
class StillDetector(
    private val registry: DetectorRegistry?,
    private val dispatchers: AppDispatchers,
) : StillPageDetector {
    /** The usable detection in the picture at [path], or null when there is no detector or no page. */
    override suspend fun detect(path: String, hints: DetectionHints): Detection? =
        withContext(dispatchers.default) {
            val detector = registry ?: return@withContext null
            val bitmap = UprightBitmap.decodeFile(path, maxEdge = DETECTION_EDGE) ?: return@withContext null
            try {
                detector.detect(Luma.fromBitmap(bitmap), hints).takeIf { it.isUsable }
            } finally {
                bitmap.recycle()
            }
        }

    private companion object {
        /** About the size of an analysis frame, which is what the detector was tuned and trained on. */
        const val DETECTION_EDGE = 640
    }
}

/** Bitmap to luminance, shared by everything that has a picture and needs a [LumaImage]. */
internal object Luma {
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val BYTE = 0xFF
    private const val R = 77
    private const val G = 150
    private const val B = 29
    private const val SHIFT = 8

    /** Rec. 601 luma in integers: a multiply-add per channel and no floating point per pixel. */
    fun fromBitmap(bitmap: Bitmap): LumaImage {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val luma = ByteArray(pixels.size) { index ->
            val c = pixels[index]
            (((c shr RED_SHIFT and BYTE) * R + (c shr GREEN_SHIFT and BYTE) * G + (c and BYTE) * B) shr SHIFT).toByte()
        }
        return LumaImage(bitmap.width, bitmap.height, luma)
    }
}
