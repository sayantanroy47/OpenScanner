// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Page
import app.openscanner.engine.ocr.OcrPageResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What the pipeline does for a page's text once its render exists (M1 1.8-05).
 *
 * An interface so the pipeline's own tests do not need a recogniser, and so a build with no OCR passes nothing.
 */
fun interface PageTextStage {
    /** Reads [page]'s render. A failure is reported; a page with nothing to read, or no engine, is a success. */
    suspend fun run(page: Page): OsResult<Unit>
}

/**
 * The OCR stage: recognise the page, which also writes its record and indexes its text.
 *
 * Two outcomes are deliberately **not** failures. A build or a language with no recogniser (`ocr_unavailable`,
 * `ocr_language_unavailable`) leaves the page without text, which is the documented "text recognition unavailable" state
 * and not something a retry would change; marking the document FAILED for it would put a Retry button on a document that
 * cannot be helped by one.
 */
class OcrPageTextStage(
    private val job: OcrJob,
    /**
     * Told when a page's text was read from a picture that is turned, and by how much to turn the page (clockwise) to make it
     * upright ([TextTurn.correctionOf], A3-001 round 3). The orientation model misses about one page in five on photographs
     * (`OrientationStage`); the recogniser reads such a page the right way round anyway, and this lets the pipeline turn the
     * page itself. The default does nothing.
     */
    private val onTurned: suspend (page: Page, clockwise: Int) -> Unit = { _, _ -> },
) : PageTextStage {
    override suspend fun run(page: Page): OsResult<Unit> {
        if (!job.isAvailable) return OsResult.success(Unit)
        val read = job.recognize(page)
        read.getOrNull()?.let { result -> TextTurn.correctionOf(result)?.let { onTurned(page, it) } }
        val error = read.errorOrNull() ?: return OsResult.success(Unit)
        // A recogniser stopped by a cancellation reports a failure; the run was cancelled, and that is what must reach the pipeline.
        currentCoroutineContext().ensureActive()
        return if (error.messageKey in UNAVAILABLE) OsResult.success(Unit) else OsResult.failure(error)
    }

    private companion object {
        val UNAVAILABLE = setOf("ocr_unavailable", "ocr_language_unavailable")
    }
}

/**
 * The turn a page needs, from the way its text ran in the picture the recogniser read (A3-001, round 3).
 *
 * Only a sure reading counts: at least [MIN_WORDS] words with a letter or digit, read with a mean confidence of at least
 * [MIN_CONFIDENCE]. A page in a script the model does not have is nonsense whichever way it is read, and its "turn" means nothing.
 */
object TextTurn {
    /** The clockwise quarter turn (90, 180 or 270) that makes the page upright, or null when it is upright or the text is unsure. */
    fun correctionOf(result: OcrPageResult): Int? {
        val turn = Math.floorMod(result.textTurn, FULL_TURN)
        if (turn == 0 || turn % QUARTER != 0) return null
        val words = result.words.count { word -> word.text.any { it.isLetterOrDigit() } }
        if (words < MIN_WORDS || result.meanConfidence < MIN_CONFIDENCE) return null
        return FULL_TURN - turn
    }

    const val MIN_WORDS = 10
    const val MIN_CONFIDENCE = 0.85f
    private const val FULL_TURN = 360
    private const val QUARTER = 90
}
