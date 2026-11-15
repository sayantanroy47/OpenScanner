// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrPageResult
import kotlinx.coroutines.CancellationException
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
        // A page with no text this time has not been read, so the reading says nothing about its dates or requests. Its suggestions
        // are kept: only the ones on pages that were read can be found gone.
        val unread = pages.filter { texts[it.id.value] == null }.mapTo(HashSet()) { it.index }
        val existingDue = store.dueOf(documentId)
        val due = DueMerge.plan(existingDue, DueDateFinder.find(extraction, locale(), today()))
        val keptDue = existingDue.filter { it.pageIndex in unread }.mapTo(HashSet()) { it.id }
        store.applyDue(documentId, due.copy(delete = due.delete.filterNot { it in keptDue }), now())
        val existingActions = store.actionsOf(documentId)
        val actions = ActionMerge.plan(existingActions, ActionItemFinder.find(extraction, locale(), today()))
        val keptActions = existingActions.filter { it.pageIndex in unread }.mapTo(HashSet()) { it.id }
        store.applyActions(documentId, actions.copy(delete = actions.delete.filterNot { it in keptActions }), now())
        // Counts only, never the text: when the chips come up empty, this says whether the pages had text to read at all, or were read and
        // held no date or request (the open "empty chips on a letter" report).
        OsLog.i("Proactive", "read ${extraction.size} of ${pages.size} pages: ${due.insert.size} dates, ${actions.insert.size} requests")

        val fingerprints = pages.mapNotNull { page ->
            val image = imageOf(page) ?: return@mapNotNull null
            // A page with no text has an unknown word count, which is not the same as no words: it is not called blank on that account.
            val words = texts[page.id.value]?.words?.size
            PageFingerprint(
                pageId = page.id.value,
                pageIndex = page.index,
                dhash = PerceptualHash.dHash(image),
                blank = words != null && BlankPages.isBlank(image, words),
            )
        }
        // A document none of whose pages could be read keeps a marker row. Without it the backfill would find the document without
        // fingerprints and try it again at every start.
        val rows = if (fingerprints.isEmpty() && pages.isNotEmpty()) listOf(unreadMarker(documentId)) else fingerprints
        store.replaceFingerprints(documentId, rows, now())

        // The references belong to the document, not to a page, so a reading that did not see every page cannot tell that the ones on the
        // unread pages are gone: they are kept, as the suggestions on those pages are.
        if (unread.isEmpty()) {
            val text = texts.values.filterNotNull().joinToString("\n") { it.text }
            store.replaceReferences(documentId, ReferenceNumbers.find(text))
        }
    }

    /**
     * Runs the stage for every document that has pages and no fingerprint, and returns how many it ran for. Until the thumbnails
     * could be decoded no fingerprint was kept, so the documents made before then could never be found as duplicates; this reads
     * them once. A document whose pictures cannot be read gets a marker row (see [run]), so it is not tried again at every start.
     */
    suspend fun backfill(): Int {
        val missing = store.documentsWithoutFingerprints()
        missing.forEach { documentId ->
            // One document that throws must not stop the rest: the next start would begin with it again, and the others would never
            // get fingerprints (library-organise #24).
            try {
                run(documentId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w("Proactive", "fingerprint backfill failed for ${documentId.value}: ${failure.javaClass.simpleName}")
            }
        }
        return missing.size
    }

    private fun unreadMarker(documentId: DocumentId): PageFingerprint = PageFingerprint(
        pageId = "unread:${documentId.value}",
        pageIndex = -1,
        dhash = 0L,
        // Blank, so the marker is never offered as a duplicate; it has no page, so it is never listed as a blank page either.
        blank = true,
    )
}
