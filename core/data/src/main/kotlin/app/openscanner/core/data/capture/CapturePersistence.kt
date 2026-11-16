// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.CaptureSession
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.SourceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.time.Clock

/**
 * Where captured pages land (ARD 7.5, FR-CAP-011).
 *
 * The order matters and is the whole point of this class:
 *
 * 1. the draft document row exists before the first frame, so a session is always recoverable;
 * 2. the original JPEG is streamed to disk atomically BEFORE anything else touches it;
 * 3. only then is the page row written, so a row can never point at a missing or half-written file.
 *
 * A process death at any point therefore leaves either a draft with fewer pages than the user
 * captured, or a draft whose pages are all intact - never a broken document.
 */
class CapturePersistence(
    private val repository: DocumentRepository,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
    /** Told each document a finished session made: the automation API's "scan finished" event (M7 7.5, FR-WFL-004). */
    private val onFinished: (DocumentId) -> Unit = {},
    /**
     * The ids of the pages in Trash, whose files wait in their document's folder for Put back. The startup sweep of page folders
     * keeps these; with no source given (a test, or a container that does not wire Trash) page folders are not swept at all,
     * because a trashed page's folder would look like an orphan.
     */
    private val trashedPageIds: (suspend () -> Set<String>)? = null,
) {
    /** Starts a session: a draft document that the library can offer to resume. */
    suspend fun startSession(
        title: String,
        sourceMode: SourceMode,
        docType: DocumentType,
    ): OsResult<Document> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            repository.create(
                title = title,
                sourceMode = sourceMode,
                docType = docType,
                isDraft = true,
            )
        }.fold(
            onSuccess = { OsResult.success(it) },
            onFailure = { OsResult.failure(OsError.Failed("error_start_session", it)) },
        )
    }

    /**
     * Persists one captured page: file first, then row.
     *
     * @param openStream opens the JPEG's bytes. It is a lambda so the caller decides where the bytes
     *   come from - a CameraX ImageProxy, a file, or a test fixture - and so the stream is opened
     *   inside the IO dispatcher rather than on the caller's thread.
     * @param quad where the page is in the upright picture, as fractions, or null when the camera found
     *   no page; it becomes the page's crop, and the user can still move it in the review screen (M1 1.3-04)
     */
    suspend fun persistPage(
        documentId: DocumentId,
        openStream: () -> InputStream,
        width: Int,
        height: Int,
        quad: Quad? = null,
        /** The lens's focal length in pixels of the long edge, when the camera measured it (S1-C05); null when it did not. */
        focalOfLongEdge: Float? = null,
        /**
         * Set when the page is kept before its outline is settled (the shutter is freed at once, R01a-003): written beside the original
         * before the row, so a page whose outline a process death interrupted is finished when its draft is next opened.
         */
        unsettled: UnsettledOutline? = null,
    ): OsResult<CapturedPage> = withContext(dispatchers.io) {
        // A cancel that has already come (the person backed out, so the camera's scope is cancelled) stops the page before anything is written.
        ensureActive()
        try {
            // The file and its row are one step that a cancel does not split: a cancel that lands during the write does not leave a file
            // without its row, and the cancel is seen at the next suspension point after the page is kept (A1b-023).
            val written = withContext(NonCancellable) {
                writeFileAndRow(documentId, openStream, width, height, quad, focalOfLongEdge, unsettled)
            }
            // The size and the document, never the picture: what the diagnostics log is for (M1 1.25-02).
            app.openscanner.core.common.OsLog.i("Capture", "page ${width}x$height into ${documentId.value}")
            OsResult.success(
                CapturedPage(
                    id = written.page.id,
                    originalPath = written.page.originalPath,
                    originalHash = written.hash,
                    width = width,
                    height = height,
                    capturedAt = Clock.System.now(),
                ),
            )
        } catch (cancelled: CancellationException) {
            // A cancellation is not a failed save: it reaches the coroutine that cancelled it, and nothing is reported as saved.
            throw cancelled
        } catch (failed: Throwable) {
            OsResult.failure<CapturedPage>(OsError.Failed("error_persist_page", failed))
        }
    }

    /**
     * The file of one captured page, then its row. A row that is not written takes its file back at once, so a full disk gets the
     * space; the caller runs it as one non-cancellable step.
     */
    private suspend fun writeFileAndRow(
        documentId: DocumentId,
        openStream: () -> InputStream,
        width: Int,
        height: Int,
        quad: Quad?,
        focalOfLongEdge: Float?,
        unsettled: UnsettledOutline?,
    ): WrittenPage {
        val pageId = Ids.page()
        val target = fileStore.originalFile(documentId, pageId)
        val hash = fileStore.writeAtomically(target, openStream()).getOrThrow()
        val page = try {
            // The note goes before the row: a row is never there without it, so a page whose outline was never settled is known as one.
            if (unsettled != null) fileStore.writeText(unsettledFile(documentId, pageId), unsettled.encode()).getOrThrow()
            repository.addPage(
                documentId = documentId,
                originalPath = target.absolutePath,
                originalHash = hash,
                engineVersion = EngineVersions.CAPTURE_ONLY,
                recipe = Recipe(quad = quad, capturedQuad = quad, focalOfLongEdge = focalOfLongEdge),
                width = width,
                height = height,
                pageId = pageId,
            )
        } catch (failed: Exception) {
            if (repository.page(pageId) == null) fileStore.deletePage(documentId, pageId)
            throw failed
        }
        return WrittenPage(page, hash)
    }

    /**
     * Reopens a document in the camera (FR-CAP-010): a draft left mid-scan, or a finished document the user is
     * adding pages to. The session is rebuilt from the page rows, which is the truth the tray must agree with.
     */
    suspend fun resumeSession(documentId: DocumentId): OsResult<ResumedSession> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            val document = repository.document(documentId) ?: error("No document ${documentId.value}")
            val pages = repository.pages(documentId)
            ResumedSession(
                document = document,
                session = CaptureSession(
                    documentId = documentId,
                    modeId = document.sourceMode,
                    startedAt = Clock.System.now(),
                    pages = pages.map { page ->
                        CapturedPage(
                            id = page.id,
                            originalPath = page.originalPath,
                            originalHash = "",
                            width = page.width,
                            height = page.height,
                            capturedAt = document.createdAt,
                        )
                    },
                ),
                thumbnails = pages.mapNotNull { page -> page.thumbPath?.let { page.id to it } }.toMap(),
                isDraft = repository.isDraft(documentId),
                unsettled = pages.mapNotNull { page -> readUnsettled(documentId, page.id)?.let { page.id to it } }.toMap(),
            )
        }.fold(
            onSuccess = { OsResult.success(it) },
            onFailure = { OsResult.failure(OsError.Failed("error_resume_session", it)) },
        )
    }

    /**
     * Puts [newPageId] where [oldPageId] was and removes the old page: a retake (FR-CAP-009). The new page is
     * saved first, like any capture, so a failure here leaves both pages rather than neither.
     */
    suspend fun replacePage(documentId: DocumentId, oldPageId: PageId, newPageId: PageId): OsResult<Unit> {
        val pages = repository.pages(documentId).map { it.id }
        if (oldPageId !in pages || newPageId !in pages) return OsResult.failure(OsError.Failed("error_replace_page"))
        val ordered = pages.filter { it != newPageId }.map { if (it == oldPageId) newPageId else it } + oldPageId
        // A failed reorder stops here, before the old page goes: otherwise the retake lands at the end of the document, silently.
        val reordered = repository.reorderPages(documentId, ordered)
        if (!reordered.isSuccess) return reordered
        return repository.deletePage(oldPageId)
    }

    /** Removes a page from the session, files included (FR-CAP-009 retake and delete). */
    suspend fun discardPage(pageId: PageId): OsResult<Unit> = repository.deletePage(pageId)

    /**
     * Sets the crop the person settled on when the camera showed them the shot. The camera's own outline stays as the
     * captured quad, so the review's Reset can still go back to it.
     */
    suspend fun setCrop(pageId: PageId, quad: Quad): OsResult<Unit> {
        // Read and written back under the repository's recipe lock, so a turn or filter written meanwhile is kept, not overwritten.
        val result = repository.transformRecipe(pageId) { recipe -> recipe.copy(quad = quad) }
        // A page that is gone has nowhere for the corners to go: that is the persist error the camera says (A1-023), not not-found.
        return if (result.errorOrNull() == OsError.NotFound) OsResult.failure(OsError.Failed("error_persist_page")) else result
    }

    /**
     * Puts the outline the camera settled on in place of the [provisional] one a page was kept with when the shutter was freed
     * (R01a-003), and drops the page's note that it was unsettled. Read and written under the repository's recipe lock, so a filter
     * or a page size a mode wrote is kept; a crop the person already moved (in the review, before a reopened draft was finished)
     * is theirs and is kept too, and only the camera's own outline is replaced. [OsError.NotFound] when the page has gone.
     */
    suspend fun settleOutline(documentId: DocumentId, pageId: PageId, provisional: Quad, quad: Quad): OsResult<Unit> {
        val result = repository.transformRecipe(pageId, touch = false) { recipe ->
            recipe.copy(
                quad = if (recipe.quad == provisional) quad else recipe.quad,
                capturedQuad = if (recipe.capturedQuad == provisional) quad else recipe.capturedQuad,
            )
        }
        if (result.isSuccess || result.errorOrNull() == OsError.NotFound) clearUnsettled(documentId, pageId)
        return result
    }

    /** The bytes of a captured page's original, read on the IO pool, or null when it is missing or cannot be read. */
    suspend fun readOriginal(path: String): ByteArray? = fileStore.readBytesAt(path, MAX_ORIGINAL_BYTES)

    /** Drops the note that a page's outline is still to be settled: it was settled, or the page keeps the outline it has. */
    suspend fun clearUnsettled(documentId: DocumentId, pageId: PageId) {
        withContext(dispatchers.io) { unsettledFile(documentId, pageId).delete() }
    }

    /** The note beside a page's original that its outline is still to be settled, or null when there is none or it cannot be read. */
    private suspend fun readUnsettled(documentId: DocumentId, pageId: PageId): UnsettledOutline? {
        val file = unsettledFile(documentId, pageId)
        if (!withContext(dispatchers.io) { file.exists() }) return null
        return fileStore.readText(file).getOrNull()?.let(UnsettledOutline::decode)
    }

    private fun unsettledFile(documentId: DocumentId, pageId: PageId): java.io.File =
        java.io.File(fileStore.pageDir(documentId, pageId), UNSETTLED_NOTE)

    /** Applies the tray's order to the page rows (FR-CAP-009). */
    suspend fun reorder(documentId: DocumentId, orderedIds: List<PageId>): OsResult<Unit> =
        repository.reorderPages(documentId, orderedIds)

    /** Finishes a session: the draft becomes a normal library document. */
    suspend fun finishSession(documentId: DocumentId): OsResult<Unit> =
        repository.setDraft(documentId, false).also { if (it.isSuccess) onFinished(documentId) }

    /** Abandons a session, files included. */
    suspend fun discardSession(documentId: DocumentId): OsResult<Unit> = repository.purge(documentId)

    /**
     * Finishes a session that held several documents (M1 1.16-04): the separator sheets are thrown away and each run of
     * pages between them becomes a document of its own.
     *
     * A session is one draft document while it is being captured, so the split happens at the end: the separator pages are
     * deleted, one new document is made per group and the group's pages are moved into it with their files, the number and
     * code read off the paper are recorded on it, and the draft - now empty, unless it held pages from before the session -
     * is removed. [titleFor] names the document `index` of `count`, both counted from 1.
     *
     * A split that fails part way puts the draft back as it was, and the documents made so far are removed.
     *
     * @return the new documents in capture order; empty when every page was a separator.
     */
    suspend fun finishSessionSplit(
        draft: DocumentId,
        separatorPageIds: List<PageId>,
        groups: List<SplitGroup>,
        titleFor: (index: Int, count: Int) -> String,
    ): OsResult<List<DocumentId>> = withContext(dispatchers.io) {
        // The order the draft has before anything moves, so a split that fails can put the draft back as it was.
        val draftOrder = catchingUnlessCancelled { repository.pages(draft).map { it.id } }
            .getOrElse { return@withContext OsResult.failure(OsError.Failed("error_split_session", it)) }
        val separators = mutableListOf<Page>()
        val made = mutableListOf<Pair<DocumentId, List<PageId>>>()
        runCatching {
            val source = repository.document(draft) ?: error("No document ${draft.value}")
            // The separator rows go now, but their files stay until the split is complete, so a failure can put them back.
            separators += repository.deletePages(separatorPageIds).getOrThrow()
            groups.forEachIndexed { index, group ->
                val document = repository.create(
                    title = titleFor(index + 1, groups.size),
                    sourceMode = source.sourceMode,
                    docType = source.docType,
                    isDraft = true,
                    // A part's title carries its number in the split; automatic naming leaves it as the split wrote it.
                    lockTitle = true,
                )
                made += (document.id to group.pageIds)
                repository.movePages(group.pageIds, document.id).getOrThrow()
                if (group.asn != null || group.barcode != null) {
                    repository.setLabels(document.id, group.asn, group.barcode, group.barcodeFormat).getOrThrow()
                }
                repository.setDraft(document.id, false).getOrThrow()
            }
            // Pages that were in the draft before the session began are not the session's to split; the draft keeps them.
            // This is the last step that can fail: once it is done, the split is kept.
            if (repository.pages(draft).isEmpty()) {
                // The separators' own folders are still there (they go last, below) and do not count: only a page deleted to Trash
                // keeps the draft from being purged.
                val separatorIds = separators.mapTo(HashSet()) { it.id.value }
                if (fileStore.pageDirectories(draft).all { it.name in separatorIds }) {
                    repository.purge(draft).getOrThrow()
                } else {
                    // Pages deleted from the tray to Trash keep their files in the draft's folder. Purging the draft would take
                    // them while Trash still lists them, so the empty draft goes to Trash instead (it is not listed there with no
                    // pages) and is purged with the rest of Trash.
                    repository.trash(draft).getOrThrow()
                }
                // The separators' pictures go only after the draft is purged or trashed: a failure of that step puts their rows back
                // by the undo below, and a row must not come back naming a picture that was already deleted.
                separators.forEach { repository.deletePageFiles(draft, it.id) }
                made.map { it.first }
            } else {
                repository.setDraft(draft, false).getOrThrow()
                separators.forEach { repository.deletePageFiles(draft, it.id) }
                listOf(draft) + made.map { it.first }
            }
        }.fold(
            onSuccess = { ids ->
                ids.forEach(onFinished)
                OsResult.success(ids)
            },
            onFailure = {
                // A cancel undoes the split too, then goes on as a cancel: it is not a failure to report.
                withContext(NonCancellable) { undoSplit(draft, draftOrder, separators, made) }
                if (it is CancellationException) throw it
                OsResult.failure(OsError.Failed("error_split_session", it))
            },
        )
    }

    /**
     * Puts a split that failed back as it was: each page moved into a made document goes back to the draft and the document
     * is removed, the separator rows come back at their places, and the draft is put in its order. Each step is tried on its
     * own, so a step that fails does not stop the others. A document is removed only once its pages are back, so no file is
     * lost with it.
     */
    private suspend fun undoSplit(
        draft: DocumentId,
        draftOrder: List<PageId>,
        separators: List<Page>,
        made: List<Pair<DocumentId, List<PageId>>>,
    ) {
        made.forEach { (document, pageIds) ->
            if (repository.movePages(pageIds, draft).isSuccess) repository.purge(document)
        }
        separators.sortedBy { it.index }.forEach { repository.reinsertPage(it) }
        repository.reorderPages(draft, draftOrder)
    }

    /**
     * Cleans up after a previous run: a `*.tmp` left by a kill, any document folder whose row
     * has vanished, and, when [trashedPageIds] is given, any page folder inside a document that no page row, kept version or Trash
     * item points at (a page deleted with an Undo that was never used, or a capture whose row was never written). Runs deferred and
     * at low priority at startup (ARD 7.5).
     */
    suspend fun reconcileAtStartup(): OsResult<Int> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            var cleaned = fileStore.sweepTempFiles()
            // A page move that died between its row and its folder is finished first, so the sweep below does not see its folder as a
            // leftover of the document it came from (A14-005). A failure is logged inside, and does not stop the sweep.
            catchingUnlessCancelled { repository.repairPageFolders() }
            // A PDF row whose file never arrived (a death during its import's copy) cannot be opened. Rows made in the last grace period
            // are left: they may belong to an import running now. Only the count is logged.
            val unfinished = repository.removeUnfinishedPdfs(
                createdBeforeMillis = Clock.System.now().toEpochMilliseconds() - UNFINISHED_PDF_GRACE_MILLIS,
            )
            if (unfinished > 0) app.openscanner.core.common.OsLog.w("Reconcile", "$unfinished unfinished PDF document(s) removed")
            cleaned += unfinished
            // The folders are listed before the ids are read. A new document gets its row before its folder (create writes the
            // row first), so a folder that exists at the listing has its row in the ids read after it; the reverse order could
            // delete the folder of a scan started in the meantime.
            val folders = fileStore.documentDirectories()
            val known = repository.allDocumentIds().map { documentId -> documentId.value }.toSet()
            folders.forEach { dir ->
                if (dir.name !in known) {
                    fileStore.deleteDocument(DocumentId(dir.name))
                    cleaned++
                }
            }
            val inTrash = trashedPageIds?.invoke()
            if (inTrash != null) {
                folders.filter { it.name in known }.forEach { dir ->
                    cleaned += repository.sweepOrphanPages(DocumentId(dir.name), keep = inTrash)
                }
            }
            cleaned
        }.fold(
            onSuccess = { OsResult.success(it) },
            onFailure = { OsResult.failure(OsError.Failed("error_reconcile", it)) },
        )
    }
}

/** A captured page's row and the SHA-256 of its file, as [CapturePersistence.persistPage] keeps them. */
private class WrittenPage(val page: Page, val hash: String)

/** A reopened camera session and the document it belongs to. */
data class ResumedSession(
    val document: Document,
    val session: CaptureSession,
    /** The thumbnails the pages already have, so the camera's page stack shows them rather than blank sheets. */
    val thumbnails: Map<PageId, String> = emptyMap(),
    /** True when the document is an unfinished scan rather than a saved document the camera adds pages to. */
    val isDraft: Boolean = false,
    /** The pages kept at the shutter whose outline was never settled (the app closed first), and what settling them needs. */
    val unsettled: Map<PageId, UnsettledOutline> = emptyMap(),
)

/**
 * What the camera needs to settle the outline of a page it kept before finding it (R01a-003): the part of the picture the viewfinder
 * showed ([viewport], an upright rectangle as a quad), the outline the page was kept with ([provisional]), the viewfinder's own
 * outline at the shutter ([live], null when it had none), and the mode the page was taken in. All in fractions of the upright picture.
 */
data class UnsettledOutline(
    val viewport: Quad,
    val provisional: Quad,
    val live: Quad?,
    val modeId: String,
) {
    /** One line per field, the numbers in a fixed locale, so the note reads back the same on any phone. */
    fun encode(): String = buildString {
        appendLine(FORMAT)
        appendLine(viewport.toFloats().joinToString(" "))
        appendLine(provisional.toFloats().joinToString(" "))
        appendLine(live?.toFloats()?.joinToString(" ") ?: NONE)
        appendLine(modeId)
    }

    companion object {
        private const val FORMAT = "unsettled-outline 1"
        private const val NONE = "-"
        private const val CORNER_FLOATS = 8
        private const val LINES = 5

        /** The note read back, or null when it is not one this build wrote (a torn or foreign file is not trusted). */
        fun decode(text: String): UnsettledOutline? {
            val lines = text.lines()
            if (lines.size < LINES || lines[0] != FORMAT) return null
            fun quad(line: String): Quad? {
                val numbers = line.trim().split(' ').mapNotNull { it.toFloatOrNull() }
                if (numbers.size != CORNER_FLOATS || numbers.any { !it.isFinite() }) return null
                return Quad.fromFloats(numbers.toFloatArray())
            }
            val viewport = quad(lines[1]) ?: return null
            val provisional = quad(lines[2]) ?: return null
            val live = if (lines[3].trim() == NONE) null else quad(lines[3]) ?: return null
            val modeId = lines[4].trim().takeIf { it.isNotEmpty() } ?: return null
            return UnsettledOutline(viewport, provisional, live, modeId)
        }
    }
}

/** The name of the note beside a page's original that its outline is still to be settled. */
private const val UNSETTLED_NOTE = "outline.unsettled"

/** The largest original read back for its outline: far above a 200 MP camera's JPEG, far below what would not fit in memory. */
private const val MAX_ORIGINAL_BYTES = 128L * 1024 * 1024

/** One document cut from a session: its pages in order, and what was read off the paper for it (M1 1.16-04). */
data class SplitGroup(
    val pageIds: List<PageId>,
    val asn: Long?,
    val barcode: String?,
    /** The symbology the barcode was read as (FR-LIB-016), or null when unknown. */
    val barcodeFormat: String? = null,
)

/** How old a PDF document with no file must be before the startup reconciliation removes it: a running import's copy is far younger. */
private const val UNFINISHED_PDF_GRACE_MILLIS = 10L * 60 * 1000
