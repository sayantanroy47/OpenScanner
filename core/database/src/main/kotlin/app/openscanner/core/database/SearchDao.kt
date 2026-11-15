// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.SkipQueryVerification
import androidx.room3.Transaction

/**
 * The search index's queries (FR-SRCH-001, M1 1.10-03).
 *
 * Writes go to `page_text`, a table Room owns; the two FTS5 indexes follow by trigger (see [SearchSchema]). Reads go to
 * the indexes, joined to `page_text` for the page and document ids - never to the documents table, because a search must
 * not get slower in ways that have nothing to do with the query. The title is carried in the rows so the result list is
 * drawn from the index and the documents are read afterwards, for the few results shown.
 *
 * The queries that name an FTS5 table carry `@SkipQueryVerification`: Room checks a query against a SQLite it compiles at
 * build time, and that one does not know the tokenizers. The device suite (`SearchDaoDeviceTest`) runs every one of them
 * against the SQLite the app ships, which is the check that matters.
 */
@Dao
interface SearchDao {
    /**
     * Adds a page's row; the indexes follow by trigger.
     *
     * A plain `INSERT`: the caller removes the page's old row first ([unindexPage]), which leaves exactly one row per
     * page and keeps `REPLACE` - whose implicit delete does not fire triggers - out of the picture.
     */
    @Query(
        """
        INSERT INTO page_text(pageId, documentId, title, text, updatedAt)
        VALUES (:pageId, :documentId, :title, :text, :updatedAt)
        """,
    )
    suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long)

    /** Gives every indexed page of a document its new title, which is what a rename does. */
    @Query("UPDATE page_text SET title = :title WHERE documentId = :documentId")
    suspend fun retitle(documentId: String, title: String)

    /** Removes a page's row. */
    @Query("DELETE FROM page_text WHERE pageId = :pageId")
    suspend fun unindexPage(pageId: String)

    /**
     * Gives a page exactly one row with [text], whether or not it had one: the old row is removed and the new one added in one
     * transaction. A writer that may meet a row another writer just added (the reindexer beside the pipeline) uses this rather
     * than [addPage], which fails on the unique page id.
     */
    @Transaction
    suspend fun reindexPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) {
        unindexPage(pageId)
        addPage(pageId = pageId, documentId = documentId, text = text, title = title, updatedAt = updatedAt)
    }

    /** Removes a whole document's rows, which is what a delete calls. */
    @Query("DELETE FROM page_text WHERE documentId = :documentId")
    suspend fun unindexDocument(documentId: String)

    /**
     * The word search: ranked, with a snippet.
     *
     * `bm25(page_text_fts, 4.0, 1.0)` weights the title four times the body; lower is better, which is how the rest of
     * the app already reads a rank. `snippet(..., -1, ...)` lets FTS5 pick whichever column matched best, and marks the
     * match with the control characters `char(1)` and `char(2)`, not brackets: page text can hold brackets (`[1]`, `[Draft]`),
     * and a bracket in a title is not a title match. `SearchProvider` reads the marks back as offsets into plain text.
     *
     * **Two stages, on purpose.** The inner query only ranks and cuts to [limit] - it touches nothing but the index. The
     * snippet and the title flag, which are the expensive part, are computed for the few rows that survive, by a lookup of
     * each by rowid. Computing them for every match first made a common word on a large library cost seconds.
     *
     * @param match a query already in FTS5 syntax; [app.openscanner.core.domain.search.FtsQuery] builds it.
     */
    @SkipQueryVerification
    @Query(
        """
        SELECT p.pageId AS pageId, p.documentId AS documentId, p.title AS title,
               (SELECT snippet(page_text_fts, -1, char(1), char(2), '…', 12)
                FROM page_text_fts WHERE page_text_fts MATCH :match AND rowid = top.id) AS snippet,
               top.score AS score,
               (SELECT instr(highlight(page_text_fts, 0, char(1), char(2)), char(1)) > 0
                FROM page_text_fts WHERE page_text_fts MATCH :match AND rowid = top.id) AS titleMatched,
               p.updatedAt AS updatedAt
        FROM (SELECT page_text_fts.rowid AS id, bm25(page_text_fts, 4.0, 1.0) AS score
              FROM page_text_fts JOIN page_text pt ON pt.id = page_text_fts.rowid
              WHERE page_text_fts MATCH :match AND (:filtered = 0 OR pt.documentId IN (:docIds))
              ORDER BY score LIMIT :limit) AS top
        JOIN page_text p ON p.id = top.id
        ORDER BY top.score, p.updatedAt DESC
        """,
    )
    suspend fun searchWords(match: String, limit: Int, filtered: Boolean, docIds: List<String>): List<SearchHitRow>

    /**
     * The substring search, for three or more characters: an index lookup in the trigram table.
     *
     * Newest first - `rowid DESC`, which the index serves without a sort and which is indexing order, so it is recency -
     * because every hit matched equally and the page scanned last is usually the one wanted. [needle] is the run being
     * looked for, used only to cut the excerpt around its first occurrence: trigram tokens are three characters wide, so
     * FTS5's own `snippet()` would bracket one trigram rather than the whole match.
     */
    @Transaction
    suspend fun searchSubstring(
        match: String,
        needle: String,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
    ): List<ScanHitRow> {
        val spellings = caseSpellings(needle)
        return searchSubstringSpelled(match, limit, filtered, docIds, spellings[0], spellings[1], spellings[2], spellings[3])
    }

    /**
     * The query behind [searchSubstring], given four spellings of the needle from [caseSpellings]. The index matches any case; the excerpt
     * and the title flag must agree with it. SQLite's `lower()` folds ASCII only, so `É` and `é` never met through it. The excerpt starts at
     * the earliest spelling that hits (the text is also lower-cased with ASCII folding against [v1]), and at the page's start when none does.
     */
    @SkipQueryVerification
    @Query(
        """
        SELECT p.pageId AS pageId, p.documentId AS documentId, p.title AS title,
               substr(p.text, MAX(COALESCE(NULLIF(MIN(
                   COALESCE(NULLIF(instr(lower(p.text), :v1), 0), 2147483647),
                   COALESCE(NULLIF(instr(p.text, :v1), 0), 2147483647),
                   COALESCE(NULLIF(instr(p.text, :v2), 0), 2147483647),
                   COALESCE(NULLIF(instr(p.text, :v3), 0), 2147483647),
                   COALESCE(NULLIF(instr(p.text, :v4), 0), 2147483647)), 2147483647), 32) - 32, 1), 96) AS excerpt,
               (instr(lower(p.title), :v1) > 0 OR instr(p.title, :v1) > 0 OR instr(p.title, :v2) > 0
                OR instr(p.title, :v3) > 0 OR instr(p.title, :v4) > 0) AS titleMatched,
               p.updatedAt AS updatedAt
        FROM (SELECT page_text_tri.rowid AS id FROM page_text_tri JOIN page_text pt ON pt.id = page_text_tri.rowid
              WHERE page_text_tri MATCH :match AND (:filtered = 0 OR pt.documentId IN (:docIds))
              ORDER BY page_text_tri.rowid DESC LIMIT :limit) AS top
        JOIN page_text p ON p.id = top.id
        ORDER BY top.id DESC
        """,
    )
    suspend fun searchSubstringSpelled(
        match: String,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
        v1: String,
        v2: String,
        v3: String,
        v4: String,
    ): List<ScanHitRow>

    /**
     * One- and two-character queries, which a trigram index cannot answer (it needs three).
     *
     * A scan, and a bounded one: the [scanned] most recently indexed pages. A single CJK character or a two-character
     * word is the only query this serves, and its cost is measured on a 10,000-page library (`SearchDaoDeviceTest`).
     * The excerpt is cut in SQL so the page's whole text is not carried across for a result list.
     */
    @Transaction
    suspend fun scanShort(
        query: String,
        scanned: Int,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
    ): List<ScanHitRow> {
        val spellings = caseSpellings(query)
        return scanShortSpelled(spellings[0], spellings[1], spellings[2], spellings[3], scanned, limit, filtered, docIds)
    }

    /**
     * The query behind [scanShort], given four spellings from [caseSpellings]. A one- or two-character query has every case of each
     * character among them, so a match is any of the spellings in the text or its title. The excerpt starts at the earliest one.
     */
    @Query(
        """
        SELECT pageId, documentId, title,
               substr(text, MAX(COALESCE(NULLIF(MIN(
                   COALESCE(NULLIF(instr(text, :v1), 0), 2147483647),
                   COALESCE(NULLIF(instr(text, :v2), 0), 2147483647),
                   COALESCE(NULLIF(instr(text, :v3), 0), 2147483647),
                   COALESCE(NULLIF(instr(text, :v4), 0), 2147483647)), 2147483647), 32) - 32, 1), 96) AS excerpt,
               (instr(title, :v1) > 0 OR instr(title, :v2) > 0 OR instr(title, :v3) > 0 OR instr(title, :v4) > 0) AS titleMatched,
               updatedAt
        FROM (SELECT * FROM page_text ORDER BY updatedAt DESC LIMIT :scanned)
        WHERE (instr(text, :v1) > 0 OR instr(text, :v2) > 0 OR instr(text, :v3) > 0 OR instr(text, :v4) > 0
               OR instr(title, :v1) > 0 OR instr(title, :v2) > 0 OR instr(title, :v3) > 0 OR instr(title, :v4) > 0)
          AND (:filtered = 0 OR documentId IN (:docIds))
        LIMIT :limit
        """,
    )
    suspend fun scanShortSpelled(
        v1: String,
        v2: String,
        v3: String,
        v4: String,
        scanned: Int,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
    ): List<ScanHitRow>

    /**
     * How many pages have text in the index, which the diagnostics screen and the empty state both use. A page with no text has an
     * empty row (the reindexer writes one so the page is not read again), and that row is not counted.
     */
    @Query("SELECT COUNT(*) FROM page_text WHERE text != ''")
    suspend fun indexedPageCount(): Int

    /** How many documents have at least one indexed page with text (see [indexedPageCount]). */
    @Query("SELECT COUNT(DISTINCT documentId) FROM page_text WHERE text != ''")
    suspend fun indexedDocumentCount(): Int

    /** Empties the index, which a rebuild does before re-adding every page. */
    @Query("DELETE FROM page_text")
    suspend fun clear()

    /** A page's indexed text, so a rebuild can skip a page whose text has not changed. */
    @Query("SELECT text FROM page_text WHERE pageId = :pageId")
    suspend fun indexedTextOf(pageId: String): String?

    /** True when the index has a row for this page at all. */
    @Query("SELECT COUNT(*) FROM page_text WHERE pageId = :pageId")
    suspend fun hasPage(pageId: String): Int

    /**
     * The next pages that have recognised text on disk but no row here, after [after] in page-id order.
     *
     * This is the reindex worker's cursor: ordering by id and resuming after the last one handled means a page with no
     * text (which never gets a row) is passed once rather than found again at the head of every batch.
     */
    @Query(
        """
        SELECT r.pageId AS pageId, p.documentId AS documentId, d.title AS title, r.resultPath AS resultPath
        FROM ocr_result r
        JOIN page p ON p.id = r.pageId
        JOIN document d ON d.id = p.documentId
        WHERE r.pageId > :after
          AND NOT EXISTS (SELECT 1 FROM page_text t WHERE t.pageId = r.pageId)
        ORDER BY r.pageId
        LIMIT :limit
        """,
    )
    suspend fun unindexed(after: String, limit: Int): List<UnindexedRow>

    /** Rebuilds both FTS5 indexes from `page_text`, which repairs an index that has drifted from its content. */
    @SkipQueryVerification
    @Query("INSERT INTO page_text_fts(page_text_fts) VALUES ('rebuild')")
    suspend fun rebuildWords()

    @SkipQueryVerification
    @Query("INSERT INTO page_text_tri(page_text_tri) VALUES ('rebuild')")
    suspend fun rebuildSubstrings()
}

/** One result from the FTS5 queries. */
class SearchHitRow(
    val pageId: String,
    val documentId: String,
    val title: String,
    /** The text around the match, with the match between the control characters `char(1)` and `char(2)`. */
    val snippet: String,
    /** `bm25()`; lower is better. Zero for the substring search, which has no relevance to report. */
    val score: Double,
    /** True when the match is in the title, which the row badges. */
    val titleMatched: Boolean,
    val updatedAt: Long,
)

/** One result from the short-query scan, with the excerpt around the first match. */
class ScanHitRow(
    val pageId: String,
    val documentId: String,
    val title: String,
    val excerpt: String,
    val titleMatched: Boolean,
    val updatedAt: Long,
)

/**
 * Exactly four spellings of [query] for the excerpt and the scan to match, padded with [query] as typed. A query of two characters or fewer
 * gets every combination of its characters in lower and upper case (`ж` and `Ж`, `и` and `И`), which covers every case SQLite's `instr` cannot
 * fold. A longer query gets its lower case, upper case, title case and as typed.
 */
internal fun caseSpellings(query: String): List<String> {
    val spellings = if (query.length <= 2) {
        query.fold(listOf("")) { prefixes, ch ->
            prefixes.flatMap { prefix -> listOf(ch.lowercaseChar(), ch.uppercaseChar()).distinct().map { prefix + it } }
        }
    } else {
        listOf(query.lowercase(), query.uppercase(), query.lowercase().replaceFirstChar { it.uppercaseChar() }, query)
    }
    return (spellings.distinct() + List(4) { query }).take(4)
}

/** A page whose recognised text is on disk but not yet in the index. */
class UnindexedRow(
    val pageId: String,
    val documentId: String,
    val title: String,
    val resultPath: String,
)
