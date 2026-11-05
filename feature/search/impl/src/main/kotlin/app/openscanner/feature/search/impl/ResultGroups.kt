// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.domain.search.SearchHit

/** One document's pages in a result list, best first, under the document's title (A9b-D04). */
internal data class DocumentResults(
    val documentId: String,
    val title: String,
    val hits: List<SearchHit>,
)

/** How many pages of a document its group shows before "N more pages" (A9b-D04). */
internal const val PAGES_SHOWN_PER_DOCUMENT: Int = 3

/**
 * The hits of a result list, one group per document (A9b-D04). Groups come in the order their documents first appear, which is the
 * order of their best pages; the pages of a group keep the order they had. A document is in one group however many of its pages match,
 * so a long document is one place in the list and not a page of rows.
 */
internal fun groupByDocument(hits: List<SearchHit>): List<DocumentResults> {
    val byDocument = LinkedHashMap<String, MutableList<SearchHit>>()
    hits.forEach { hit -> byDocument.getOrPut(hit.documentId) { mutableListOf() } += hit }
    return byDocument.map { (documentId, pages) -> DocumentResults(documentId, pages.first().title, pages) }
}
