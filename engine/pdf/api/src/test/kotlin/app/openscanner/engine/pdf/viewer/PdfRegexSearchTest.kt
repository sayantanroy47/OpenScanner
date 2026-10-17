// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test

class PdfRegexSearchTest {
    /** A document of text-only pages, each line laid out 10 points wide per character and 14 points lower than the one before. */
    private class TextDocument(private val pages: List<List<String>>) : PdfDocument {
        override val pageCount: Int get() = pages.size

        override suspend fun pageText(index: Int): PdfPageText {
            val codes = ArrayList<Int>()
            val boxes = ArrayList<Float>()
            pages[index].forEachIndexed { row, line ->
                val top = row * 14f
                line.codePoints().toArray().forEachIndexed { column, cp ->
                    codes += cp
                    boxes += listOf(column * 10f, top, column * 10f + 10f, top + 12f)
                }
                codes += PdfPageText.NEWLINE
                boxes += listOf(0f, 0f, 0f, 0f)
            }
            return PdfPageText(codes.toIntArray(), boxes.toFloatArray())
        }

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

        override suspend fun pageLabel(index: Int): String = (index + 1).toString()

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = null

        override suspend fun close() = Unit
    }

    private fun hits(document: PdfDocument, query: RegexQuery): List<SearchHit> = runBlocking {
        document.searchRegex(query).toList()
    }

    @Test
    fun a_pattern_that_does_not_compile_is_reported_with_a_message() {
        val result = RegexQuery("(unclosed").compile()

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message).isNotEmpty()
    }

    @Test
    fun a_valid_pattern_compiles() {
        assertThat(RegexQuery("colou?r").compile().isSuccess).isTrue()
    }

    @Test
    fun a_regular_expression_matches_across_the_page() {
        val document = TextDocument(listOf(listOf("Invoice 2026-01", "Invoice 2026-02", "Receipt")))

        val found = hits(document, RegexQuery("""\d{4}-\d{2}"""))

        assertThat(found).hasSize(2)
        assertThat(found.map { it.excerpt }[0]).contains("2026-01")
    }

    @Test
    fun matching_ignores_case_unless_asked_to_match_it() {
        val document = TextDocument(listOf(listOf("Colour and COLOUR")))

        assertThat(hits(document, RegexQuery("colour"))).hasSize(2)
        assertThat(hits(document, RegexQuery("colour", caseSensitive = true))).hasSize(0)
    }

    @Test
    fun ignoring_diacritics_matches_an_accented_word_with_its_plain_spelling() {
        val document = TextDocument(listOf(listOf("Café crème")))

        assertThat(hits(document, RegexQuery("cafe"))).hasSize(0)
        assertThat(hits(document, RegexQuery("cafe", ignoreDiacritics = true))).hasSize(1)
        assertThat(hits(document, RegexQuery("creme", ignoreDiacritics = true))).hasSize(1)
    }

    @Test
    fun a_match_that_is_empty_is_not_reported() {
        val document = TextDocument(listOf(listOf("abc")))

        assertThat(hits(document, RegexQuery("x*"))).isEmpty()
    }

    @Test
    fun hits_are_reported_with_their_page_in_document_order() {
        val document = TextDocument(listOf(listOf("first"), listOf("nothing here"), listOf("first again")))

        val found = hits(document, RegexQuery("first"))

        assertThat(found.map { it.page }).containsExactly(0, 2).inOrder()
    }

    @Test
    fun a_hit_has_a_box_for_each_line_it_covers() {
        val document = TextDocument(listOf(listOf("start", "end")))

        val found = hits(document, RegexQuery("start\\s+end"))

        assertThat(found).hasSize(1)
        assertThat(found.single().rects).hasSize(2)
    }

    @Test
    fun a_pattern_that_does_not_compile_finds_nothing_and_does_not_throw() {
        val document = TextDocument(listOf(listOf("text")))

        assertThat(hits(document, RegexQuery("[unclosed"))).isEmpty()
    }

    @Test
    fun folding_leaves_plain_text_as_it_is() {
        assertThat(RegexQuery.foldDiacritics("plain", enabled = true)).isEqualTo("plain")
        assertThat(RegexQuery.foldDiacritics("Ö", enabled = false)).isEqualTo("Ö")
    }
}
