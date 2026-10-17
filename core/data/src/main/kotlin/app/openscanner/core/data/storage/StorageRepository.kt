// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.storage

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.StorageBreakdown
import kotlinx.coroutines.withContext

/**
 * The storage manager's numbers and its clean-up actions (FR-LIB-013).
 *
 * What is cleared is only what can be made again: render caches (a page's rendered view, redone on the next view) and the export
 * cache (a share or save, redone on the next one). Originals, thumbnails, OCR text, version snapshots and voice notes are never
 * cleared here: they are what the person keeps. The screen asks before it calls any of these; nothing here can be undone, and nothing
 * needs to be, because the cleared files come back on their own.
 *
 * Compacting originals is not offered: an original is the immutable capture (ADR-0004), and re-encoding it would change what the
 * person scanned.
 */
class StorageRepository(
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
) {
    /** The library and the export cache, by kind. */
    suspend fun usage(): StorageBreakdown = fileStore.libraryBreakdown()

    /** Deletes every document's render cache. Returns the bytes freed. */
    suspend fun clearRenders(): OsResult<Long> = withContext(dispatchers.io) {
        runCatching {
            fileStore.documentDirectories().fold(0L) { freed, dir ->
                freed + fileStore.clearRenders(DocumentId(dir.name))
            }
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_storage_clear", it)) })
    }

    /** Empties the export cache. Returns the bytes freed. */
    suspend fun clearExports(): OsResult<Long> = withContext(dispatchers.io) {
        runCatching {
            val before = fileStore.libraryBreakdown().exportBytes
            fileStore.clearExportCache()
            before
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_storage_clear", it)) })
    }
}
