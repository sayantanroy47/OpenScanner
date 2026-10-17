// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.SavedSearchEntity
import app.openscanner.core.database.SemanticDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.Clock

/** A saved search (FR-LIB-010). Its documents are not stored: they are the query's result, found again each time. */
data class SmartFolder(
    val id: String,
    val name: String,
    val query: String,
    val createdAt: Long,
)

/**
 * The smart folders: searches the person saved under a name (FR-LIB-010, M6 6.4).
 *
 * A folder holds its query, never its documents. Opening one runs the query against the library as it is now, so a folder
 * that was saved for "receipts over 50" lists the receipt scanned this morning without anyone filing it. [observe] lists the
 * folders as they change; a screen that also observes the live library re-runs each folder when the library changes, which
 * is what makes a folder live.
 */
class SmartFolders(
    private val dao: SemanticDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /** Every folder, oldest first, so a new one appears at the end of the list. */
    fun observe(): Flow<List<SmartFolder>> = dao.observeSavedSearches().map { rows -> rows.map { it.toFolder() } }

    /**
     * Saves a folder.
     *
     * @return a failure when the name is blank or longer than [MAX_NAME], or the query is blank. A folder with no name cannot
     *   be told apart from the others, and a blank query would match everything.
     */
    suspend fun save(name: String, query: String): OsResult<SmartFolder> = withContext(dispatchers.io) {
        val cleanName = name.trim()
        val cleanQuery = query.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_NAME || cleanQuery.isEmpty()) {
            return@withContext OsResult.failure(OsError.Failed(ERROR_INVALID))
        }
        val stamp = now()
        val entity = SavedSearchEntity(
            id = newId(),
            name = cleanName,
            queryText = cleanQuery,
            createdAt = stamp,
            updatedAt = stamp,
        )
        OsResult.catching {
            dao.saveSearch(entity)
            entity.toFolder()
        }
    }

    /** Gives a folder a new name. The query stays as it was saved. */
    suspend fun rename(id: String, name: String): OsResult<Unit> = withContext(dispatchers.io) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_NAME) {
            return@withContext OsResult.failure(OsError.Failed(ERROR_INVALID))
        }
        OsResult.catching { dao.renameSavedSearch(id, cleanName, now()) }
    }

    /** Removes a folder. The documents it found are untouched: a folder is only the query. */
    suspend fun delete(id: String): OsResult<Unit> = withContext(dispatchers.io) {
        OsResult.catching { dao.deleteSavedSearch(id) }
    }

    private fun SavedSearchEntity.toFolder() = SmartFolder(id = id, name = name, query = queryText, createdAt = createdAt)

    companion object {
        /** The longest name a folder can have, so the list row never needs more than one line of it. */
        const val MAX_NAME: Int = 60

        /** The error key a rejected name or query is reported with. */
        const val ERROR_INVALID: String = "error_smart_folder_invalid"
    }
}
