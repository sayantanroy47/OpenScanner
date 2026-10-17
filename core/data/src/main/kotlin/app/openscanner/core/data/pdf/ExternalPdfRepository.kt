// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.ExternalPdfDao
import app.openscanner.core.database.ExternalPdfEntity
import app.openscanner.core.model.ExternalPdf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The PDFs other apps shared with OpenScanner to be read, not imported (M3 3.2, FR-VWR-008): a recent list, most recent first.
 *
 * A row is an address and a name, never the file. Forgetting one leaves the library and the file where the sender kept it alone.
 */
class ExternalPdfRepository(
    private val dao: ExternalPdfDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The most recent PDFs, at most [limit] of them, most recent first. */
    fun observeRecent(limit: Int = RECENT_LIMIT): Flow<List<ExternalPdf>> =
        dao.observeRecent(limit).map { rows -> rows.map { it.toModel() } }

    suspend fun find(uri: String): ExternalPdf? = withContext(dispatchers.io) {
        dao.get(uri)?.toModel()
    }

    /**
     * Records that [uri] was opened now. [readPersisted] says whether the grant to read it was kept, so the list can say the
     * address will open again. A blank [displayName] is kept as the address itself.
     */
    suspend fun opened(uri: String, displayName: String, readPersisted: Boolean): ExternalPdf = withContext(dispatchers.io) {
        val row = ExternalPdfEntity(
            uri = uri,
            displayName = displayName.trim().ifEmpty { uri },
            lastOpened = now(),
            readPersisted = readPersisted,
        )
        dao.upsert(row)
        row.toModel()
    }

    /** Takes [uri] off the recent list. Nothing else is touched. */
    suspend fun forget(uri: String) {
        withContext(dispatchers.io) { dao.delete(uri) }
    }

    private fun ExternalPdfEntity.toModel(): ExternalPdf = ExternalPdf(
        uri = uri,
        displayName = displayName,
        lastOpened = lastOpened,
        readPersisted = readPersisted,
    )

    companion object {
        /** How many PDFs the recent list keeps on show. */
        const val RECENT_LIMIT: Int = 10
    }
}
