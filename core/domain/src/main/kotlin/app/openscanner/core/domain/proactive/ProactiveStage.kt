// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrPageResult
import java.time.LocalDate
import java.util.Locale

/**
 * The write side of the proactive features, run at the end of the document pipeline (M6 6.3, FR-AI-011, 015, 016).
 *
 * For each document it reads the dates in the text and merges them into what is kept ([DueMerge]), computes each page's
 * perceptual hash and blank verdict from its picture, and keeps the reference numbers. It runs after the text is read and after
 * the naming stage, so the issuer it relies on is already there.
 *
 * It schedules nothing and notifies nobody. A reminder is set only by a tap, through [ReminderScheduler]; this class has no
 * reference to the scheduler, so the pipeline cannot make one (NFR-AI-003).
 *
 * The page reads are passed in as functions so the stage is tested with fixed pages and fixed text on the host, without the
 * document repository or the recogniser.
 */
class ProactiveStage(
    private val pagesOf: suspend (DocumentId) -> List<Page>,
    private val textOf: suspend (Page) -> OcrPageResult?,
    private val imageOf: suspend (Page) -> PixelImage?,
    private val store: ProactiveStore,
    private val locale: () -> Locale = { Locale.getDefault() },
    private val today: () -> LocalDate = { LocalDate.now() },
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    /** Reads [documentId]'s pages and keeps what they say about dates, fingerprints and reference numbers. */
    suspend fun run(documentId: DocumentId) {
        val pages = pagesOf(documentId)
        val texts = pages.associate { page -> page.id.value to textOf(page) }
        val extraction = pages.mapNotNull { page ->
            texts[page.id.value]?.let { ExtractionPage(page.id.value, page.index, it) }
        }
        val candidates = DueDateFinder.find(extraction, locale(), today())
        store.applyDue(documentId, DueMerge.plan(store.dueOf(documentId), candidates), now())
        val actions = ActionItemFinder.find(extraction)
        store.applyActions(documentId, ActionMerge.plan(store.actionsOf(documentId), actions), now())

        val fingerprints = pages.mapNotNull { page ->
            val image = imageOf(page) ?: return@mapNotNull null
            val words = texts[page.id.value]?.words?.size ?: 0
            PageFingerprint(
                pageId = page.id.value,
                pageIndex = page.index,
                dhash = PerceptualHash.dHash(image),
                blank = BlankPages.isBlank(image, words),
            )
        }
        store.replaceFingerprints(documentId, fingerprints, now())

        val text = texts.values.filterNotNull().joinToString("\n") { it.text }
        store.replaceReferences(documentId, ReferenceNumbers.find(text))
    }

    /**
     * Runs the stage for every document that has pages and no fingerprint, and returns how many it ran for. Until the thumbnails
     * could be decoded no fingerprint was kept, so the documents made before then could never be found as duplicates; this reads
     * them once. A document whose pictures still cannot be read stays without, and is tried again at the next start.
     */
    suspend fun backfill(): Int {
        val missing = store.documentsWithoutFingerprints()
        missing.forEach { documentId -> run(documentId) }
        return missing.size
    }
}
