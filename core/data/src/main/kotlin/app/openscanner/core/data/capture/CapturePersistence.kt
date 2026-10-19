// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.CaptureSession
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.SourceMode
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
) {
    /** Starts a session: a draft document that the library can offer to resume. */
    suspend fun startSession(
        title: String,
        sourceMode: SourceMode,
        docType: DocumentType,
    ): OsResult<Document> = withContext(dispatchers.io) {
        runCatching {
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
    ): OsResult<CapturedPage> = withContext(dispatchers.io) {
        runCatching {
            val pageId = Ids.page()
            val target = fileStore.originalFile(documentId, pageId)
            val hash = fileStore.writeAtomically(target, openStream()).getOrThrow()
            val page = repository.addPage(
                documentId = documentId,
                originalPath = target.absolutePath,
                originalHash = hash,
                engineVersion = EngineVersions.CAPTURE_ONLY,
                recipe = Recipe(quad = quad, capturedQuad = quad),
                width = width,
                height = height,
                pageId = pageId,
            )
            // The size and the document, never the picture: what the diagnostics log is for (M1 1.25-02).
            app.openscanner.core.common.OsLog.i("Capture", "page ${width}x$height into ${documentId.value}")
            CapturedPage(
                id = page.id,
                originalPath = page.originalPath,
                originalHash = hash,
                width = width,
                height = height,
                capturedAt = Clock.System.now(),
            )
        }.fold(
            onSuccess = { OsResult.success(it) },
            onFailure = { OsResult.failure(OsError.Failed("error_persist_page", it)) },
        )
    }

    /**
     * Reopens a document in the camera (FR-CAP-010): a draft left mid-scan, or a finished document the user is
     * adding pages to. The session is rebuilt from the page rows, which is the truth the tray must agree with.
     */
    suspend fun resumeSession(documentId: DocumentId): OsResult<ResumedSession> = withContext(dispatchers.io) {
        runCatching {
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
        repository.reorderPages(documentId, ordered)
        return repository.deletePage(oldPageId)
    }

    /** Removes a page from the session, files included (FR-CAP-009 retake and delete). */
    suspend fun discardPage(pageId: PageId): OsResult<Unit> = repository.deletePage(pageId)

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
     * @return the new documents in capture order; empty when every page was a separator.
     */
    suspend fun finishSessionSplit(
        draft: DocumentId,
        separatorPageIds: List<PageId>,
        groups: List<SplitGroup>,
        titleFor: (index: Int, count: Int) -> String,
    ): OsResult<List<DocumentId>> = withContext(dispatchers.io) {
        runCatching {
            val source = repository.document(draft) ?: error("No document ${draft.value}")
            separatorPageIds.forEach { repository.deletePage(it).getOrThrow() }
            val made = groups.mapIndexed { index, group ->
                val document = repository.create(
                    title = titleFor(index + 1, groups.size),
                    sourceMode = source.sourceMode,
                    docType = source.docType,
                    isDraft = true,
                    // A part's title carries its number in the split; automatic naming leaves it as the split wrote it.
                    lockTitle = true,
                )
                repository.movePages(group.pageIds, document.id).getOrThrow()
                if (group.asn != null || group.barcode != null) {
                    repository.setLabels(document.id, group.asn, group.barcode, group.barcodeFormat).getOrThrow()
                }
                repository.setDraft(document.id, false).getOrThrow()
                document.id
            }
            // Pages that were in the draft before the session began are not the session's to split; the draft keeps them.
            if (repository.pages(draft).isEmpty()) {
                repository.purge(draft).getOrThrow()
                made
            } else {
                repository.setDraft(draft, false).getOrThrow()
                listOf(draft) + made
            }
        }.fold(
            onSuccess = { made -> made.forEach(onFinished); OsResult.success(made) },
            onFailure = { OsResult.failure(OsError.Failed("error_split_session", it)) },
        )
    }

    /**
     * Cleans up after a previous run: a `*.tmp` left by a kill, and any document folder whose row
     * has vanished. Runs deferred and at low priority at startup (ARD 7.5).
     */
    suspend fun reconcileAtStartup(): OsResult<Int> = withContext(dispatchers.io) {
        runCatching {
            var cleaned = fileStore.sweepTempFiles()
            val known = repository.allDocumentIds().map { documentId -> documentId.value }.toSet()
            fileStore.documentDirectories().forEach { dir ->
                if (dir.name !in known) {
                    fileStore.deleteDocument(DocumentId(dir.name))
                    cleaned++
                }
            }
            cleaned
        }.fold(
            onSuccess = { OsResult.success(it) },
            onFailure = { OsResult.failure(OsError.Failed("error_reconcile", it)) },
        )
    }
}

/** A reopened camera session and the document it belongs to. */
data class ResumedSession(
    val document: Document,
    val session: CaptureSession,
    /** The thumbnails the pages already have, so the camera's page stack shows them rather than blank sheets. */
    val thumbnails: Map<PageId, String> = emptyMap(),
    /** True when the document is an unfinished scan rather than a saved document the camera adds pages to. */
    val isDraft: Boolean = false,
)

/** One document cut from a session: its pages in order, and what was read off the paper for it (M1 1.16-04). */
data class SplitGroup(
    val pageIds: List<PageId>,
    val asn: Long?,
    val barcode: String?,
    /** The symbology the barcode was read as (FR-LIB-016), or null when unknown. */
    val barcodeFormat: String? = null,
)
