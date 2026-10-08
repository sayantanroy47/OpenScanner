// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query

/**
 * The search index's queries (FR-SRCH-001).
 *
 * Everything here is index-only: no query joins the documents table, because a search must not get
 * slower as the library grows in ways that have nothing to do with the query. The document id and the
 * title are carried in the index rows precisely so the list can be drawn from the index and the
 * documents read afterwards, one at a time, for the few results actually shown.
 */
@Dao
interface SearchDao {
    /**
     * Inserts or replaces a page's index row.
     *
     * `REPLACE` rather than `INSERT`: re-indexing a page - after a text edit, after a re-run of OCR -
     * must leave exactly one row per page, and the rowid is derived from the page id so it can.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun index(row: OcrFtsEntity)

    /**
     * Adds a page's row with the next free rowid.
     *
     * An `INSERT ... SELECT` because the rowid has to be unique and an index row must never replace another page's: a
     * rowid derived from a hash of the page id would collide for one page in many thousands, and a collision here
     * silently drops a page from search. The caller removes the page's old row first, so re-indexing leaves one row.
     */
    @Query(
        """
        INSERT INTO ocr_fts(rowid, pageId, documentId, text, title)
        SELECT COALESCE(MAX(rowid), 0) + 1, :pageId, :documentId, :text, :title FROM ocr_fts
        """,
    )
    suspend fun addPage(pageId: String, documentId: String, text: String, title: String)

    /** Gives every indexed page of a document its new title, which is what a rename does. */
    @Query("UPDATE ocr_fts SET title = :title WHERE documentId = :documentId")
    suspend fun retitle(documentId: String, title: String)

    /** Removes a page's row. */
    @Query("DELETE FROM ocr_fts WHERE pageId = :pageId")
    suspend fun unindexPage(pageId: String)

    /** Removes a whole document's rows, which is what a delete calls. */
    @Query("DELETE FROM ocr_fts WHERE documentId = :documentId")
    suspend fun unindexDocument(documentId: String)

    /**
     * A word search, before ranking.
     *
     * `matchinfo` is projected rather than `bm25()` directly, because FTS4's ranking function needs the
     * match-information blob and computing the score in SQL would mean repeating the query pattern four
     * times in one statement. `MatchInfo.decode` does the arithmetic instead, and it is testable
     * without a database - which is the reason for the split.
     *
     * `snippet` does the highlighting. It is the one piece of FTS4 that is cheap and exactly right, so
     * it is not reimplemented.
     *
     * @param match a query already in FTS4 syntax; the caller builds it, because only the caller knows
     *   whether the user typed a phrase, a prefix or a column filter.
     */
    @Query(
        """
        SELECT pageId, documentId, title,
               snippet(ocr_fts, '[', ']', '…', 12) AS snippet,
               matchinfo(ocr_fts) AS matchInfo
        FROM ocr_fts
        WHERE ocr_fts MATCH :match
        LIMIT :limit
        """,
    )
    suspend fun searchWords(match: String, limit: Int): List<WordHitRow>

    /**
     * Indexed pages by recency, for the substring pass.
     *
     * Bounded by [limit], and the caller orders by recency so the bound means "the most recent N
     * pages". That is the honest shape of the compromise the FTS4 constraint forces: without a trigram
     * index a substring search cannot be an index lookup, so it is a scan over a bounded, recent set
     * rather than a scan of the whole library.
     */
    @Query(
        """
        SELECT pageId, documentId, title, text
        FROM ocr_fts
        ORDER BY rowid DESC
        LIMIT :limit
        """,
    )
    suspend fun recentPages(limit: Int): List<IndexedPageRow>

    /** How many pages are indexed, which the diagnostics screen and the empty state both use. */
    @Query("SELECT COUNT(*) FROM ocr_fts")
    suspend fun indexedPageCount(): Int

    /** How many documents have at least one indexed page. */
    @Query("SELECT COUNT(DISTINCT documentId) FROM ocr_fts")
    suspend fun indexedDocumentCount(): Int

    /** Empties the index, which a rebuild does before re-adding every page. */
    @Query("DELETE FROM ocr_fts")
    suspend fun clear()

    /** A page's indexed text, so a rebuild can skip a page whose text has not changed. */
    @Query("SELECT text FROM ocr_fts WHERE pageId = :pageId")
    suspend fun indexedTextOf(pageId: String): String?

    /** True when the index has a row for this page at all. */
    @Query("SELECT COUNT(*) FROM ocr_fts WHERE pageId = :pageId")
    suspend fun hasPage(pageId: String): Int
}

/** One result from the word search, before the ranking is decoded. */
class WordHitRow(
    val pageId: String,
    val documentId: String,
    val title: String,
    val snippet: String,
    /** FTS4's `matchinfo` blob; [MatchInfo.decode] turns it into a score. */
    val matchInfo: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WordHitRow) return false
        return pageId == other.pageId &&
            documentId == other.documentId &&
            title == other.title &&
            snippet == other.snippet &&
            matchInfo.contentEquals(other.matchInfo)
    }

    override fun hashCode(): Int {
        var result = pageId.hashCode()
        result = 31 * result + documentId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + snippet.hashCode()
        result = 31 * result + matchInfo.contentHashCode()
        return result
    }

    /**
     * The same row with different match information.
     *
     * A named method rather than a `copy`, because "which column matched" is the only thing a caller
     * ever wants to vary, and naming it says so.
     */
    fun withMatchInfo(matchInfo: ByteArray): WordHitRow = WordHitRow(
        pageId = pageId,
        documentId = documentId,
        title = title,
        snippet = snippet,
        matchInfo = matchInfo,
    )
}

/** One indexed page as the substring pass sees it. */
class IndexedPageRow(
    val pageId: String,
    val documentId: String,
    val title: String,
    val text: String,
)
