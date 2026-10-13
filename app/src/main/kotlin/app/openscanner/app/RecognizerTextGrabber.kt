// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.feature.camera.contract.LiveTextLine
import app.openscanner.feature.camera.contract.TextGrabOutcome
import app.openscanner.feature.camera.contract.TextGrabber
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Text grab's reader: the app's own text recogniser over one still, with nothing written down (M1 1.15-01).
 *
 * The camera hands over a full-resolution JPEG whose orientation is in its EXIF tag, which the recogniser does not read, so
 * the picture is turned upright first. It is also cut to [MAX_EDGE] on its long side: the sign or the line of a book that
 * someone points at fills a good part of the frame, so a twelve-megapixel picture adds seconds without adding words. The
 * recogniser is the one the pipeline uses, so what is read here is what the library would have read.
 */
class RecognizerTextGrabber(
    private val recognizers: RecognizerRegistry,
    private val languages: () -> List<String>,
    private val dispatchers: AppDispatchers,
) : TextGrabber {
    override suspend fun read(jpeg: ByteArray): TextGrabOutcome = withContext(dispatchers.io) {
        val recognizer = recognizers.active() ?: return@withContext TextGrabOutcome.Unavailable
        val upright = runCatching { uprightJpeg(jpeg) }.getOrNull()
            ?: return@withContext TextGrabOutcome.Failed("textgrab_unreadable")
        when (val outcome = recognizer.recognize(OcrRequest(upright, TEXT_GRAB_PAGE, languages()))) {
            is OcrOutcome.Recognised -> TextGrabOutcome.Lines(
                outcome.result.lines.map { it.text.trim() }.filter { it.isNotEmpty() },
            )

            OcrOutcome.NoText -> TextGrabOutcome.Lines(emptyList())

            is OcrOutcome.Failed -> TextGrabOutcome.Failed(outcome.reasonKey)
        }
    }

    override suspend fun readFrame(luminance: ByteArray, width: Int, height: Int): List<LiveTextLine> =
        withContext(dispatchers.io) {
            val recognizer = recognizers.active() ?: return@withContext emptyList()
            val jpeg = greyJpeg(luminance, width, height) ?: return@withContext emptyList()
            val outcome = recognizer.recognize(OcrRequest(jpeg, TEXT_GRAB_PAGE, languages()))
            (outcome as? OcrOutcome.Recognised)?.result?.lines.orEmpty().mapNotNull { line ->
                val box = line.bounds ?: return@mapNotNull null
                val text = line.text.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                LiveTextLine(text, box[0], box[1], box[2], box[3])
            }
        }

    /** A viewfinder frame as a grey JPEG, which is what the recogniser takes. */
    private fun greyJpeg(luminance: ByteArray, width: Int, height: Int): ByteArray? {
        if (width <= 0 || height <= 0 || luminance.size < width * height) return null
        val pixels = IntArray(width * height) { i ->
            val v = luminance[i].toInt() and 0xFF
            OPAQUE or (v shl RED) or (v shl GREEN) or v
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun uprightJpeg(jpeg: ByteArray): ByteArray? {
        val bitmap = UprightBitmap.decode(jpeg, maxEdge = MAX_EDGE) ?: return null
        return try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        /** A page id the recogniser is given for a picture that is not a page; nothing is stored under it. */
        const val TEXT_GRAB_PAGE = "textgrab"
        const val MAX_EDGE = 1600
        const val JPEG_QUALITY = 90
        const val OPAQUE = -0x1000000
        const val RED = 16
        const val GREEN = 8
    }
}
