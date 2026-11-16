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
    /**
     * The index's own words whose length is between the two bounds, for the did-you-mean line (A9-D05). Null when the build does not
     * read the index's vocabulary, and then a search that finds nothing offers no suggestion.
     */
    private val wordsBetween: (suspend (minLength: Int, maxLength: Int) -> List<String>)? = null,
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
                if (FtsQuery.isShort(trimmed)) {
                    // The scan matches its text literally, one word at a time, so each word is given as it is read: "Mr." is "Mr".
                    scanPass(FtsQuery.termsOf(trimmed), limit, scope)
                } else {
                    wordPass(trimmed, limit, scope) +
                        substringPass(trimmed, limit, scope)
                }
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

    /**
     * The one- and two-character query. One word is a literal scan. Several words (all of them short: "Jo Li") are read as a word
     * search reads them: a page must hold every word, in any order, so "Li, Jo" is found by "Jo Li". Each word is scanned on its
     * own, up to [SHORT_SCAN_TERM_CAP] pages, and the pages that hold them all are kept in the order the first word found them.
     */
    private suspend fun scanPass(terms: List<String>, limit: Int, scope: List<String>?): List<SearchHit> {
        val filtered = scope != null
        val docIds = scope.orEmpty()
        if (terms.size == 1) {
            return dao.scanShort(terms.single(), SHORT_SCAN_PAGES, limit, filtered, docIds)
                .map { it.toHit(terms, SearchSource.SCAN) }
        }
        val rowsByTerm = terms.map { term ->
            dao.scanShort(term, SHORT_SCAN_PAGES, maxOf(limit, SHORT_SCAN_TERM_CAP), filtered, docIds)
        }
        val holdingEveryTerm = rowsByTerm.drop(1).map { rows -> rows.mapTo(HashSet()) { it.pageId } }
        return rowsByTerm.first()
            .filter { row -> holdingEveryTerm.all { row.pageId in it } }
            .map { it.toHit(terms, SearchSource.SCAN) }
    }

    /**
     * What the person probably meant when a search found nothing: the same question with each misspelled word replaced by the
     * closest word the index knows (A9-D05). Null when the build reads no vocabulary, when nothing is misspelled, or when the
     * index cannot be read; a suggestion is never worth a failed search.
     */
    suspend fun spellingSuggestion(query: String): String? = withContext(dispatchers.io) {
        val words = wordsBetween ?: return@withContext null
        val trimmed = query.trim()
        if (!FtsQuery.isSearchable(trimmed)) return@withContext null
        try {
            SpellingSuggester.suggest(trimmed, words)?.takeIf { !it.equals(trimmed, ignoreCase = true) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            null
        }
    }

    /** The word index's snippet comes back with its match marked by control characters; [markedSnippet] reads them as offsets. */
    private fun SearchHitRow.toHit(source: SearchSource): SearchHit {
        val read = markedSnippet(snippet)
        return SearchHit(
            pageId = pageId,
            documentId = documentId,
            title = title,
            snippet = read.text,
            highlights = read.highlights,
            rank = score,
            matchedInTitle = titleMatched,
            source = source,
            updatedAt = updatedAt,
        )
    }

    /** The scan and the substring search return an excerpt; the match is found in it here, so every row renders one way. */
    private fun ScanHitRow.toHit(query: String, source: SearchSource): SearchHit = toHit(listOf(query), source)

    /** A scan row for a query of one or more words: each word's first place in the excerpt is marked. */
    private fun ScanHitRow.toHit(queries: List<String>, source: SearchSource): SearchHit {
        val read = plainSnippet(excerpt, queries)
        return SearchHit(
            pageId = pageId,
            documentId = documentId,
            title = title,
            snippet = read.text,
            highlights = read.highlights,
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

        /** How many pages one word of a short multi-word query may match before the pages that hold every word are worked out. */
        const val SHORT_SCAN_TERM_CAP = 1000
    }
}

/** One search result, ready for a list row. */
data class SearchHit(
    val pageId: String,
    val documentId: String,
    val title: String,
    /** The text around the match, as plain text: nothing in it is markup, so a page's own brackets stay as they are. */
    val snippet: String,
    /** Where the match is in [snippet], as character ranges (first to last, inclusive). Empty when the snippet shows no match. */
    val highlights: List<IntRange> = emptyList(),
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

/** A snippet as plain text, and where its matches are in that text (see [SearchHit.highlights]). */
internal class Snippet(val text: String, val highlights: List<IntRange>)

/** The marks the word index puts round a match: the control characters `char(1)` and `char(2)` in `SearchDao`. */
private const val MATCH_START = '\u0001'
private const val MATCH_END = '\u0002'

private val WHITESPACE = Regex("\\s+")

/**
 * Reads a word-index snippet: strips the match marks, collapses runs of whitespace to one space (the scanner's line breaks
 * are not the reader's), and turns each marked run into a range of the plain text. Page text does not carry the marks in
 * practice, so a stray one would at worst mark a word.
 */
internal fun markedSnippet(marked: String): Snippet {
    val text = StringBuilder(marked.length)
    val highlights = ArrayList<IntRange>()
    var start = -1
    for (character in marked) {
        when {
            character == MATCH_START -> {
                start = text.length
            }

            character == MATCH_END -> {
                if (start in 0 until text.length) highlights += start until text.length
                start = -1
            }

            character.isWhitespace() -> {
                if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
            }

            else -> {
                text.append(character)
            }
        }
    }
    if (text.isNotEmpty() && text.last() == ' ') text.setLength(text.length - 1)
    return Snippet(text.toString(), highlights.filter { it.last < text.length })
}

/**
 * An excerpt from the scan or the substring search, as plain text, with the first place [query] is found in it. The
 * whitespace is collapsed before the search, so the range is in the text the row shows.
 */
internal fun plainSnippet(excerpt: String, query: String): Snippet = plainSnippet(excerpt, listOf(query))

/**
 * As [plainSnippet] for one query, with each of [queries] marked at its first place in the excerpt, in the order the text has
 * them. A query whose words are not all in the excerpt marks the ones that are.
 */
internal fun plainSnippet(excerpt: String, queries: List<String>): Snippet {
    val text = excerpt.replace(WHITESPACE, " ").trim()
    val ranges = queries
        .filter { it.isNotEmpty() }
        .mapNotNull { query ->
            val at = text.indexOf(query, ignoreCase = true)
            if (at < 0) null else at until at + query.length
        }
        .sortedBy { it.first }
    return Snippet(text, ranges)
}
