// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/**
 * The tools the person used most recently, newest first (FR-LIB-009's "Recent" row).
 *
 * An interface so the hub's ViewModel can be tested with a list it controls; the production one keeps the list in the
 * tools settings file.
 */
interface RecentTools {
    /** The recent tool ids, newest first, as they change. */
    fun observe(): Flow<List<String>>

    /** Puts [toolId] at the front of the list. */
    suspend fun record(toolId: String)
}

/** The production [RecentTools]: a typed settings file of its own, which the other features do not read. */
class SettingsRecentTools(private val store: TypedSettingsStore<ToolUsage>) : RecentTools {
    override fun observe(): Flow<List<String>> = store.flow.map { it.recent }

    override suspend fun record(toolId: String) {
        store.set(store.get().recorded(toolId))
    }
}

/** The documents a document tool can work on, newest first. */
interface ToolDocuments {
    /** Every document that is in the library (not in the trash, not a draft). */
    suspend fun live(): List<Document>

    /** The document [id], or null when it is gone. A tool chosen for a document reads its kind from here (PDF or scan). */
    suspend fun document(id: String): Document? = live().firstOrNull { it.id.value == id }
}

/** The production [ToolDocuments], read from the library's own repository. */
class RepositoryToolDocuments(private val repository: DocumentRepository) : ToolDocuments {
    override suspend fun live(): List<Document> = repository.observeLive().first()

    override suspend fun document(id: String): Document? = repository.document(DocumentId(id))
}

/**
 * What the Tools hub remembers between launches: the tools opened recently, newest first.
 *
 * Only ids are stored, never titles, so a renamed tool keeps its place and a removed one simply drops out.
 */
@Serializable
data class ToolUsage(val recent: List<String> = emptyList()) {
    /** The usage with [toolId] moved to the front and the list kept to [MAX_RECENT]. */
    fun recorded(toolId: String): ToolUsage =
        copy(recent = (listOf(toolId) + recent.filterNot { it == toolId }).take(MAX_RECENT))

    companion object {
        /** How many recent tools the hub keeps. Five fits one row on a phone without scrolling. */
        const val MAX_RECENT = 5
    }
}
