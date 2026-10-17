// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.PdfViewStateDao
import app.openscanner.core.database.PdfViewStateEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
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
    fun observeViewMode(id: DocumentId): Flow<PdfViewMode> =
        dao.observe(id.value).map { row -> row?.let { PdfViewMode.fromName(it.viewMode) } ?: PdfViewMode.DEFAULT }

    suspend fun viewMode(id: DocumentId): PdfViewMode = withContext(dispatchers.io) {
        dao.get(id.value)?.let { PdfViewMode.fromName(it.viewMode) } ?: PdfViewMode.DEFAULT
    }

    suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) {
        withContext(dispatchers.io) {
            dao.upsert(PdfViewStateEntity(documentId = id.value, viewMode = mode.name, updatedAt = now()))
        }
    }
}
