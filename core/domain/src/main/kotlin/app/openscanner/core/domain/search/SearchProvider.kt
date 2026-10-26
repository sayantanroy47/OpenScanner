// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * Searching the library (FR-SRCH-001, ARD 11, M1 1.10-04).
 *
 * Three ways to find a page, because one index cannot answer every question a person asks of a pile of scans:
 *
 * - **words** ([SearchSource.WORD]): the FTS5 word index, ranked by `bm25` with the title weighted above the body,
 *   stemmed and accent-folded. "Find the document about invoices." An index lookup.
 * - **substrings** ([SearchSource.TRIGRAM]): the trigram index. "Find the page with 1234 on it", or a run of Japanese
 *   that no word boundary separates. Also an index lookup, over the whole library - no page is left out for being old.
 * - **short queries** ([SearchSource.SCAN]): one or two characters, which a trigram cannot hold. A single CJK character
 *   is a real query; it is answered by a scan of the most recent [SHORT_SCAN_PAGES] pages, and that bound is the one
 *   place in search where recency limits completeness. Its cost is measured on a 10,000-page library.
 *
 * A page found by more than one way is one result, and the word pass's version wins because it has a rank and a snippet.
 */
class SearchProvider(
    private val dao: SearchDao,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Runs a query.
     *
     * @param query what the user typed.
     * @param limit the maximum number of results.
     */
    suspend fun search(
        query: String,
        limit: Int = DEFAULT_LIMIT,
        within: List<DocumentId>? = null,
    ): OsResult<List<SearchHit>> =
        withContext(dispatchers.io) {
            val trimmed = query.trim()
            if (trimmed.isEmpty() || !FtsQuery.isSearchable(trimmed)) {
                return@withContext OsResult.success(emptyList())
            }
            // A search narrowed to nothing (no document carries the tag, or the folder is empty) has nothing to find, and says so
            // without asking the index.
            if (within != null && within.isEmpty()) return@withContext OsResult.success(emptyList())
            val scope = within?.map { it.value }

            // A failure to query is reported, not swallowed: a broken index must not look like a search with no
            // matches, and "nothing found" about a search that never ran is the worst thing this screen could say.
            // A search superseded while it runs (the person typed on) is cancelled. A cancellation is not a failure, so it is
            // rethrown: the search stops instead of reporting an error for a query nobody is waiting for.
            val hits = try {
                if (FtsQuery.isShort(trimmed))
                    scanPass(trimmed, limit, scope)
                else
                    wordPass(trimmed, limit, scope) +
                        substringPass(trimmed, limit, scope)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                return@withContext OsResult.failure(OsError.Failed("error_search_failed", failure))
            }

            val byPage = LinkedHashMap<String, SearchHit>()
            hits.forEach { hit -> byPage.putIfAbsent(hit.pageId, hit) }
            val ordered = byPage.values
                .sortedWith(compareBy<SearchHit>({ it.source.ordinal }, { it.rank }).thenByDescending { it.updatedAt })
                .take(limit)
            OsResult.success(ordered)
        }

    /** [scope] is the document ids a narrowed search is limited to, or null for the whole library (FR-LIB-007). */
    private suspend fun wordPass(query: String, limit: Int, scope: List<String>?): List<SearchHit> {
        val match = FtsQuery.of(query) ?: return emptyList()
        return dao.searchWords(match, limit, filtered = scope != null, docIds = scope.orEmpty())
            .map { it.toHit(SearchSource.WORD) }
    }

    private suspend fun substringPass(query: String, limit: Int, scope: List<String>?): List<SearchHit> {
        val match = FtsQuery.substringOf(query) ?: return emptyList()
        val needle = FtsQuery.substringTerms(query).first()
        return dao.searchSubstring(match, needle, limit, filtered = scope != null, docIds = scope.orEmpty())
            .map { it.toHit(needle, SearchSource.TRIGRAM) }
    }

    private suspend fun scanPass(query: String, limit: Int, scope: List<String>?): List<SearchHit> =
        dao.scanShort(query, SHORT_SCAN_PAGES, limit, filtered = scope != null, docIds = scope.orEmpty())
            .map { it.toHit(query, SearchSource.SCAN) }

    private fun SearchHitRow.toHit(source: SearchSource) = SearchHit(
        pageId = pageId,
        documentId = documentId,
        title = title,
        snippet = snippet,
        rank = score,
        matchedInTitle = titleMatched,
        source = source,
        updatedAt = updatedAt,
    )

    /** The scan and the substring search return an excerpt; the match in it is bracketed here so every row renders one way. */
    private fun ScanHitRow.toHit(query: String, source: SearchSource): SearchHit {
        val at = excerpt.indexOf(query, ignoreCase = true)
        val snippet = if (at < 0) {
            excerpt
        } else {
            excerpt.substring(0, at) + "[" + excerpt.substring(at, at + query.length) + "]" +
                excerpt.substring(at + query.length)
        }
        return SearchHit(
            pageId = pageId,
            documentId = documentId,
            title = title,
            snippet = snippet.replace(Regex("\\s+"), " ").trim(),
            rank = 0.0,
            matchedInTitle = titleMatched,
            source = source,
            updatedAt = updatedAt,
        )
    }

    /** How many pages are indexed; the empty state and the diagnostics screen both show it. */
    suspend fun indexedPageCount(): Int = withContext(dispatchers.io) {
        try {
            dao.indexedPageCount()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            0
        }
    }

    /** How many documents have at least one indexed page. */
    suspend fun indexedDocumentCount(): Int = withContext(dispatchers.io) {
        try {
            dao.indexedDocumentCount()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            0
        }
    }

    companion object {
        const val DEFAULT_LIMIT = 50

        /** How many of the most recently indexed pages a one- or two-character query reads. */
        const val SHORT_SCAN_PAGES = 5000
    }
}

/** One search result, ready for a list row. */
data class SearchHit(
    val pageId: String,
    val documentId: String,
    val title: String,
    /** The matched text with the match bracketed. */
    val snippet: String,
    /** Lower is better. A word hit's is its `bm25`; the other passes have no relevance to report and use zero. */
    val rank: Double,
    /** True when the query matched the document's title, which the row badges. */
    val matchedInTitle: Boolean,
    val source: SearchSource,
    /** When the page was indexed, which breaks ties between equal ranks: the newer page first. */
    val updatedAt: Long = 0,
) {
    /** The result as one line of plain text, for a copy action and for a test. */
    fun asLine(): String = buildString {
        if (matchedInTitle) append("★ ")
        append(title).append(" — ").append(snippet)
    }
}

/** Which way found a hit (ARD 11's diagnostics). Declared in the order results are listed. */
enum class SearchSource {
    /** The FTS5 word index: ranked. */
    WORD,

    /** The trigram index: the query as a run of characters, anywhere in the library. */
    TRIGRAM,

    /** The bounded scan that serves queries of one or two characters. */
    SCAN,

    /** The embedding index: a passage whose meaning is close to the question, found without sharing its words (M6 6.4). */
    VECTOR,

    /** A document that matched the question's filters alone, with no words to find (M6 6.4). */
    FILTER,
}
