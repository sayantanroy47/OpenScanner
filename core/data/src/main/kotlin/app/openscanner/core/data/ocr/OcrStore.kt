// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.ocr

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.firstLineOfDocument
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.OcrResultDao
import app.openscanner.core.database.OcrResultEntity
import app.openscanner.core.database.PageDao
import app.openscanner.core.database.SearchDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * What the database keeps about a page's recognised text (ARD 7.3, M1 1.8-05, 1.8-08).
 *
 * Two things change together when a page has text: the row that records which engine read it and how sure it was, and
 * the search index. Doing them in one place is what makes "the index is written" a property rather than a hope: there
 * is no way to record a page's text without indexing it, and none to edit it without re-indexing, because both go through
 * [save].
 *
 * The words themselves are not here. They live in the page's `ocr.json` (the job writes it), because a dense page is
 * thousands of words and a library list must not read them; the row holds the path and the numbers a list needs.
 */
class OcrStore(
    private val results: OcrResultDao,
    private val search: SearchDao,
    private val pages: PageDao,
    private val documents: DocumentDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /**
     * Called with a page's text each time it is indexed, so the semantic index can cut it into chunks (M6 6.4). The app
     * wires it to the chunker; a caller that only needs word search leaves it out.
     */
    private val onIndexed: suspend (pageId: String, documentId: String, text: String) -> Unit = { _, _, _ -> },
) {
    /**
     * Records a page's recognition and indexes its [text].
     *
     * A page that no longer exists - deleted while its text was being read - is a quiet success: there is nothing to
     * attach the row to, and failing the whole pipeline over a page the user already removed would be wrong.
     */
    suspend fun save(
        pageId: String,
        engine: String,
        engineVersion: String,
        languageTag: String,
        resultPath: String,
        meanConfidence: Float,
        userEdited: Boolean,
        text: String,
    ): OsResult<Unit> = withContext(dispatchers.io) {
        try {
            val page = pages.byId(pageId) ?: return@withContext OsResult.success(Unit)
            // The index first and the OCR row last (R14b). OcrResultDao's row is what says "this page is read": the OCR backfill
            // lists the pages that have no row. A death between the two writes must leave the page without a row, so it is read
            // again; the other order would leave a page with a row and no words, which the backfill never looks at again.
            index(pageId, page.documentId, text)
            results.upsert(
                OcrResultEntity(
                    pageId = pageId,
                    engine = engine,
                    engineVersion = engineVersion,
                    lang = languageTag,
                    resultPath = resultPath,
                    meanConfidence = meanConfidence,
                    userEdited = userEdited,
                    createdAt = now(),
                ),
            )
            OsResult.success(Unit)
        } catch (cancellation: CancellationException) {
            // A cancelled save is not a failed one: the caller must stop, not record an OCR error for the page.
            throw cancellation
        } catch (failure: Exception) {
            OsResult.failure(OsError.Failed("error_ocr_save", failure))
        }
    }

    /** Re-indexes one page with [text], leaving exactly one row for it. */
    suspend fun index(pageId: String, documentId: String, text: String) {
        search.unindexPage(pageId)
        val title = documents.byId(documentId)?.title.orEmpty()
        // A page with no text (a photo, a blank back) still carries its document's title; the search field promises
        // titles as well as page text, so it is indexed whenever there is either.
        if (!(text.isBlank() && title.isBlank())) {
            search.addPage(pageId = pageId, documentId = documentId, text = text, title = title, updatedAt = now())
        }
        // The document's first line of text follows its pages (Milestone R, R.5): it is worked out here, where the text is
        // indexed, so it is never older than the words the search finds. An empty string means the text had no line in it.
        // It is read from the front a few pages at a time, and written only when it changed, so a long document's OCR does not
        // read every page's text and wake every document query once per page.
        documents.setFirstLine(documentId, firstLineOfDocument(documents, documentId).orEmpty())
        onIndexed(pageId, documentId, text)
    }

    /** Takes a page out of the index (it was deleted, or its text was cleared). */
    suspend fun remove(pageId: String) = withContext(dispatchers.io) {
        search.unindexPage(pageId)
        results.deleteForPage(pageId)
    }
}
