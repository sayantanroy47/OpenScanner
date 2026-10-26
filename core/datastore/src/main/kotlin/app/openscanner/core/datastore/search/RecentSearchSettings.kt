// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.search

import kotlinx.serialization.Serializable

/**
 * Find's recent searches, newest first (Milestone R, R.4): the questions the person opened a result for. Kept on this phone
 * only, and emptied by the row's Remove.
 */
@Serializable
data class RecentSearchSettings(
    val queries: List<String> = emptyList(),
) {
    companion object {
        /** The settings store the recent searches are kept in. */
        const val STORE = "recent_searches"

        val Default = RecentSearchSettings()
    }
}
