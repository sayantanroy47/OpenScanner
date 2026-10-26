// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.quality

import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.ocr.PageGrading
import app.openscanner.engine.ocr.PageQualityReport
import java.util.concurrent.ConcurrentHashMap

/**
 * A page's grade, from its recorded text (M1 1.21-01).
 *
 * It reads what is recorded and **never starts a read**: the review screen asks, and a page whose text the pipeline has not
 * reached yet simply has no grade yet. The grade comes from the recogniser's own confidence and sharpness
 * ([PageGrading]), so asking costs a file read.
 */
class PageQualities(private val ocr: OcrJob) {
    /** Each page's last grade, with the stamp of the text it came from: a page is not regraded while its text is unchanged. */
    private val graded = ConcurrentHashMap<PageId, Graded>()

    private class Graded(val stamp: Pair<Long, Long>, val report: PageQualityReport?)

    /** The grade of [page], or null when it has no recorded text, no text at all, or text a person corrected. */
    suspend fun of(page: Page): PageQualityReport? {
        // The stamp is read first: a text written in between is then graded again on the next ask, not kept as current.
        val stamp = ocr.resultStamp(page)
        graded[page.id]?.takeIf { it.stamp == stamp }?.let { return it.report }
        val report = ocr.readRecorded(page)?.let(PageGrading::assess)
        graded[page.id] = Graded(stamp, report)
        return report
    }
}
