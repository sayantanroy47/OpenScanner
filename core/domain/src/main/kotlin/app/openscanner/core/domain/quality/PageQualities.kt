// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.quality

import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Page
import app.openscanner.engine.ocr.PageGrading
import app.openscanner.engine.ocr.PageQualityReport

/**
 * A page's grade, from its recorded text (M1 1.21-01).
 *
 * It reads what is recorded and **never starts a read**: the review screen asks, and a page whose text the pipeline has not
 * reached yet simply has no grade yet. The grade comes from the recogniser's own confidence and sharpness
 * ([PageGrading]), so asking costs a file read.
 */
class PageQualities(private val ocr: OcrJob) {
    /** The grade of [page], or null when it has no recorded text, no text at all, or text a person corrected. */
    suspend fun of(page: Page): PageQualityReport? = ocr.readRecorded(page)?.let(PageGrading::assess)
}
