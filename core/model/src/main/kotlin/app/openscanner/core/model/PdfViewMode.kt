// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.Serializable

/**
 * How the viewer lays out a PDF document's pages (M3 3.1, FR-VWR-002). Remembered per document.
 *
 * - [CONTINUOUS]: pages run down the screen, one after another.
 * - [SINGLE_PAGE]: one page fills the screen; a sideways swipe turns to the next.
 * - [SPREAD]: two pages side by side, as in a book, with the first page alone on the right.
 */
@Serializable
enum class PdfViewMode {
    CONTINUOUS,
    SINGLE_PAGE,
    SPREAD,
    ;

    companion object {
        /** The mode a document has until it is changed, and the mode an unknown stored name reads as. */
        val DEFAULT: PdfViewMode = CONTINUOUS

        fun fromName(name: String): PdfViewMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
