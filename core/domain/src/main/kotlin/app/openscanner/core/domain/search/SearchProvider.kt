// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.IndexedPageRow
import app.openscanner.core.database.MatchInfo
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.WordHitRow
import kotlinx.coroutines.withContext

/**
 * Searching the library (FR-SRCH-001, ARD 11).
 *
 * Two passes, because the plan asks for two kinds of query and one index cannot answer both:
 *
 * - **the word pass** asks FTS for rows matching the query's terms. It is an index lookup, it is ranked,
 *   and it is what "find the document about invoices" needs.
 * - **the substring pass** looks for the query as a literal run of characters. It is what "find the page
 *   with 1234 in it" needs, and a word index cannot do it: the tokenizer splits "12345678" into one
 *   token, so "1234" matches nothing.
 *
 * **Why the substring pass is bounded.** The plan's answer is an FTS5 trigram index, which makes
 * `LIKE '%1234%'` an index lookup. Room's build-time query verifier cannot see that tokenizer, so the
 * index is FTS4 (see `OcrFtsEntity`) and the substring pass is instead a scan over the most recent
 * [SUBSTRING_SCAN_LIMIT] indexed pages. That bound is stated rather than hidden: a library larger than
 * the bound gets fast, recent substring results and complete word results, and the diagnostics screen
 * reports which pass each hit came from. The alternative - scanning every page's text on every
 * keystroke - would be slower and would make the search's cost grow with the library, which is exactly
 * what ARD 11 says must not happen.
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
    suspend fun search(query: String, limit: Int = DEFAULT_LIMIT): OsResult<List<SearchHit>> =
        withContext(dispatchers.io) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext OsResult.success(emptyList())

            // A failure to query is reported rather than swallowed. The first version of this caught the
            // DAO's exception and returned an empty list, which made a broken index indistinguishable
            // from a search with no matches - and the screen would have told the user "nothing found"
            // about a search that never ran.
            val wordHits = runCatching { wordPass(trimmed, limit) }.getOrElse { throwable ->
                return@withContext OsResult.failure(
                    app.openscanner.core.common.OsError.Failed("error_search_failed", throwable),
                )
            }
            // The substring pass is the *extra* pass, so its failure costs the results it would have
            // found and nothing else: a page the word index already matched is still a correct answer to
            // the query, and failing the whole search for a fallback would be the wrong trade.
            val substringHits = runCatching { substringPass(trimmed, limit) }.getOrElse { emptyList() }

            // A page found by both passes is one result, and the word pass's version wins because it
            // carries a rank and a highlighted snippet.
            val byPage = LinkedHashMap<String, SearchHit>()
            wordHits.forEach { hit -> byPage[hit.pageId] = hit }
            substringHits.forEach { hit -> byPage.putIfAbsent(hit.pageId, hit) }

            val ordered = byPage.values
                .sortedWith(compareBy({ it.rank }, { -it.recencyOrder }))
                .take(limit)
            OsResult.success(ordered)
        }

    /**
     * The ranked pass.
     *
     * The query is turned into FTS syntax by [FtsQuery], which is where the escaping lives: a user's
     * punctuation is data, and a raw `"` or `*` pasted into a MATCH expression is a syntax error at
     * best and a different query at worst.
     */
    private suspend fun wordPass(query: String, limit: Int): List<SearchHit> {
        val match = FtsQuery.of(query) ?: return emptyList()
        val rows: List<WordHitRow> = dao.searchWords(match, limit)
        return rows.mapIndexed { index, row ->
            val columns = MatchInfo.matchedColumns(row.matchInfo)
            SearchHit(
                pageId = row.pageId,
                documentId = row.documentId,
                title = row.title,
                snippet = row.snippet,
                rank = MatchInfo.decode(row.matchInfo),
                matchedInTitle = MatchInfo.COLUMN_TITLE in columns,
                source = SearchSource.WORD,
                recencyOrder = index,
            )
        }
    }

    /**
     * The substring pass.
     *
     * Case-insensitive, and it ignores the tokenizer entirely: the query is compared against the page's
     * text as characters. Results are ordered by recency because a substring match says nothing about
     * relevance - every result matched the same run of characters - and recency is the honest order for
     * "the page with 1234 in it", which is usually the one scanned most recently.
     */
    private suspend fun substringPass(query: String, limit: Int): List<SearchHit> {
        // A one-character query would match almost everything, and a scan that returns the whole library
        // is worse than no answer: it is the same cost with none of the usefulness.
        if (query.length < MIN_SUBSTRING_LENGTH) return emptyList()

        val pages: List<IndexedPageRow> = dao.recentPages(SUBSTRING_SCAN_LIMIT)
        val needle = query.lowercase()
        return pages.mapIndexedNotNull { index, page ->
            val haystack = page.text.lowercase()
            val first = haystack.indexOf(needle)
            if (first < 0) return@mapIndexedNotNull null
            SearchHit(
                pageId = page.pageId,
                documentId = page.documentId,
                title = page.title,
                snippet = snippetAround(page.text, first, needle.length),
                // No rank: every substring result matched equally, so the ordering is recency's.
                rank = SUBSTRING_RANK,
                matchedInTitle = page.title.lowercase().contains(needle),
                source = SearchSource.SUBSTRING,
                recencyOrder = index,
            )
        }.take(limit)
    }

    /**
     * A window of text around a match, with the match bracketed.
     *
     * Hand-built rather than FTS's `snippet()`, because this pass never reached FTS. The brackets are
     * the same characters the FTS snippet uses, so the result row renders one way whichever pass found
     * it - a list where some hits are highlighted and others are not looks broken.
     */
    private fun snippetAround(text: String, index: Int, length: Int): String {
        val start = (index - SNIPPET_LEAD).coerceAtLeast(0)
        val end = (index + length + SNIPPET_TRAIL).coerceAtMost(text.length)
        val before = text.substring(start, index)
        val match = text.substring(index, (index + length).coerceAtMost(text.length))
        val after = text.substring((index + length).coerceAtMost(text.length), end)
        val prefix = if (start > 0) ELLIPSIS else ""
        val suffix = if (end < text.length) ELLIPSIS else ""
        return "$prefix$before[$match]$after$suffix".replace(Regex("\\s+"), " ").trim()
    }

    /** How many pages are indexed; the empty state and the diagnostics screen both show it. */
    suspend fun indexedPageCount(): Int = withContext(dispatchers.io) {
        runCatching { dao.indexedPageCount() }.getOrDefault(0)
    }

    /** How many documents have at least one indexed page. */
    suspend fun indexedDocumentCount(): Int = withContext(dispatchers.io) {
        runCatching { dao.indexedDocumentCount() }.getOrDefault(0)
    }

    companion object {
        const val DEFAULT_LIMIT = 50

        /**
         * How many recent pages the substring pass reads.
         *
         * 2000 pages is a large library and a few megabytes of text, which is a scan measured in
         * milliseconds. It is a bound rather than a constant to hide behind: `SearchSource` records
         * which pass found each hit, so the limit is visible to the diagnostics screen rather than
         * being a silent truncation.
         */
        const val SUBSTRING_SCAN_LIMIT = 2000

        /** Below this length a substring query matches too much to be worth scanning for. */
        const val MIN_SUBSTRING_LENGTH = 2

        /** A substring hit ranks below every word hit, because it has no relevance to report. */
        const val SUBSTRING_RANK = 1_000.0

        private const val SNIPPET_LEAD = 32
        private const val SNIPPET_TRAIL = 48
        private const val ELLIPSIS = "…"
    }
}

/** One search result, ready for a list row. */
class SearchHit(
    val pageId: String,
    val documentId: String,
    val title: String,
    /** The matched text with the match bracketed. */
    val snippet: String,
    /** Lower is better. A word hit's rank is its measured relevance; a substring hit's is a constant. */
    val rank: Double,
    /** True when the query matched the document's title, which the row badges. */
    val matchedInTitle: Boolean,
    val source: SearchSource,
    /** Where the hit sat in its pass's own order, used to break rank ties by recency. */
    val recencyOrder: Int = 0,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SearchHit) return false
        return pageId == other.pageId &&
            documentId == other.documentId &&
            title == other.title &&
            snippet == other.snippet &&
            rank == other.rank &&
            matchedInTitle == other.matchedInTitle &&
            source == other.source
    }

    override fun hashCode(): Int {
        var result = pageId.hashCode()
        result = 31 * result + documentId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + snippet.hashCode()
        result = 31 * result + rank.hashCode()
        result = 31 * result + matchedInTitle.hashCode()
        result = 31 * result + source.hashCode()
        return result
    }

    /** The result as one line of plain text, for a copy action and for a test. */
    fun asLine(): String = buildString {
        if (matchedInTitle) append("★ ")
        append(title).append(" — ").append(snippet)
    }
}

/** Which pass found a hit (ARD 11's diagnostics). */
enum class SearchSource {
    /** The FTS word index: an index lookup, ranked. */
    WORD,

    /** The bounded substring scan: recency-ordered, and only the most recent pages are covered. */
    SUBSTRING,
}
