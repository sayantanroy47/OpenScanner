// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.storage

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.StorageBreakdown
import kotlinx.coroutines.withContext

/** One document and what it takes on disk, by kind (FR-LIB-013). [total] is every kind added together. */
data class DocumentUsage(
    val id: DocumentId,
    val title: String,
    val breakdown: StorageBreakdown,
) {
    val total: Long get() = breakdown.totalBytes
}

/**
 * The storage manager's numbers and its clean-up actions (FR-LIB-013).
 *
 * What is cleared is only what can be made again: render caches (a page's rendered view, redone on the next view) and the export
 * cache (a share or save, redone on the next one). Originals, thumbnails, OCR text, version snapshots and voice notes are never
 * cleared here: they are what the person keeps. The clean-up acts at once; nothing needs confirming, because what it removes comes back
 * on its own.
 *
 * Compacting originals is not offered: an original is the immutable capture (ADR-0004), and re-encoding it would change what the
 * person scanned.
 *
 * The per-document figures ([largestDocuments], [breakdownOf]) are read from disk, the same as the library's: nothing is kept in a
 * second record that could drift from the files.
 */
class StorageRepository(
    private val fileStore: FileStore,
    private val documents: DocumentRepository,
    private val dispatchers: AppDispatchers,
) {
    /** The library and the export cache, by kind. */
    suspend fun usage(): StorageBreakdown = fileStore.libraryBreakdown()

    /** One document's files, by kind: the figures the document details sheet shows. */
    suspend fun breakdownOf(document: DocumentId): StorageBreakdown = fileStore.breakdownOf(document)

    /**
     * The live documents that take the most space, largest first, at most [limit] of them. A document with no files on disk is left out,
     * because there is nothing in it to clear or to show.
     */
    suspend fun largestDocuments(limit: Int = LARGEST_LIMIT): List<DocumentUsage> = withContext(dispatchers.io) {
        val all = documents.allDocumentIds().mapNotNull { id ->
            val title = documents.document(id)?.title ?: return@mapNotNull null
            DocumentUsage(id, title, fileStore.breakdownOf(id))
        }
        rankLargest(all, limit)
    }

    /** Deletes every document's render cache. Returns the bytes freed. */
    suspend fun clearRenders(): OsResult<Long> = withContext(dispatchers.io) {
        runCatching {
            fileStore.documentDirectories().fold(0L) { freed, dir ->
                freed + fileStore.clearRenders(DocumentId(dir.name))
            }
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_storage_clear", it)) })
    }

    /**
     * Empties the export cache except live work (a LAN transfer's session and shared files, signature captures, and anything written in
     * the last couple of minutes). Returns the bytes actually freed, as [FileStore.clearExportCache] measured them.
     */
    suspend fun clearExports(): OsResult<Long> = withContext(dispatchers.io) {
        runCatching { fileStore.clearExportCache() }
            .fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_storage_clear", it)) })
    }

    companion object {
        /** How many documents the storage manager lists: enough to show where the space went, short enough to read. */
        const val LARGEST_LIMIT: Int = 20
    }
}

/**
 * The documents that take any space, largest first, at most [limit] of them. Kept apart so the order and the cut can be tested without
 * a file system. A document of no bytes is not listed; ties keep their title order, so a list does not shuffle between two reads.
 */
internal fun rankLargest(usages: List<DocumentUsage>, limit: Int): List<DocumentUsage> = usages
    .filter { it.total > 0L }
    .sortedWith(compareByDescending<DocumentUsage> { it.total }.thenBy { it.title })
    .take(limit.coerceAtLeast(0))
