// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.imaging.Luma
import app.openscanner.core.domain.imaging.PageQuality
import app.openscanner.core.domain.imaging.ThumbnailMaker
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The document use cases (ARD 5.1 core:domain).
 *
 * ViewModels call these and nothing else: naming, default titles, snapshot policies and the
 * undo-friendly ordering of destructive work all live here, so two screens cannot drift apart.
 */
class DocumentActions(
    private val repository: DocumentRepository,
    private val dispatchers: AppDispatchers,
    /** Asks for a document's renders and thumbnails to be (re)made; the app passes the WorkManager scheduler. */
    private val processing: ProcessingRequester = ProcessingRequester.None,
    /**
     * The page operations a turn and a reset go through, so they are recorded the way the review screen records them: a turn is
     * the person's own, and the page is processed again. Built over the same repository and processing by default.
     */
    private val operations: PageOperations = PageOperations(repository, processing),
    /** The title of a scan made without a more specific one. The app passes its own language's word; the default is English. */
    private val scanTitle: String = "Scan",
    /**
     * The one Trash, read when the purge runs rather than when this is built, since the app's graph that holds it is made after
     * this. Through it, the 30-day purge also drops the Trash rows of pages taken out of a purged document, whose files go with
     * it. Null (tests, or before the graph exists) purges through the repository alone.
     */
    private val trash: () -> TrashRepository? = { null },
) {
    /**
     * Creates a document with the default name for its source.
     *
     * The name is a real sentence ("Scan 7 Oct 2026 14:05") rather than "Untitled", because a
     * library of untitled documents is unusable and renaming is optional (FR-LIB-005).
     */
    suspend fun create(
        sourceMode: SourceMode = SourceMode.DOCUMENT,
        docType: DocumentType = DocumentType.UNKNOWN,
        title: String? = null,
        isDraft: Boolean = false,
    ): Document = repository.create(
        title = title ?: defaultTitle(docType, sourceMode),
        sourceMode = sourceMode,
        docType = docType,
        isDraft = isDraft,
        // A title the caller gave is a choice; only the default one may be replaced by automatic naming.
        lockTitle = title != null,
    )

    /** Creates the draft a capture session writes into from its first frame (FR-CAP-011). */
    suspend fun startDraft(sourceMode: SourceMode, docType: DocumentType): Document =
        create(sourceMode = sourceMode, docType = docType, isDraft = true)

    /** What [inspectCapture] found: the quality flags and the thumbnail it wrote, if it could. */
    data class CaptureInspection(val qualityFlags: Int, val thumbnailPath: String?)

    /**
     * Looks at a captured page once: records what is wrong with it, if anything (FR-CAP-008), and writes its
     * thumbnail (M1 1.4-15). One decode serves both, which matters because the decode is the expensive part.
     *
     * The page is decoded upright at a bounded size, so a 48 MP capture is checked on an 800-pixel picture and
     * the work stays well under a second. The answer is stored on the page, which is what lets the tray offer a
     * retake and remember that the user said no. A page that cannot be read reports nothing wrong: a failed
     * check must never invent a problem.
     *
     * @return the [app.openscanner.core.model.QualityFlag] bits found, 0 when none
     */
    suspend fun inspectCapture(pageId: PageId): CaptureInspection {
        val nothing = CaptureInspection(0, null)
        val page = repository.page(pageId) ?: return nothing
        // The file is read on the IO pool and decoded on the CPU pool: a blocking read of a large original must not hold a thread
        // the analysis of the next frames needs. An original that cannot be read reports nothing wrong, as a failed decode does.
        val bytes = withContext(dispatchers.io) {
            try {
                java.io.File(page.originalPath).readBytes()
            } catch (failure: java.io.IOException) {
                null
            }
        } ?: return nothing
        return withContext(dispatchers.default) { inspect(pageId, page, bytes) ?: nothing }
    }

    private suspend fun inspect(pageId: PageId, page: Page, bytes: ByteArray): CaptureInspection? {
        val bitmap = UprightBitmap.decode(bytes, PageQuality.ANALYSIS_EDGE) ?: return null
        try {
            val quad = page.recipe.quad
            val flags = PageQuality.assess(
                frame = Luma.fromBitmap(bitmap),
                quad = quad ?: Quad.FULL,
                pageFound = quad != null && quad != Quad.FULL,
            )
            repository.setQuality(pageId, flags)
            val thumbnail = ThumbnailMaker.jpeg(bitmap, quad)?.let { repository.writeThumbnail(pageId, it) }
            return CaptureInspection(flags, thumbnail)
        } finally {
            bitmap.recycle()
        }
    }

    /** The user said a flagged page is fine (FR-CAP-008). */
    suspend fun dismissQuality(pageId: PageId) = repository.dismissQuality(pageId)

    /** Turns a draft into a real library document once the user finishes the session. */
    suspend fun finishDraft(documentId: DocumentId): OsResult<Unit> =
        repository.setDraft(documentId, false).also { if (it.isSuccess) processing.request(documentId) }

    /** Asks for [documentId] to be processed again, after a recipe changed (M1 1.5-03). */
    fun reprocess(documentId: DocumentId) = processing.request(documentId)

    /** Renames the document. The name is kept as the person typed it, without the spaces at either end. */
    suspend fun rename(documentId: DocumentId, title: String): OsResult<Unit> {
        val name = title.trim()
        return if (name.isEmpty()) {
            OsResult.failure(OsError.Failed("error_title_empty"))
        } else {
            repository.rename(documentId, name)
        }
    }

    /**
     * Trashes a document. It stays restorable for 30 days and no file is touched, so the undo
     * snackbar is a single row update (FR-LIB-006, FR-UX-005).
     */
    suspend fun trash(documentId: DocumentId): OsResult<Unit> = repository.trash(documentId)

    suspend fun restore(documentId: DocumentId): OsResult<Unit> = repository.restore(documentId)

    /** Permanently deletes a document. The UI confirms first: this one is irreversible. */
    suspend fun purge(documentId: DocumentId): OsResult<Unit> {
        repository.snapshot(documentId, reason = "purge").getOrNull()
        return repository.purge(documentId, deleteExports = true)
    }

    /** Empties the trash, purging everything whose retention has expired. */
    suspend fun purgeExpired(now: Instant = Clock.System.now()): Int =
        withContext(dispatchers.io) {
            val cutoff = now.minus(Document.TRASH_RETENTION).toEpochMilliseconds()
            // The empty shells a merge leaves go as soon as its undo is long gone; they hold no page to keep for 30 days.
            val emptyCutoff = now.minus(EMPTY_SHELL_RETENTION).toEpochMilliseconds()
            val expired = repository.expiredTrash(cutoff) +
                repository.expiredTrash(emptyCutoff).filter { it.pageCount == 0 }
            // Only the purges that went through are counted: a document that could not be purged is still in Trash.
            val trash = trash()
            var purged = 0
            var firstFailure: Throwable? = null
            for (document in expired.distinctBy { it.id }) {
                // One document that throws must not hold the rest until the next run (A9c-022). Each purge is tried on its own, a
                // cancellation stops the run, and the first failure is raised after the others are done, so the worker still retries.
                try {
                    val gone = trash?.purgeDocument(document.id) ?: repository.purge(document.id, deleteExports = true).isSuccess
                    if (gone) purged++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    if (firstFailure == null) firstFailure = failure
                }
            }
            firstFailure?.let { throw it }
            purged
        }

    // ---------------------------------------------------------------- pages

    suspend fun deletePage(pageId: PageId): OsResult<Unit> {
        val page = repository.page(pageId) ?: return OsResult.success(Unit)
        repository.snapshot(page.documentId, reason = "delete-page").getOrNull()
        return repository.deletePage(pageId)
    }

    /** Deletes several pages behind one snapshot, so a single undo restores them all. */
    suspend fun deletePages(pageIds: List<PageId>): OsResult<List<Page>> {
        if (pageIds.isEmpty()) return OsResult.success(emptyList())
        val documentId = repository.page(pageIds.first())?.documentId
        if (documentId != null) repository.snapshot(documentId, reason = "delete-pages").getOrNull()
        return repository.deletePages(pageIds)
    }

    /**
     * Copies the page next to itself, through [PageOperations.duplicate], which asks for the copy to be processed (its picture is
     * not made yet) and returns the undo that removes it.
     */
    suspend fun duplicatePage(pageId: PageId): OsResult<UndoToken> = operations.duplicate(pageId)

    suspend fun reorderPages(documentId: DocumentId, orderedIds: List<PageId>): OsResult<Unit> =
        repository.reorderPages(documentId, orderedIds)

    /**
     * Moves one page by [delta] positions; the grid's and the filmstrip's reorder call this. Goes through [PageOperations.move], which
     * returns the undo that puts the page back, so a reorder is taken back from the snackbar like every other page change (FR-UX-005).
     * A move that would change nothing fails, and the caller offers no undo for it.
     */
    suspend fun movePage(documentId: DocumentId, pageId: PageId, delta: Int): OsResult<UndoToken> =
        operations.move(documentId, pageId, delta)

    /**
     * Turns a page a quarter turn. Goes through [PageOperations.rotate], which marks the turn as the person's (so the orientation
     * model never turns it back) and asks for the page to be processed, so the grid's thumbnail turns with it.
     */
    suspend fun rotatePage(pageId: PageId, degrees: Int): OsResult<UndoToken> = operations.rotate(pageId, degrees)

    /**
     * Puts the page back to the edits it was captured with, keeping a snapshot first, and returns the undo that puts the edits back.
     * Goes through [PageOperations.resetEdits], which keeps the detected corners to return to; a reset that cleared them would leave
     * the review screen nothing to restore.
     */
    suspend fun resetPage(pageId: PageId): OsResult<UndoToken> {
        val page = repository.page(pageId) ?: return OsResult.failure(OsError.NotFound)
        repository.snapshot(page.documentId, reason = "reset-page").getOrNull()
        return operations.resetEdits(pageId)
    }

    /** Restores pages the user just deleted, in their original order. */
    suspend fun restorePages(documents: List<Page>): OsResult<Unit> {
        // A page that cannot go back is reported, not passed over: the caller must not say "restored" about a page that is still gone.
        documents.sortedBy { it.index }.forEach { page ->
            repository.reinsertPage(page).errorOrNull()?.let { return OsResult.failure(it) }
        }
        return OsResult.success(Unit)
    }

    suspend fun snapshot(documentId: DocumentId, reason: String = "manual") =
        repository.snapshot(documentId, reason)

    private fun defaultTitle(docType: DocumentType, sourceMode: SourceMode): String {
        val label = when {
            docType != DocumentType.UNKNOWN -> docType.id.replace('_', ' ')
            sourceMode != SourceMode.DOCUMENT -> sourceMode.id.replace('_', ' ')
            else -> scanTitle
        }
        // The pattern is resolved per call rather than cached in a field: the user can change the
        // system language while the app is running, and a title stamped in the previous locale would
        // be wrong.
        val now = java.time.ZonedDateTime.now(ZoneId.systemDefault())
        val stamp = "${app.openscanner.core.common.OsDates.date(now.toLocalDate())}, ${app.openscanner.core.common.OsDates.clock(now)}"
        return label.replaceFirstChar { it.uppercase() } + " " + stamp
    }
}

/** How long the empty document a merge leaves in the trash is kept: well past the undo, short of the 30 days. */
private val EMPTY_SHELL_RETENTION = kotlin.time.Duration.parse("1h")
