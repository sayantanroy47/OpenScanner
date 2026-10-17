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
    private class Rows(val missing: MutableList<UnindexedRow>) : SearchDao {
        val added = mutableListOf<String>()

        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) {
            added += "$pageId|$title|$text"
            missing.removeAll { it.pageId == pageId }
        }

        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> =
            missing.filter { it.pageId > after }.sortedBy { it.pageId }.take(limit)

        override suspend fun retitle(documentId: String, title: String) = Unit
        override suspend fun unindexPage(pageId: String) = Unit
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

        override suspend fun scanShort(
            query: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()
        override suspend fun indexedPageCount(): Int = added.size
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
        val rows = Rows(mutableListOf(row("p1"), row("p2")))

        val indexed = reindexer(rows, mapOf("path/p1" to json("alpha"), "path/p2" to json("beta"))).run()

        assertThat(indexed).isEqualTo(2)
        assertThat(rows.added).containsExactly("p1|Title p1|alpha", "p2|Title p2|beta").inOrder()
    }

    @Test
    fun `a page with no text, or no file, never gets a row and does not stop the others`() = runTest {
        val rows = Rows(mutableListOf(row("p1"), row("p2"), row("p3")))

        val indexed = reindexer(rows, mapOf("path/p1" to json("   "), "path/p3" to json("gamma"))).run()

        assertThat(indexed).isEqualTo(1)
        assertThat(rows.added).containsExactly("p3|Title p3|gamma")
    }

    @Test
    fun `a run stopped part-way is continued by the next run, not repeated`() = runTest {
        val ids = (1..120).map { "p%03d".format(it) }
        val rows = Rows(ids.map(::row).toMutableList())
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
    fun `it knows whether there is anything to do`() = runTest {
        assertThat(reindexer(Rows(mutableListOf(row("p1"))), emptyMap()).hasWork()).isTrue()
        assertThat(reindexer(Rows(mutableListOf()), emptyMap()).hasWork()).isFalse()
    }
}
