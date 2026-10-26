// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.trash

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Page
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Pages in Trash (Milestone R D3): a page taken out of a document from its selection, or out of the camera's tray.
 *
 * A deleted page loses its row and keeps its files, which is what a page's Undo already relied on; the Trash row holds the
 * page itself (its place, its original, its edits), so Put back is the same re-insert as that Undo, a month later. Delete
 * forever and the purge remove the page's files. The feature that owns pages contributes the handler that calls this; the
 * camera and the document screen write pages here with [addPages].
 */
class PageTrash(private val documents: DocumentRepository) {
    /**
     * Puts the page back at its old place in its document, which comes out of Trash too if it was there. False when the
     * document was deleted forever: there is nothing to put the page back into.
     */
    suspend fun putBack(item: TrashItem): Boolean {
        val page = pageOf(item) ?: return false
        val document = documents.document(page.documentId) ?: return false
        if (documents.page(page.id) != null) return true
        // The document may have fewer pages now; the page goes at the end rather than after a gap.
        val count = documents.pages(page.documentId).size
        if (!documents.reinsertPage(page.copy(index = page.index.coerceAtMost(count))).isSuccess) return false
        if (document.isTrashed) documents.restore(document.id)
        return true
    }

    /** Removes the page's files for good. A page that is back in its document keeps them. */
    suspend fun deleteForever(item: TrashItem) {
        val page = pageOf(item) ?: return
        documents.deletePageFiles(page.documentId, page.id)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** The Trash row's payload for [page]: the page itself. */
        fun payload(page: Page): String = json.encodeToString(Page.serializer(), page)

        /** The page an item holds, or null when its payload cannot be read. */
        fun pageOf(item: TrashItem): Page? = runCatching { json.decodeFromString(Page.serializer(), item.payload) }.getOrNull()

        /** The space a page's files take: its original, its render and its thumbnail. */
        fun sizeOf(page: Page): Long =
            listOfNotNull(page.originalPath, page.renderPath, page.thumbPath).sumOf { path -> File(path).length() }
    }
}

/**
 * Writes [pages] to Trash, one row each, **before** their rows are deleted (the caller deletes them next, with
 * `DocumentActions.deletePages`, which keeps the files). [titleOf] names each row as the person knows it ("Invoice March,
 * page 3"). Returns the items, in the pages' order, for the snackbar's Undo.
 */
suspend fun TrashRepository.addPages(pages: List<Page>, titleOf: (Page) -> String): List<TrashItem> =
    pages.sortedBy { it.index }.map { page ->
        add(
            kind = TrashKinds.PAGE,
            ownerRef = page.id.value,
            title = titleOf(page),
            payload = PageTrash.payload(page),
            sizeBytes = PageTrash.sizeOf(page),
            origin = page.documentId.value,
        )
    }
