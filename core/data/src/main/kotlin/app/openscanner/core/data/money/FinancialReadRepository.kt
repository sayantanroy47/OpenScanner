// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.money

import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.FinancialReadDao
import app.openscanner.core.database.FinancialReadEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FinancialRead
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * What was read from each document's financial paper (M2 6.2-01, FR-AI-008, FR-AI-009).
 *
 * One row per document, holding the whole read as JSON. A row that will not decode is treated as no read, and is replaced the next
 * time the document is read: nothing is shown on the strength of text the app cannot parse back.
 */
class FinancialReadRepository(
    private val reads: FinancialReadDao,
    private val dispatchers: AppDispatchers,
    /** The wall clock; a test passes a fixed one. */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    fun observe(documentId: DocumentId): Flow<FinancialRead?> =
        reads.observeRead(documentId.value).map { row -> row?.let { decode(it) } }

    suspend fun read(documentId: DocumentId): FinancialRead? = withContext(dispatchers.io) {
        reads.read(documentId.value)?.let { decode(it) }
    }

    /** Keeps [read] for the document, replacing any earlier read of it. */
    suspend fun save(documentId: DocumentId, read: FinancialRead): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            reads.upsert(
                FinancialReadEntity(
                    documentId = documentId.value,
                    source = read.source.name,
                    json = JSON.encodeToString(FinancialRead.serializer(), read),
                    updatedAt = now(),
                ),
            )
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_financial_save", it)) })
    }

    suspend fun clear(documentId: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { reads.delete(documentId.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_financial_clear", it)) })
    }

    private fun decode(row: FinancialReadEntity): FinancialRead? =
        catchingUnlessCancelled { JSON.decodeFromString(FinancialRead.serializer(), row.json) }.getOrNull()

    private companion object {
        /** Unknown keys are ignored, so a read written by a later build still opens here. */
        val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
