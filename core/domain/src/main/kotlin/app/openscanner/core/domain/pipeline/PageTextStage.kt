// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Page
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
class OcrPageTextStage(private val job: OcrJob) : PageTextStage {
    override suspend fun run(page: Page): OsResult<Unit> {
        if (!job.isAvailable) return OsResult.success(Unit)
        val error = job.recognize(page).errorOrNull() ?: return OsResult.success(Unit)
        // A recogniser stopped by a cancellation reports a failure; the run was cancelled, and that is what must reach the pipeline.
        currentCoroutineContext().ensureActive()
        return if (error.messageKey in UNAVAILABLE) OsResult.success(Unit) else OsResult.failure(error)
    }

    private companion object {
        val UNAVAILABLE = setOf("ocr_unavailable", "ocr_language_unavailable")
    }
}
