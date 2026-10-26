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

    /** True when the picture at [path] already is a page edge to edge (a scan, a screenshot): there is nothing to crop. */
    suspend fun fillsFrame(path: String): Boolean = false
}

/**
 * Whether a picture is a page that fills its frame (M1 1.12-06): its outer band is plain and light all the way round, as the
 * margin of a scan, a screenshot or a rendered page is. A photograph of a page has a desk, a hand or a shadow somewhere along its
 * edge. Such a picture is imported as it is; cropping it to a detected outline can only cut into it or skew it.
 */
object FlatPage {
    fun fillsFrame(luma: app.openscanner.engine.imaging.LumaImage): Boolean {
        val w = luma.width
        val h = luma.height
        if (w < MIN_SIDE || h < MIN_SIDE) return false
        val band = maxOf(2, (minOf(w, h) * BAND).toInt())
        var count = 0
        var sum = 0L
        var squares = 0L
        var dark = 0
        fun take(x: Int, y: Int) {
            val v = luma.luminance[y * w + x].toInt() and 0xFF
            count++
            sum += v
            squares += v.toLong() * v
            if (v < DARK) dark++
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < band || y < band || x >= w - band || y >= h - band) take(x, y)
            }
        }
        val mean = sum.toDouble() / count
        val variance = squares.toDouble() / count - mean * mean
        return mean >= LIGHT && variance <= MAX_VARIANCE && dark.toDouble() / count <= MAX_DARK_SHARE
    }

    private const val MIN_SIDE = 32
    private const val BAND = 0.03f
    private const val LIGHT = 200.0
    private const val DARK = 120
    private const val MAX_VARIANCE = 400.0
    private const val MAX_DARK_SHARE = 0.01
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

    override suspend fun fillsFrame(path: String): Boolean = withContext(dispatchers.default) {
        val detector = registry ?: return@withContext false
        val bitmap = UprightBitmap.decodeFile(path, maxEdge = DETECTION_EDGE) ?: return@withContext false
        try {
            val luma = Luma.fromBitmap(bitmap)
            if (!FlatPage.fillsFrame(luma)) return@withContext false
            // A plain margin is not enough: a photograph of a page on a white table has one too. The page itself must reach almost
            // to the edges of the frame, or the picture is a page on a table and is cropped to it.
            val found = detector.detect(luma, DetectionHints.NONE)
            found.isUsable && quadArea(found.quad) >= FILLS_FRAME_SHARE
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        /** About the size of an analysis frame, which is what the detector was tuned and trained on. */
        const val DETECTION_EDGE = 640

        /** The share of the frame the detected page must cover for the picture to be the page itself. */
        const val FILLS_FRAME_SHARE = 0.85f
    }
}

/** Bitmap to luminance, shared by everything that has a picture and needs a [LumaImage]. */
object Luma {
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
