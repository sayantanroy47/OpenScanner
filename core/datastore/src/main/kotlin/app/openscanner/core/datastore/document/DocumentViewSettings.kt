// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.document

import kotlinx.serialization.Serializable

/**
 * How the document screen shows its pages (Milestone R D9): one large page with a filmstrip, or the grid of all pages. The
 * choice is kept per install, not in the database.
 *
 * The value is a name, so an unknown value from a newer build falls back to the default rather than failing.
 */
@Serializable
data class DocumentViewSettings(
    /** `pages` (one large page and the filmstrip) or `grid`. */
    val layout: String = LAYOUT_PAGES,
) {
    companion object {
        const val LAYOUT_PAGES: String = "pages"
        const val LAYOUT_GRID: String = "grid"

        val Default = DocumentViewSettings()
    }
}
