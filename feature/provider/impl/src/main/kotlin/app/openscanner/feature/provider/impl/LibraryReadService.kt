// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.feature.applock.api.AppLock
import app.openscanner.feature.applock.api.AppLockState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What the documents provider reads from the library (M7 7.5, FR-INT-003).
 *
 * It is the one place the provider's rules are applied to the library: a trashed document is never listed, a document the person
 * marked sensitive is never listed (the shelf opens those only after the lock is passed again, FR-LIB-016), and nothing is read while the
 * app lock is up.
 *
 * KDoc for M8 8.6 (the private vault): when the vault exists, its items must be excluded by [visible] here as well. There is no vault
 * yet, so there is nothing to exclude.
 */
@Inject
@SingleIn(AppScope::class)
class LibraryReadService(
    private val documents: DocumentRepository,
    private val folders: FolderRepository,
    private val searchProvider: SearchProvider,
    private val export: ExportDocument,
    private val appLock: AppLock,
    private val dispatchers: AppDispatchers,
) {
    /** True while the app lock is up: then nothing of the library is listed or read (FR-SEC-004). */
    fun locked(): Boolean = appLock.state.value != AppLockState.Open

    /** Folders directly under [parent] (null: the top level), by name. */
    suspend fun childFolders(parent: FolderId?): List<Folder> = withContext(dispatchers.io) {
        folders.observeAll().first()
            .filter { it.parentId == parent }
            .sortedBy { it.name.lowercase() }
    }

    /** Documents directly in [folder] (null: the top level), newest first. */
    suspend fun childDocuments(folder: FolderId?): List<Document> = withContext(dispatchers.io) {
        documents.observeLive().first()
            .filter { it.folder == folder && visible(it) }
            .sortedByDescending { it.updatedAt }
    }

    suspend fun folder(id: FolderId): Folder? = withContext(dispatchers.io) { folders.folder(id) }

    /** The document, when it may be shown. */
    suspend fun document(id: DocumentId): Document? = withContext(dispatchers.io) {
        documents.document(id)?.takeIf { visible(it) }
    }

    /** The newest [limit] documents, for the Recents view. */
    suspend fun recent(limit: Int): List<Document> = withContext(dispatchers.io) {
        documents.observeLive().first()
            .filter { visible(it) }
            .sortedByDescending { it.updatedAt }
            .take(limit)
    }

    /** The documents whose title or text holds [query], best first, at most [limit] of them. */
    suspend fun findDocuments(query: String, limit: Int): List<Document> {
        val hits = searchProvider.search(query, limit = limit).getOrNull() ?: return emptyList()
        return hits.map { it.documentId }.distinct().mapNotNull { id -> document(DocumentId(id)) }
    }

    /**
     * The document as a PDF in [folder], for the system to read. A copy made for this version of the document is reused, and an older copy
     * of the same document is removed. Null when the document may not be shown or the export fails.
     */
    suspend fun exportPdf(id: DocumentId, folder: File): File? {
        val document = document(id) ?: return null
        return withContext(dispatchers.io) {
            // One export at a time: two opens of the same document would otherwise delete and write the same cache file, and a
            // reader could be handed a copy that is still being written.
            exportLock.withLock {
                folder.mkdirs()
                val name = "${id.value}-${document.updatedAt.toEpochMilliseconds()}.pdf"
                val target = File(folder, name)
                if (target.isFile && target.length() > 0L) return@withLock target
                val stale = Regex(Regex.escape(id.value) + "-\\d+\\.pdf(\\.part)?")
                folder.listFiles()?.filter { stale.matches(it.name) && it.name != name }?.forEach { it.delete() }
                val artifact = export.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull()
                    ?: return@withLock null
                // The copy is written under a partial name and renamed once whole, so a copy cut short by a crash is never reused:
                // the reuse test above only looks at the size.
                val partial = File(folder, "$name.part")
                File(artifact.path).copyTo(partial, overwrite = true)
                target.delete()
                if (!partial.renameTo(target)) {
                    partial.delete()
                    return@withLock null
                }
                target
            }
        }
    }

    /**
     * Removes the cache copies in [folder] of documents that may no longer be shown: deleted, trashed or marked sensitive since
     * they were copied, and every copy while the app lock is up, since nothing of the library may stay readable then. A copy is kept
     * only while its document is visible; nothing else in the folder is touched.
     */
    suspend fun removeHiddenCopies(folder: File) {
        val copies = withContext(dispatchers.io) { folder.listFiles()?.toList().orEmpty() }
        val lockedNow = locked()
        for (copy in copies) {
            val id = COPY_NAME.matchEntire(copy.name)?.groupValues?.get(1) ?: continue
            if (lockedNow || document(DocumentId(id)) == null) withContext(dispatchers.io) { copy.delete() }
        }
    }

    /** The first page's thumbnail file for [id], when one has been made. */
    suspend fun thumbnail(id: DocumentId): File? {
        val document = document(id) ?: return null
        val path = document.coverThumbPath ?: return null
        return withContext(dispatchers.io) { File(path).takeIf { it.isFile } }
    }

    /** Emits when what the provider shows may have changed: the library, or the app lock. Bursts are joined. */
    fun changes(): Flow<Unit> = merge(
        documents.observeLive().map { },
        appLock.state.map { },
    ).debounce(CHANGE_DEBOUNCE_MILLIS)

    private fun visible(document: Document): Boolean = !document.isTrashed && !document.sensitive

    private val exportLock = Mutex()

    private companion object {
        const val CHANGE_DEBOUNCE_MILLIS = 300L

        /** A cache copy's name: its document's id, then the time the document was last changed, as `exportPdf` names it. */
        val COPY_NAME = Regex("(.+)-\\d+\\.pdf(\\.part)?")
    }
}
