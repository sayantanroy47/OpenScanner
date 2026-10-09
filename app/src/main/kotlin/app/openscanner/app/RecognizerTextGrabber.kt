// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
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
    }
}
