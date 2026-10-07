// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.SourceMode
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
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
    )

    /** Creates the draft a capture session writes into from its first frame (FR-CAP-011). */
    suspend fun startDraft(sourceMode: SourceMode, docType: DocumentType): Document =
        create(sourceMode = sourceMode, docType = docType, isDraft = true)

    /** Turns a draft into a real library document once the user finishes the session. */
    suspend fun finishDraft(documentId: DocumentId): OsResult<Unit> = repository.setDraft(documentId, false)

    suspend fun rename(documentId: DocumentId, title: String): OsResult<Unit> =
        if (title.isBlank()) {
            OsResult.failure(OsError.Failed("error_title_empty"))
        } else {
            repository.rename(documentId, title)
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
        return repository.purge(documentId)
    }

    /** Empties the trash, purging everything whose retention has expired. */
    suspend fun purgeExpired(now: Instant = Clock.System.now()): Int =
        withContext(dispatchers.io) {
            val cutoff = now.minus(Document.TRASH_RETENTION).toEpochMilliseconds()
            val expired = repository.expiredTrash(cutoff)
            expired.forEach { document -> repository.purge(document.id) }
            expired.size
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

    suspend fun duplicatePage(pageId: PageId): OsResult<Page> = repository.duplicatePage(pageId)

    suspend fun reorderPages(documentId: DocumentId, orderedIds: List<PageId>): OsResult<Unit> =
        repository.reorderPages(documentId, orderedIds)

    /** Moves one page by [delta] positions; the grid's reorder controls call this. */
    suspend fun movePage(documentId: DocumentId, pageId: PageId, delta: Int): OsResult<Unit> {
        val pages = repository.pages(documentId)
        val from = pages.indexOfFirst { it.id == pageId }
        if (from < 0) return OsResult.failure(OsError.NotFound)
        val to = (from + delta).coerceIn(0, pages.lastIndex)
        if (to == from) return OsResult.success(Unit)
        val reordered = pages.toMutableList().apply { add(to, removeAt(from)) }
        return repository.reorderPages(documentId, reordered.map { it.id })
    }

    suspend fun rotatePage(pageId: PageId, degrees: Int): OsResult<Unit> {
        val page = repository.page(pageId) ?: return OsResult.failure(OsError.NotFound)
        val rotation = ((page.recipe.rotation + degrees) % 360 + 360) % 360
        return repository.updateRecipe(pageId, page.recipe.copy(rotation = rotation))
    }

    suspend fun resetPage(pageId: PageId): OsResult<Unit> {
        val page = repository.page(pageId) ?: return OsResult.failure(OsError.NotFound)
        repository.snapshot(page.documentId, reason = "reset-page").getOrNull()
        return repository.updateRecipe(pageId, Recipe())
    }

    /** Restores pages the user just deleted, in their original order. */
    suspend fun restorePages(documents: List<Page>): OsResult<Unit> {
        documents.sortedBy { it.index }.forEach { page -> repository.reinsertPage(page) }
        return OsResult.success(Unit)
    }

    suspend fun snapshot(documentId: DocumentId, reason: String = "manual") =
        repository.snapshot(documentId, reason)

    private fun defaultTitle(docType: DocumentType, sourceMode: SourceMode): String {
        val label = when {
            docType != DocumentType.UNKNOWN -> docType.id.replace('_', ' ')
            sourceMode != SourceMode.DOCUMENT -> sourceMode.id.replace('_', ' ')
            else -> "Scan"
        }
        // The pattern is resolved per call rather than cached in a field: the user can change the
        // system language while the app is running, and a title stamped in the previous locale would
        // be wrong.
        val stamp = DateTimeFormatter
            .ofPattern("d MMM yyyy HH:mm", Locale.getDefault())
            .format(java.time.LocalDateTime.now(ZoneId.systemDefault()))
        return label.replaceFirstChar { it.uppercase() } + " " + stamp
    }
}
