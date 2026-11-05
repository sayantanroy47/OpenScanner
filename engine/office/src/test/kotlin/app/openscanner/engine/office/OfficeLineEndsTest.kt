// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A word split across a line end is made whole in every text output (A5-014), and a number of identifier length stays text (A5-017). */
class OfficeLineEndsTest {
    @Test
    fun a_hyphen_that_splits_a_word_is_dropped_when_the_next_line_goes_on_in_lower_case() {
        assertThat(OfficeText.joinLines(listOf("This is a docu-", "ment about pages."))).isEqualTo("This is a document about pages.")
    }

    @Test
    fun a_hyphen_before_a_capital_or_a_digit_is_kept_as_written() {
        assertThat(OfficeText.joinLines(listOf("Well-", "Known man."))).isEqualTo("Well- Known man.")
        assertThat(OfficeText.joinLines(listOf("Plan 2-", "3 years."))).isEqualTo("Plan 2- 3 years.")
    }

    @Test
    fun a_line_that_ends_in_a_space_or_a_dash_after_a_space_is_not_joined() {
        assertThat(OfficeText.joinLines(listOf("a -", "b"))).isEqualTo("a - b")
        assertThat(OfficeText.joinsToNext("word", "more")).isFalse()
    }

    @Test
    fun a_soft_hyphen_at_a_line_end_joins_the_word_too() {
        assertThat(OfficeText.joinLines(listOf("docu­", "ment"))).isEqualTo("document")
    }

    @Test
    fun the_runs_of_a_block_join_the_split_word_and_keep_the_bold_of_each_line() {
        val block = Fixtures.block(
            BlockKind.PARAGRAPH,
            Fixtures.line("The docu-", 0f, 0f, 1f, 0.1f, bold = true),
            Fixtures.line("ment is here.", 0f, 0.1f, 1f, 0.2f),
        )
        val runs = OfficeText.runs(block)
        assertThat(runs.joinToString("") { it.text }).isEqualTo("The document is here.")
        assertThat(runs.first { it.text.startsWith("The") }.bold).isTrue()
    }

    @Test
    fun the_plain_text_of_a_block_joins_the_split_word_too() {
        val block = Fixtures.block(
            BlockKind.PARAGRAPH,
            Fixtures.line("Read the docu-", 0f, 0f, 1f, 0.1f),
            Fixtures.line("ment now.", 0f, 0.1f, 1f, 0.2f),
        )
        assertThat(OfficeText.plainText(block)).isEqualTo("Read the document now.")
    }

    @Test
    fun a_list_marker_is_kept_for_a_writer_that_does_not_draw_the_list() {
        val block = Fixtures.block(
            BlockKind.LIST_ITEM,
            Fixtures.line("1. First point", 0f, 0f, 1f, 0.1f),
        )
        assertThat(OfficeText.runs(block).joinToString("") { it.text }).isEqualTo("First point")
        assertThat(OfficeText.runs(block, keepMarker = true).joinToString("") { it.text }).isEqualTo("1. First point")
    }

    @Test
    fun a_whole_number_of_twelve_digits_or_more_stays_text_so_a_barcode_is_not_shown_as_an_exponent() {
        assertThat(Cell.infer("4006381333931")).isEqualTo(Cell.Text("4006381333931"))
        assertThat(Cell.infer("123456789012")).isEqualTo(Cell.Text("123456789012"))
    }

    @Test
    fun a_shorter_number_and_a_decimal_still_become_numbers() {
        assertThat(Cell.infer("12345678901")).isEqualTo(Cell.Number(12345678901.0))
        assertThat(Cell.infer("12.5")).isEqualTo(Cell.Number(12.5))
    }
}
