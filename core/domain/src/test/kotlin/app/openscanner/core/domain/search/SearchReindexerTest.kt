// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.UnindexedRow
import app.openscanner.core.model.Point
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SearchReindexerTest {
    /**
     * The index as the reindexer sees it: a page with a row is indexed, and [unindexPage] removes the row as the writers of a page's
     * text do before they index it again. [pages] are the pages with recognised text on disk.
     */
    private class Rows(val pages: List<UnindexedRow>) : SearchDao {
        val added = mutableListOf<String>()
        val rows = linkedMapOf<String, String>()

        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) {
            added += "$pageId|$title|$text"
            rows[pageId] = text
        }

        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> =
            pages.filter { it.pageId > after && it.pageId !in rows }.sortedBy { it.pageId }.take(limit)

        override suspend fun retitle(documentId: String, title: String) = Unit
        override suspend fun unindexPage(pageId: String) {
            rows.remove(pageId)
        }

        override suspend fun unindexDocument(documentId: String) = Unit
        override suspend fun searchWords(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<SearchHitRow> = emptyList()

        override suspend fun searchSubstring(
            match: String,
            needle: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()

        // The spelled queries behind SearchDao's two defaults (R14c-001); this fake answers the defaults itself.
        override suspend fun searchSubstringSpelled(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
            v1: String,
            v2: String,
            v3: String,
            v4: String,
        ): List<ScanHitRow> = searchSubstring(match, v1, limit, filtered, docIds)

        override suspend fun scanShortSpelled(
            v1: String,
            v2: String,
            v3: String,
            v4: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = scanShort(v1, scanned, limit, filtered, docIds)

        override suspend fun scanShort(
            query: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()
        override suspend fun indexedPageCount(): Int = rows.values.count { it.isNotEmpty() }
        override suspend fun indexedDocumentCount(): Int = 0
        override suspend fun clear() = Unit
        override suspend fun indexedTextOf(pageId: String): String? = null
        override suspend fun hasPage(pageId: String): Int = 0
        override suspend fun rebuildWords() = Unit
        override suspend fun rebuildSubstrings() = Unit
    }

    private fun json(text: String): String {
        val corners = listOf(Point(0f, 0f), Point(1f, 0f), Point(1f, 1f), Point(0f, 1f))
        val word = OcrWord(text, corners, 0.9f)
        return OcrDocumentCodec.encode(OcrPageResult("p", listOf(OcrLine(listOf(word))), "en", "test", "1"))
    }

    private fun row(id: String) = UnindexedRow(id, "d", "Title $id", "path/$id")

    private fun reindexer(rows: Rows, files: Map<String, String>) =
        SearchReindexer(rows, TestDispatchers(eager = true), now = { 7L }, readText = { files[it] })

    @Test
    fun `every page with text and no row is indexed with its document's title`() = runTest {
        val rows = Rows(listOf(row("p1"), row("p2")))

        val indexed = reindexer(rows, mapOf("path/p1" to json("alpha"), "path/p2" to json("beta"))).run()

        assertThat(indexed).isEqualTo(2)
        assertThat(rows.added).containsExactly("p1|Title p1|alpha", "p2|Title p2|beta").inOrder()
    }

    @Test
    fun `a page with no text gets an empty row, is not counted, and does not stop the others`() = runTest {
        val rows = Rows(listOf(row("p1"), row("p2"), row("p3")))

        val indexed = reindexer(rows, mapOf("path/p1" to json("   "), "path/p3" to json("gamma"))).run()

        assertThat(indexed).isEqualTo(1)
        assertThat(rows.added).containsExactly("p1|Title p1|", "p3|Title p3|gamma").inOrder()
        assertThat(rows.rows.keys).containsExactly("p1", "p3")
    }

    @Test
    fun `a page with no file yet gets no row, so the next run may find its text`() = runTest {
        val rows = Rows(listOf(row("p1")))

        reindexer(rows, emptyMap()).run()

        assertThat(rows.added).isEmpty()
        assertThat(rows.unindexed("", 10).map { it.pageId }).containsExactly("p1")
    }

    @Test
    fun `a page with no text is not read again on the next launch`() = runTest {
        val rows = Rows(listOf(row("p1"), row("p2")))
        val files = mapOf("path/p1" to json(""), "path/p2" to json("beta"))

        reindexer(rows, files).run()

        assertThat(reindexer(rows, files).hasWork()).isFalse()
        assertThat(reindexer(rows, files).run()).isEqualTo(0)
        assertThat(rows.added).hasSize(2)
    }

    @Test
    fun `a page whose text is written again is indexed again with the new text`() = runTest {
        val rows = Rows(listOf(row("p1")))
        val files = mutableMapOf("path/p1" to json(""))
        reindexer(rows, files).run()

        // The writer of the page's text removes its row, then indexes the new text (OcrStore.index does).
        files["path/p1"] = json("beta")
        rows.unindexPage("p1")
        val indexed = reindexer(rows, files).run()

        assertThat(indexed).isEqualTo(1)
        assertThat(rows.rows["p1"]).isEqualTo("beta")
    }

    @Test
    fun `a run stopped part-way is continued by the next run, not repeated`() = runTest {
        val ids = (1..120).map { "p%03d".format(it) }
        val rows = Rows(ids.map(::row))
        val files = ids.associate { "path/$it" to json("text $it") }

        val first = runCatching {
            reindexer(rows, files).run { indexed -> if (indexed >= 50) error("the process died") }
        }
        val before = rows.added.size
        val second = reindexer(rows, files).run()

        assertThat(first.isFailure).isTrue()
        assertThat(before).isEqualTo(50)
        assertThat(second).isEqualTo(70)
        assertThat(rows.added.toSet()).hasSize(120)
        assertThat(rows.added).hasSize(120)
    }

    @Test
    fun `it knows whether there is anything to do, and a blank page is done once it has its empty row`() = runTest {
        assertThat(reindexer(Rows(listOf(row("p1"))), emptyMap()).hasWork()).isTrue()
        assertThat(reindexer(Rows(emptyList()), emptyMap()).hasWork()).isFalse()

        val blank = Rows(listOf(row("p1")))
        reindexer(blank, mapOf("path/p1" to json(" "))).run()
        assertThat(reindexer(blank, mapOf("path/p1" to json(" "))).hasWork()).isFalse()
    }
}
