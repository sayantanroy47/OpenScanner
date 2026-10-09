// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

/** What the library holds (M1 1.25-02): documents by state, pages, and how many pages the search index has text for. */
data class LibraryCounts(
    val documents: Int,
    val drafts: Int,
    val trashed: Int,
    val pages: Int,
    val pagesIndexed: Int,
)
