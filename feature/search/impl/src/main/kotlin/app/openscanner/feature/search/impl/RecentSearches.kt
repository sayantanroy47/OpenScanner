// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.search.RecentSearchSettings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The questions the person has opened a result for, newest first: the Recent searches row on Find (Milestone R, N2).
 *
 * Kept on this phone in a settings store, so the row survives a restart; the row's Remove empties it. A search is recorded when
 * the person opens one of its results, so a half-typed word never becomes a recent search. Writes go through one lock in order,
 * so the stored list is always the last one shown.
 */
@SingleIn(AppScope::class)
@Inject
class RecentSearches(settings: SettingsStoreFactory) {
    private val store = settings.create(RecentSearchSettings.STORE, RecentSearchSettings.serializer(), RecentSearchSettings.Default)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val recent = MutableStateFlow<List<String>>(emptyList())

    /**
     * Set by [forgetAll]. A stored read that was already under way when the row was cleared must not put the cleared searches back.
     */
    @Volatile
    private var forgotten = false

    init {
        // The stored searches come first; anything recorded before they were read is kept in front of them. `get` answers the default
        // when the store cannot be read, so this never fails.
        writes.launch {
            val stored = store.get().queries
            lock.withLock {
                if (!forgotten) recent.update { mergeStored(it, stored) }
            }
        }
    }

    /** The recent searches, newest first, at most [LIMIT] of them. */
    val queries: StateFlow<List<String>> = recent.asStateFlow()

    /** Records [query] as the newest search. Blank text is ignored. */
    fun remember(query: String) {
        recent.update { withQuery(it, query) }
        persist()
    }

    /** Removes every recent search: the row's Remove. */
    fun forgetAll() {
        forgotten = true
        recent.value = emptyList()
        persist()
    }

    private fun persist() {
        // `set` does not catch a failed write (a full phone, an unwritable file), and this scope has no handler, so a failure here would
        // end the app. The row stays as it is on screen; the next search that is recorded tries the write again.
        writes.launch { lock.withLock { runCatching { store.set(RecentSearchSettings(recent.value)) } } }
    }

    companion object {
        /** How many recent searches the row keeps. */
        const val LIMIT: Int = 6

        /**
         * [list] with [query] moved to the front (its earlier copy, whatever its case, is dropped), trimmed, and kept to [LIMIT]. A blank
         * query leaves [list] as it is. Pure, so the rule is tested without a store.
         */
        fun withQuery(list: List<String>, query: String): List<String> {
            val text = query.trim()
            if (text.isEmpty()) return list
            val rest = list.filterNot { it.equals(text, ignoreCase = true) }
            return (listOf(text) + rest).take(LIMIT)
        }

        /**
         * [recent] followed by the [stored] searches it does not already hold (whatever the case), kept to [LIMIT]: what was recorded
         * before the store was read stays in front. Pure, so the rule is tested without a store.
         */
        fun mergeStored(recent: List<String>, stored: List<String>): List<String> =
            (recent + stored).distinctBy { it.lowercase() }.take(LIMIT)
    }
}
