// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.note

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.LinkDao
import app.openscanner.core.database.LinkedDocumentEntity
import app.openscanner.core.database.LinkedDocumentRow
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

/** A document another one is linked to, with what the links list shows about it (FR-LIB-014). */
data class LinkedDocument(
    val id: DocumentId,
    val title: String,
    val pageCount: Int,
    val updatedAt: Instant,
)

/**
 * Linked documents (FR-LIB-014): two documents that belong together, such as a contract and its schedule.
 *
 * A link is written in both directions, in one call, so each document lists the other with one query. Both documents must be live
 * (not in the trash) to be linked, and a document cannot be linked to itself.
 */
class LinkRepository(
    private val links: LinkDao,
    private val documents: DocumentDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The live documents [document] is linked to, by title. */
    fun observeLinked(document: DocumentId): Flow<List<LinkedDocument>> =
        links.observeLinked(document.value).map { rows -> rows.map(LinkedDocumentRow::toDomain) }

    /** Links two live documents, both ways. Linking a pair that is already linked changes nothing. */
    suspend fun link(first: DocumentId, second: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        if (first == second) return@withContext OsResult.failure(OsError.Failed("error_link_self"))
        val left = documents.byId(first.value)
        val right = documents.byId(second.value)
        if (left == null || right == null || left.trashedAt != null || right.trashedAt != null) {
            return@withContext OsResult.failure(OsError.NotFound)
        }
        catchingUnlessCancelled {
            val stamp = now()
            links.link(
                listOf(
                    LinkedDocumentEntity(documentId = first.value, linkedId = second.value, createdAt = stamp),
                    LinkedDocumentEntity(documentId = second.value, linkedId = first.value, createdAt = stamp),
                ),
            )
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_link_save", it)) })
    }

    /** Removes the link between two documents, in both directions. */
    suspend fun unlink(first: DocumentId, second: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            links.unlinkBoth(first.value, second.value)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_link_remove", it)) })
    }
}

private fun LinkedDocumentRow.toDomain(): LinkedDocument = LinkedDocument(
    id = DocumentId(id),
    title = title,
    pageCount = pageCount,
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)
