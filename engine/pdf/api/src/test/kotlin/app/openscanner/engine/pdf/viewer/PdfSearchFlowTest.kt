// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test

class PdfSearchFlowTest {
    /** A document whose pages are the given lines of text, and which counts the pages read from it. */
    private inner class FakeDocument(private val pages: List<String>) : PdfDocument {
        val reads = mutableListOf<Int>()

        override val pageCount: Int get() = pages.size

        override suspend fun pageText(index: Int): PdfPageText {
            reads += index
            return textOf(pages[index])
        }

        override suspend fun pageSize(index: Int): PdfSize = unused()

        override suspend fun pageLabel(index: Int): String = unused()

        override suspend fun outline(): List<PdfOutlineItem> = unused()

        override suspend fun links(index: Int): List<PdfLink> = unused()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = unused()

        override suspend fun close() = Unit

        private fun unused(): Nothing = throw UnsupportedOperationException("not used by search")
    }

    /** Each character 10 by 12 points, one line per string: the same layout the matcher tests use. */
    private fun textOf(line: String): PdfPageText {
        val codes = line.codePoints().toArray() + PdfPageText.NEWLINE
        val boxes = FloatArray(codes.size * 4)
        codes.forEachIndexed { column, _ ->
            boxes[4 * column] = column * 10f
            boxes[4 * column + 2] = column * 10f + 10f
            boxes[4 * column + 3] = 12f
        }
        return PdfPageText(codes, boxes)
    }

    @Test
    fun a_blank_query_reads_no_page() = runBlocking<Unit> {
        val document = FakeDocument(listOf("one", "two"))
        assertThat(document.search(SearchQuery("  ")).toList()).isEmpty()
        assertThat(document.reads).isEmpty()
    }

    @Test
    fun hits_come_in_document_order_with_their_page() = runBlocking<Unit> {
        val document = FakeDocument(listOf("alpha beta", "gamma", "beta and beta"))
        val hits = document.search(SearchQuery("beta")).toList()
        assertThat(hits.map { it.page }).containsExactly(0, 2, 2).inOrder()
        assertThat(hits.map { it.rects.size }).containsExactly(1, 1, 1).inOrder()
    }

    @Test
    fun a_page_with_several_hits_streams_each_one() = runBlocking<Unit> {
        val document = FakeDocument(listOf("x x x"))
        val hits = document.search(SearchQuery("x")).toList()
        assertThat(hits).hasSize(3)
        assertThat(hits.map { it.page }.toSet()).containsExactly(0)
    }

    @Test
    fun the_search_stops_reading_once_the_collector_has_enough() = runBlocking<Unit> {
        val pages = List(100) { index -> if (index == 3) "needle here" else "hay" }
        val document = FakeDocument(pages)
        val first = document.search(SearchQuery("needle")).first()
        assertThat(first.page).isEqualTo(3)
        // Pages 0 to 3 were read to find it; nothing after it was.
        assertThat(document.reads).containsExactly(0, 1, 2, 3).inOrder()
    }

    @Test
    fun taking_two_hits_reads_only_as_far_as_the_second() = runBlocking<Unit> {
        val document = FakeDocument(listOf("hit", "miss", "hit", "hit", "hit"))
        val hits = document.search(SearchQuery("hit")).take(2).toList()
        assertThat(hits.map { it.page }).containsExactly(0, 2).inOrder()
        assertThat(document.reads).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun a_cancelled_collector_stops_the_search_at_the_next_page() = runBlocking<Unit> {
        val document = FakeDocument(List(50) { "word" })
        val collected = mutableListOf<SearchHit>()
        try {
            document.search(SearchQuery("word")).collect { hit ->
                collected += hit
                if (collected.size == 5) throw CancellationException("stop")
            }
        } catch (_: CancellationException) {
            // The collector gave up; the search must not keep reading.
        }
        assertThat(collected).hasSize(5)
        assertThat(document.reads.size).isAtMost(5)
    }

    @Test
    fun whole_word_and_case_options_reach_the_matcher() = runBlocking<Unit> {
        val document = FakeDocument(listOf("Cat cats CAT"))
        assertThat(document.search(SearchQuery("cat", wholeWord = true)).toList()).hasSize(2)
        assertThat(document.search(SearchQuery("cat", caseSensitive = true)).toList()).hasSize(1)
    }
}
