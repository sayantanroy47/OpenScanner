// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfTextMatcherTest {
    /**
     * A page laid out as a single line: each character is 10 points wide and 12 high, with the line at the top of the page.
     * A line break in [lines] adds a new line 14 points lower.
     */
    private fun pageOf(vararg lines: String): PdfPageText {
        val codes = ArrayList<Int>()
        val boxes = ArrayList<Float>()
        lines.forEachIndexed { row, line ->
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

    private fun find(query: SearchQuery, vararg lines: String) = PdfTextMatcher(query).find(pageOf(*lines))

    @Test
    fun a_blank_query_matches_nothing() {
        assertThat(PdfTextMatcher(SearchQuery("   ")).hasNeedle).isFalse()
        assertThat(find(SearchQuery("   "), "anything")).isEmpty()
    }

    @Test
    fun finds_every_occurrence_in_reading_order() {
        val hits = find(SearchQuery("ab"), "ab cab abab")
        assertThat(hits).hasSize(4)
        assertThat(hits.map { it.start }).isInOrder()
    }

    @Test
    fun matches_do_not_overlap() {
        val hits = find(SearchQuery("aa"), "aaaa")
        assertThat(hits).hasSize(2)
        assertThat(hits[0].end).isEqualTo(2)
        assertThat(hits[1].start).isEqualTo(2)
    }

    @Test
    fun case_is_ignored_unless_asked_for() {
        assertThat(find(SearchQuery("INVOICE"), "an invoice")).hasSize(1)
        assertThat(find(SearchQuery("Invoice", caseSensitive = true), "an invoice")).isEmpty()
        assertThat(find(SearchQuery("Invoice", caseSensitive = true), "an Invoice")).hasSize(1)
    }

    @Test
    fun whole_word_refuses_a_match_inside_a_longer_word() {
        assertThat(find(SearchQuery("cat", wholeWord = true), "cats cat concatenate")).hasSize(1)
        assertThat(find(SearchQuery("cat"), "cats cat concatenate")).hasSize(3)
    }

    @Test
    fun whole_word_treats_digits_and_punctuation_as_boundaries() {
        assertThat(find(SearchQuery("42", wholeWord = true), "x42 42, 420")).hasSize(1)
        assertThat(find(SearchQuery("cat", wholeWord = true), "(cat) cat.")).hasSize(2)
    }

    @Test
    fun whitespace_runs_match_any_whitespace_run() {
        assertThat(find(SearchQuery("due date"), "due   date")).hasSize(1)
        assertThat(find(SearchQuery("  due date  "), "due date")).hasSize(1)
    }

    @Test
    fun a_phrase_across_a_line_break_matches_with_a_space() {
        val hits = find(SearchQuery("first second"), "first", "second")
        assertThat(hits).hasSize(1)
        // One rectangle for each line the phrase covers: the first line's part and the second line's part.
        assertThat(hits[0].rects).hasSize(2)
    }

    @Test
    fun a_match_on_one_line_is_one_rectangle_covering_its_characters() {
        val hit = find(SearchQuery("bcd"), "abcde").single()
        assertThat(hit.rects).hasSize(1)
        val rect = hit.rects.single()
        assertThat(rect.left).isEqualTo(10f)
        assertThat(rect.right).isEqualTo(40f)
        assertThat(rect.top).isEqualTo(0f)
        assertThat(rect.bottom).isEqualTo(12f)
    }

    @Test
    fun the_excerpt_shows_words_around_the_hit_with_ellipses_when_cut() {
        val long = "Lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor target incididunt ut labore " +
            "et dolore magna aliqua ut enim ad minim veniam quis nostrud exercitation ullamco"
        val hit = find(SearchQuery("target"), long).single()
        assertThat(hit.excerpt).contains("target")
        assertThat(hit.excerpt).startsWith("…")
        assertThat(hit.excerpt).endsWith("…")
        assertThat(hit.excerpt.length).isLessThan(long.length)
    }

    @Test
    fun a_short_page_has_no_ellipses_in_the_excerpt() {
        val hit = find(SearchQuery("two"), "one two three").single()
        assertThat(hit.excerpt).isEqualTo("one two three")
    }

    @Test
    fun characters_outside_the_basic_plane_are_matched_as_one_character() {
        // U+1F4C4 (a page) is one code point and two UTF-16 units; the match must not split it.
        val hit = find(SearchQuery("📄 page"), "📄 page").single()
        assertThat(hit.rects).hasSize(1)
    }

    @Test
    fun a_match_over_no_box_is_dropped_from_the_rectangles_but_still_counts() {
        // A page whose boxes are empty (a text layer with no geometry) still reports where the match is in the text.
        val text = PdfPageText(intArrayOf('h'.code, 'i'.code), FloatArray(8))
        val matches = PdfTextMatcher(SearchQuery("hi")).find(text)
        assertThat(matches).hasSize(1)
        assertThat(matches.single().rects).isEmpty()
    }

    @Test
    fun an_empty_page_has_no_matches() {
        assertThat(PdfTextMatcher(SearchQuery("a")).find(PdfPageText.EMPTY)).isEmpty()
    }
}
