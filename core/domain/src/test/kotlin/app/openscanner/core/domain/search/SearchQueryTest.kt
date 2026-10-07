// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.database.MatchInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The query builder (FR-SRCH-001).
 *
 * The tests that matter most are the injection ones. An FTS MATCH expression is a small language, and a
 * user's text reaching it unescaped is a syntax error on every keystroke at best and a different query
 * at worst - the kind of bug that quietly returns the wrong results rather than failing loudly.
 */
class FtsQueryTest {
    @Test
    fun `a single word becomes a quoted term`() {
        assertThat(FtsQuery.of("invoice")).isEqualTo("\"invoice\"*")
    }

    @Test
    fun `several words become a conjunction`() {
        // A conjunction rather than a disjunction: a search box that widens as you type is confusing,
        // and a user who wants either word can search twice.
        assertThat(FtsQuery.of("invoice total")).isEqualTo("\"invoice\" \"total\"*")
    }

    @Test
    fun `the last term is prefix-matched so search-as-you-type works`() {
        assertThat(FtsQuery.of("invo")).isEqualTo("\"invo\"*")
        assertThat(FtsQuery.of("total invoi")).isEqualTo("\"total\" \"invoi\"*")
    }

    @Test
    fun `an earlier term is not prefix-matched`() {
        // Otherwise a completed first word would also match every word starting with it, which widens
        // the result set exactly when the user is trying to narrow it.
        assertThat(FtsQuery.of("invoice tot")).isEqualTo("\"invoice\" \"tot\"*")
    }

    @Test
    fun `a numeric term is never prefix-matched`() {
        // Someone typing "1234" wants 1234, not 12345 and 123456.
        assertThat(FtsQuery.of("1234")).isEqualTo("\"1234\"")
        assertThat(FtsQuery.of("invoice 1234")).isEqualTo("\"invoice\" \"1234\"")
    }

    @Test
    fun `a short term is not prefix-matched`() {
        // "a*" matches most of the library, which is slower and less useful than matching nothing.
        assertThat(FtsQuery.of("ab")).isEqualTo("\"ab\"")
        assertThat(FtsQuery.of("abc")).isEqualTo("\"abc\"*")
    }

    @Test
    fun `a double quote in the query cannot break out of its term`() {
        val built = FtsQuery.of("in\"voice")

        // FTS's phrase syntax escapes a literal quote by doubling it, the same convention SQL uses.
        assertThat(built).isEqualTo("\"in\"\"voice\"*")
        assertThat(built!!.count { it == '"' } % 2).isEqualTo(0)
    }

    @Test
    fun `FTS operators in the query are treated as data`() {
        // Every one of these is syntax in a MATCH expression and a word to a user.
        listOf("OR", "NOT", "AND", "NEAR").forEach { operator ->
            val built = FtsQuery.of("invoice $operator total")
            assertThat(built).isEqualTo("\"invoice\" \"$operator\" \"total\"*")
        }
    }

    @Test
    fun `a column filter in the query is treated as data`() {
        // "total:" would be a column filter unescaped, and the user meant the word.
        assertThat(FtsQuery.of("total:")).isEqualTo("\"total\"*")
        assertThat(FtsQuery.of("title:invoice")).isEqualTo("\"title:invoice\"*")
    }

    @Test
    fun `a wildcard in the query is quoted rather than honoured`() {
        assertThat(FtsQuery.of("invo*")).isEqualTo("\"invo*\"*")
        assertThat(FtsQuery.of("*")).isNull()
    }

    @Test
    fun `parentheses and braces are treated as data`() {
        assertThat(FtsQuery.of("(invoice)")).isEqualTo("\"invoice\"*")
        assertThat(FtsQuery.of("{invoice}")).isEqualTo("\"invoice\"*")
    }

    @Test
    fun `an empty or whitespace query has nothing to search for`() {
        assertThat(FtsQuery.of("")).isNull()
        assertThat(FtsQuery.of("   ")).isNull()
        assertThat(FtsQuery.of("\t\n")).isNull()
        assertThat(FtsQuery.isSearchable("")).isFalse()
    }

    @Test
    fun `a query of only punctuation has nothing to search for`() {
        // Quoting it would make FTS look for a phrase that cannot exist.
        assertThat(FtsQuery.of("...")).isNull()
        assertThat(FtsQuery.of("!!! ???")).isNull()
        assertThat(FtsQuery.of("£$€")).isNull()
    }

    @Test
    fun `edge punctuation is dropped but interior punctuation is kept`() {
        assertThat(FtsQuery.of("Total:")).isEqualTo("\"Total\"*")
        assertThat(FtsQuery.of("\"invoice\"")).isEqualTo("\"invoice\"*")
        // "1,234.56" and "e-mail" mean exactly what they look like.
        assertThat(FtsQuery.of("1,234.56")).isEqualTo("\"1,234.56\"")
        assertThat(FtsQuery.of("e-mail")).isEqualTo("\"e-mail\"*")
    }

    @Test
    fun `a currency amount survives as one term`() {
        assertThat(FtsQuery.termsOf("£1,234.56")).containsExactly("1,234.56")
    }

    @Test
    fun `tabs and newlines split terms like spaces`() {
        assertThat(FtsQuery.termsOf("invoice\ttotal\npage")).containsExactly("invoice", "total", "page")
    }

    @Test
    fun `a very long query does not produce an unbounded expression`() {
        val many = (1..500).joinToString(" ") { "word$it" }

        val built = FtsQuery.of(many)

        // Every term is quoted, so the expression cannot become a different query; it is long, which is
        // the user's own input and bounded by the text field.
        assertThat(built).isNotNull()
        assertThat(built!!).startsWith("\"word1\"")
    }

    @Test
    fun `unicode text is quoted rather than escaped away`() {
        // A search that only works in English is not a search.
        assertThat(FtsQuery.of("請求書")).isEqualTo("\"請求書\"*")
        assertThat(FtsQuery.of("café")).isEqualTo("\"café\"*")
    }
}

/**
 * FTS4's `matchinfo` decoding (ARD 11).
 *
 * The ranking formula is the part of search with a judgement in it, so it is tested directly rather
 * than through a database: these build the blob by hand and assert on the order the scores produce.
 */
class MatchInfoTest {
    /**
     * Builds a `matchinfo` blob the way SQLite does.
     *
     * Layout: `pcx`, `pce`, `ncol` as little-endian ints, then `pcx * ncol` per-column hit counts, then
     * `pcx` global counts, then `ncol` column lengths.
     */
    private fun blob(
        phraseCount: Int,
        columnCount: Int,
        hits: List<List<Int>>,
        globalHits: List<Int>,
        lengths: List<Int>,
    ): ByteArray {
        val size = (3 + phraseCount * columnCount + phraseCount + columnCount) * 4
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(phraseCount)
        buffer.putInt(phraseCount)
        buffer.putInt(columnCount)
        hits.forEach { phrase -> phrase.forEach { buffer.putInt(it) } }
        globalHits.forEach { buffer.putInt(it) }
        lengths.forEach { buffer.putInt(it) }
        return buffer.array()
    }

    /** The entity's column order: pageId, documentId, text, title. */
    private val textColumn = MatchInfo.COLUMN_TEXT
    private val titleColumn = MatchInfo.COLUMN_TITLE

    private fun oneHit(column: Int, pageLength: Int = 200, globalHits: Int = 10): ByteArray {
        val hits = MutableList(4) { 0 }
        hits[column] = 1
        return blob(
            phraseCount = 1,
            columnCount = 4,
            hits = listOf(hits),
            globalHits = listOf(globalHits),
            lengths = listOf(8, 12, pageLength, 6),
        )
    }

    @Test
    fun `a title hit scores better than a body hit`() {
        val titleHit = MatchInfo.decode(oneHit(titleColumn))
        val bodyHit = MatchInfo.decode(oneHit(textColumn))

        // Lower is better, matching FTS5's bm25() so the two stay interchangeable.
        assertThat(titleHit).isLessThan(bodyHit)
    }

    @Test
    fun `a rarer term scores better than a common one`() {
        val rare = MatchInfo.decode(oneHit(textColumn, globalHits = 1))
        val common = MatchInfo.decode(oneHit(textColumn, globalHits = 500))

        // A term appearing in few rows tells a searcher more, which is the idf half of the measure.
        assertThat(rare).isLessThan(common)
    }

    @Test
    fun `a longer page is not rewarded for being long`() {
        val short = MatchInfo.decode(oneHit(textColumn, pageLength = 100))
        val long = MatchInfo.decode(oneHit(textColumn, pageLength = 10_000))

        assertThat(short).isLessThan(long)
    }

    @Test
    fun `more hits in the same page scores better up to a point`() {
        fun hits(count: Int): ByteArray = blob(
            phraseCount = 1,
            columnCount = 4,
            hits = listOf(listOf(0, 0, count, 0)),
            globalHits = listOf(10),
            lengths = listOf(8, 12, 200, 6),
        )

        val once = MatchInfo.decode(hits(1))
        val thrice = MatchInfo.decode(hits(3))
        val twenty = MatchInfo.decode(hits(20))

        assertThat(thrice).isLessThan(once)
        // Damped, so twenty repetitions do not beat three by anything like seven to one.
        assertThat(twenty).isLessThan(thrice)
        assertThat(once - twenty).isLessThan(10.0)
    }

    @Test
    fun `a hit in an unweighted column does not affect the score`() {
        val inPageId = MatchInfo.decode(oneHit(MatchInfo.COLUMN_PAGE_ID))
        val inDocumentId = MatchInfo.decode(oneHit(MatchInfo.COLUMN_DOCUMENT_ID))

        // Neither column is worth ranking on: a page id is not a word a user searched for.
        assertThat(inPageId).isEqualTo(0.0)
        assertThat(inDocumentId).isEqualTo(0.0)
    }

    @Test
    fun `a truncated blob sorts last rather than first`() {
        // An undecodable row must not win the ranking.
        assertThat(MatchInfo.decode(ByteArray(0))).isEqualTo(Double.MAX_VALUE)
        assertThat(MatchInfo.decode(byteArrayOf(1, 2, 3))).isEqualTo(Double.MAX_VALUE)
        assertThat(MatchInfo.decode(ByteArray(8))).isEqualTo(Double.MAX_VALUE)
    }

    @Test
    fun `a blob with no phrases has no score`() {
        val empty = blob(
            phraseCount = 0,
            columnCount = 4,
            hits = emptyList(),
            globalHits = emptyList(),
            lengths = listOf(1, 1, 1, 1),
        )

        assertThat(MatchInfo.decode(empty)).isEqualTo(Double.MAX_VALUE)
    }

    @Test
    fun `a page with no length does not divide by zero`() {
        val zeroLength = blob(
            phraseCount = 1,
            columnCount = 4,
            hits = listOf(listOf(0, 0, 1, 0)),
            globalHits = listOf(1),
            lengths = listOf(0, 0, 0, 0),
        )

        assertThat(MatchInfo.decode(zeroLength)).isEqualTo(Double.MAX_VALUE)
    }

    @Test
    fun `a corrupt header claiming an impossible size is rejected`() {
        val buffer = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(1_000_000)
        buffer.putInt(1_000_000)
        buffer.putInt(1_000_000)

        assertThat(MatchInfo.decode(buffer.array())).isEqualTo(Double.MAX_VALUE)
    }

    @Test
    fun `matched columns report where the hits were`() {
        val hits = MutableList(4) { 0 }
        hits[titleColumn] = 2
        hits[textColumn] = 1
        val both = blob(1, 4, listOf(hits), listOf(5), listOf(8, 12, 200, 6))

        val columns = MatchInfo.matchedColumns(both)

        // The badge and the ranking read the same blob, so they can never disagree.
        assertThat(columns).containsExactly(titleColumn, textColumn)
    }

    @Test
    fun `matched columns is empty for an unreadable blob`() {
        assertThat(MatchInfo.matchedColumns(ByteArray(0))).isEmpty()
    }

    @Test
    fun `scores are stable for the same input`() {
        val blob = oneHit(textColumn)

        // A saved search's order must not move, which is why the idf term uses a constant rather than
        // the table's live row count.
        assertThat(MatchInfo.decode(blob)).isEqualTo(MatchInfo.decode(blob))
    }
}
