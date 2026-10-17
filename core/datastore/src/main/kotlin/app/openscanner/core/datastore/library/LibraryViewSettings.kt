// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.library

import kotlinx.serialization.Serializable

/**
 * How the library is shown (FR-LIB-003): a grid of stacks or a list, and the order.
 *
 * Values are the names the model publishes (`grid` or `list`, a sort key's name), so this schema has no dependency on the feature
 * module that reads it, and an unknown value from a newer build falls back to the default rather than failing.
 */
@Serializable
data class LibraryViewSettings(
    /** `grid` or `list`. */
    val layout: String = LAYOUT_GRID,
    /** `NAME`, `CREATED`, `MODIFIED`, `SIZE` or `PAGES`. */
    val sortKey: String = "MODIFIED",
    val descending: Boolean = true,
) {
    companion object {
        const val LAYOUT_GRID: String = "grid"
        const val LAYOUT_LIST: String = "list"

        val Default = LibraryViewSettings()
    }
}
