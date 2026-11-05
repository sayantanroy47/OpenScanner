// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Page label formatting and ranges (M3 5.2, FR-PDF-022): what the reader prints on each page. */
class PageLabelsTest {
    @Test
    fun decimal_numbers_are_written_as_they_are() {
        assertThat(PageLabels.format(PageLabelStyle.DECIMAL, 1)).isEqualTo("1")
        assertThat(PageLabels.format(PageLabelStyle.DECIMAL, 128)).isEqualTo("128")
    }

    @Test
    fun roman_numerals_follow_the_subtractive_rules_in_both_cases() {
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_LOWER, 1)).isEqualTo("i")
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_LOWER, 4)).isEqualTo("iv")
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_UPPER, 9)).isEqualTo("IX")
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_UPPER, 14)).isEqualTo("XIV")
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_UPPER, 40)).isEqualTo("XL")
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_UPPER, 1999)).isEqualTo("MCMXCIX")
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_LOWER, 3999)).isEqualTo("mmmcmxcix")
    }

    @Test
    fun a_number_past_the_roman_range_falls_back_to_decimal() {
        assertThat(PageLabels.format(PageLabelStyle.ROMAN_LOWER, 4000)).isEqualTo("4000")
    }

    @Test
    fun letters_run_a_to_z_then_repeat_the_letter_on_each_turn() {
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 1)).isEqualTo("A")
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 26)).isEqualTo("Z")
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 27)).isEqualTo("AA")
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 28)).isEqualTo("BB")
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 53)).isEqualTo("AAA")
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_LOWER, 3)).isEqualTo("c")
    }

    @Test
    fun the_none_style_writes_no_number_at_all() {
        assertThat(PageLabels.format(PageLabelStyle.NONE, 5)).isEqualTo("")
    }

    @Test
    fun a_page_label_is_the_prefix_and_the_number_counted_from_its_range_start() {
        val ranges = listOf(
            PageLabelRange(0, PageLabelStyle.ROMAN_LOWER),
            PageLabelRange(3, PageLabelStyle.DECIMAL, firstNumber = 1),
            PageLabelRange(6, PageLabelStyle.ALPHA_UPPER, prefix = "Appendix "),
        )

        assertThat(PageLabels.labelOf(0, ranges)).isEqualTo("i")
        assertThat(PageLabels.labelOf(2, ranges)).isEqualTo("iii")
        assertThat(PageLabels.labelOf(3, ranges)).isEqualTo("1")
        assertThat(PageLabels.labelOf(5, ranges)).isEqualTo("3")
        assertThat(PageLabels.labelOf(6, ranges)).isEqualTo("Appendix A")
        assertThat(PageLabels.labelOf(8, ranges)).isEqualTo("Appendix C")
    }

    @Test
    fun the_first_number_of_a_range_sets_where_it_starts() {
        val ranges = listOf(PageLabelRange(0, PageLabelStyle.DECIMAL, firstNumber = 5))

        assertThat(PageLabels.labelOf(2, ranges)).isEqualTo("7")
    }

    @Test
    fun a_document_with_no_ranges_is_numbered_from_one() {
        assertThat(PageLabels.labelOf(0, emptyList())).isEqualTo("1")
        assertThat(PageLabels.labelOf(9, emptyList())).isEqualTo("10")
    }

    @Test
    fun normalising_drops_ranges_past_the_end_keeps_the_last_of_two_on_one_page_and_adds_page_zero() {
        val normal = PageLabels.normalise(
            listOf(
                PageLabelRange(3, PageLabelStyle.ROMAN_LOWER),
                PageLabelRange(3, PageLabelStyle.ALPHA_LOWER),
                PageLabelRange(40, PageLabelStyle.DECIMAL),
            ),
            pageCount = 10,
        )

        assertThat(normal.map { it.startPage }).containsExactly(0, 3).inOrder()
        assertThat(normal.first().style).isEqualTo(PageLabelStyle.DECIMAL)
        assertThat(normal.last().style).isEqualTo(PageLabelStyle.ALPHA_LOWER)
    }

    @Test
    fun the_labels_of_a_whole_document_are_listed_in_page_order() {
        val labels = PageLabels.labels(
            pageCount = 6,
            ranges = listOf(PageLabelRange(2, PageLabelStyle.ROMAN_UPPER, prefix = "p")),
        )

        assertThat(labels).containsExactly("1", "2", "pI", "pII", "pIII", "pIV").inOrder()
    }

    @Test
    fun a_range_must_start_on_a_real_page_and_number_from_one() {
        assertThat(runCatching { PageLabelRange(-1, PageLabelStyle.DECIMAL) }.isFailure).isTrue()
        assertThat(runCatching { PageLabelRange(0, PageLabelStyle.DECIMAL, firstNumber = 0) }.isFailure).isTrue()
    }

    @Test
    fun an_unknown_style_code_reads_as_decimal() {
        assertThat(PageLabelStyle.fromCode('r'.code)).isEqualTo(PageLabelStyle.ROMAN_LOWER)
        assertThat(PageLabelStyle.fromCode(99)).isEqualTo(PageLabelStyle.DECIMAL)
    }

    @Test
    fun a_file_numbering_from_near_the_largest_number_does_not_wrap_or_spell_millions_of_letters() {
        val ranges = listOf(PageLabelRange(0, PageLabelStyle.ALPHA_UPPER, firstNumber = Int.MAX_VALUE - 1))
        assertThat(PageLabels.labelOf(5, ranges)).isEqualTo((Int.MAX_VALUE.toLong() + 4).toString())
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 1_000_000)).isEqualTo("1000000")
        assertThat(PageLabels.format(PageLabelStyle.ALPHA_UPPER, 27)).isEqualTo("AA")
    }
}
