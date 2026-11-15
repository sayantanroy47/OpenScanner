// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.PdfViewStateDao
import app.openscanner.core.database.PdfViewStateEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The view mode each PDF document was last shown in (M3 3.1, FR-VWR-002).
 *
 * A document that has never been changed reads as [PdfViewMode.DEFAULT]; it has no row until its mode is first set.
 */
class PdfViewStateRepository(
    private val dao: PdfViewStateDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /**
     * The two setters read the row, then write it back with their own field. Without this lock a trim change between the other setter's
     * read and write is lost (R14b): both run on the IO dispatcher, so they can interleave.
     */
    private val writes = Mutex()

    fun observeViewMode(id: DocumentId): Flow<PdfViewMode> =
        dao.observe(id.value).map { row -> row?.let { PdfViewMode.fromName(it.viewMode) } ?: PdfViewMode.DEFAULT }

    suspend fun viewMode(id: DocumentId): PdfViewMode = withContext(dispatchers.io) {
        dao.get(id.value)?.let { PdfViewMode.fromName(it.viewMode) } ?: PdfViewMode.DEFAULT
    }

    suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) {
        withContext(dispatchers.io) {
            writes.withLock {
                // The trim flag is kept when the mode changes: the two are set separately and share one row.
                val trim = dao.get(id.value)?.trimMargins ?: false
                dao.upsert(PdfViewStateEntity(documentId = id.value, viewMode = mode.name, updatedAt = now(), trimMargins = trim))
            }
        }
    }

    /** Whether trim margins are on for the document (FR-VWR-012). A document never changed reads as off. */
    suspend fun trimMargins(id: DocumentId): Boolean = withContext(dispatchers.io) {
        dao.get(id.value)?.trimMargins ?: false
    }

    suspend fun setTrimMargins(id: DocumentId, trim: Boolean) {
        withContext(dispatchers.io) {
            writes.withLock {
                val current = dao.get(id.value)
                val mode = current?.viewMode ?: PdfViewMode.DEFAULT.name
                dao.upsert(PdfViewStateEntity(documentId = id.value, viewMode = mode, updatedAt = now(), trimMargins = trim))
            }
        }
    }
}
