// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfTextSelectionTest {
    /**
     * A page whose lines are [lines]: each character is ten points wide and ten high, the rows twelve points apart, and every line
     * ends with the line break, whose box is empty, as the engine reports it.
     */
    private fun page(vararg lines: String): PdfPageText {
        val codes = ArrayList<Int>()
        val boxes = ArrayList<Float>()
        lines.forEachIndexed { row, line ->
            line.codePoints().toArray().forEachIndexed { column, code ->
                codes += code
                boxes += listOf(column * 10f, row * 12f, column * 10f + 10f, row * 12f + 10f)
            }
            codes += PdfPageText.NEWLINE
            boxes += listOf(0f, 0f, 0f, 0f)
        }
        return PdfPageText(codes.toIntArray(), boxes.toFloatArray())
    }

    @Test
    fun a_word_is_the_run_of_characters_between_separators() {
        val text = page("hello world")
        assertThat(PdfTextSelection.wordAt(text, 1)).isEqualTo(PdfTextRange(0, 4))
        assertThat(PdfTextSelection.wordAt(text, 6)).isEqualTo(PdfTextRange(6, 10))
        assertThat(PdfTextSelection.wordAt(text, 10)).isEqualTo(PdfTextRange(6, 10))
    }

    @Test
    fun a_separator_or_a_line_end_or_an_index_off_the_page_is_no_word() {
        val text = page("hello world")
        assertThat(PdfTextSelection.wordAt(text, 5)).isNull()
        assertThat(PdfTextSelection.wordAt(text, text.size - 1)).isNull()
        assertThat(PdfTextSelection.wordAt(text, -1)).isNull()
        assertThat(PdfTextSelection.wordAt(text, text.size)).isNull()
    }

    @Test
    fun a_word_does_not_run_across_a_line_break() {
        val text = page("ab", "cd")
        assertThat(PdfTextSelection.wordAt(text, 1)).isEqualTo(PdfTextRange(0, 1))
        assertThat(PdfTextSelection.wordAt(text, 3)).isEqualTo(PdfTextRange(3, 4))
    }

    @Test
    fun a_no_break_space_separates_words_as_a_space_does() {
        val text = page("ab cd")
        assertThat(PdfTextSelection.wordAt(text, 0)).isEqualTo(PdfTextRange(0, 1))
        assertThat(PdfTextSelection.isSeparator(0xA0)).isTrue()
    }

    @Test
    fun a_start_handle_snaps_back_to_the_start_of_its_word() {
        val text = page("hello world")
        assertThat(PdfTextSelection.snapStart(text, 8)).isEqualTo(6)
        assertThat(PdfTextSelection.snapStart(text, 0)).isEqualTo(0)
    }

    @Test
    fun a_start_handle_on_a_space_takes_the_next_word() {
        val text = page("hello world")
        assertThat(PdfTextSelection.snapStart(text, 5)).isEqualTo(6)
        assertThat(PdfTextSelection.snapStart(text, -1)).isNull()
        assertThat(PdfTextSelection.snapStart(text, text.size)).isNull()
    }

    @Test
    fun an_end_handle_snaps_forward_to_the_end_of_its_word() {
        val text = page("hello world")
        assertThat(PdfTextSelection.snapEnd(text, 7)).isEqualTo(10)
        assertThat(PdfTextSelection.snapEnd(text, 4)).isEqualTo(4)
    }

    @Test
    fun an_end_handle_on_a_space_takes_the_word_before() {
        val text = page("hello world")
        assertThat(PdfTextSelection.snapEnd(text, 5)).isEqualTo(4)
        assertThat(PdfTextSelection.snapEnd(page("  "), 0)).isNull()
    }

    @Test
    fun a_line_is_its_characters_without_the_line_break() {
        val text = page("ab", "cd")
        assertThat(PdfTextSelection.lineAt(text, 1)).isEqualTo(PdfTextRange(0, 1))
        assertThat(PdfTextSelection.lineAt(text, 3)).isEqualTo(PdfTextRange(3, 4))
        assertThat(PdfTextSelection.lineAt(text, 2)).isNull()
    }

    @Test
    fun a_line_of_only_spaces_is_no_line() {
        assertThat(PdfTextSelection.lineAt(page("  ", "x"), 0)).isNull()
    }

    @Test
    fun the_nearest_character_is_the_one_under_the_point() {
        val text = page("abcd")
        assertThat(PdfTextSelection.nearest(text, 25f, 5f)).isEqualTo(2)
        assertThat(PdfTextSelection.nearest(text, -100f, 5f)).isEqualTo(0)
    }

    @Test
    fun the_nearest_character_prefers_the_line_the_point_is_on() {
        val text = page("ab", "cd")
        // Far to the right of row 0, but on row 1: the row decides before the column does.
        assertThat(PdfTextSelection.nearest(text, 500f, 15f)).isEqualTo(4)
    }

    @Test
    fun a_page_with_no_characters_has_no_nearest() {
        assertThat(PdfTextSelection.nearest(page(""), 0f, 0f)).isNull()
        assertThat(PdfTextSelection.nearest(PdfPageText.EMPTY, 0f, 0f)).isNull()
    }

    @Test
    fun the_text_of_a_range_keeps_its_line_breaks_and_drops_trailing_space() {
        val text = page("hello world", "again")
        assertThat(PdfTextSelection.textOf(text, PdfTextRange(0, 10))).isEqualTo("hello world")
        assertThat(PdfTextSelection.textOf(text, PdfTextRange(0, 12))).isEqualTo("hello world\na")
        assertThat(PdfTextSelection.textOf(text, PdfTextRange(5, 5))).isEqualTo("")
    }

    @Test
    fun a_range_past_the_end_of_the_page_reads_to_the_end() {
        assertThat(PdfTextSelection.textOf(page("ab"), PdfTextRange(0, 99))).isEqualTo("ab")
    }

    @Test
    fun a_range_on_one_line_is_one_rectangle() {
        val rects = PdfTextSelection.rectsOf(page("hello"), PdfTextRange(1, 3))
        assertThat(rects).containsExactly(PdfRect(10f, 0f, 40f, 10f))
    }

    @Test
    fun a_range_across_two_lines_is_one_rectangle_per_line() {
        val rects = PdfTextSelection.rectsOf(page("ab", "cd"), PdfTextRange(0, 4))
        assertThat(rects).containsExactly(PdfRect(0f, 0f, 20f, 10f), PdfRect(0f, 12f, 20f, 22f)).inOrder()
    }

    @Test
    fun a_range_of_spaces_and_breaks_draws_nothing_it_cannot_see() {
        assertThat(PdfTextSelection.rectsOf(page("a", ""), PdfTextRange(1, 2))).isEmpty()
    }

    @Test
    fun a_word_on_a_wrapped_line_is_one_rectangle_when_no_line_break_separates_it() {
        // Two characters on the same baseline, the second far to the right, read as one line.
        val text = PdfPageText(intArrayOf(65, 66, 10), floatArrayOf(0f, 0f, 10f, 10f, 30f, 0f, 40f, 10f, 0f, 0f, 0f, 0f))
        assertThat(PdfTextSelection.rectsOf(text, PdfTextRange(0, 1))).containsExactly(PdfRect(0f, 0f, 40f, 10f))
    }

    @Test
    fun a_range_is_the_two_indices_in_order_whichever_way_they_were_given() {
        assertThat(PdfTextSelection.between(5, 2)).isEqualTo(PdfTextRange(2, 5))
        assertThat(PdfTextSelection.between(3, 3).size).isEqualTo(1)
    }

    @Test
    fun a_range_that_runs_backwards_is_refused() {
        val failure = runCatching { PdfTextRange(4, 2) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }
}
