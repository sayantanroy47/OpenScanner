// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageNumbersTest {
    private fun numbered(current: Int, total: Int?) = PageNumber(current, total)

    // ------------------------------------------------------------------ reading a page's number

    @Test
    fun page_of_is_read_as_the_number_and_the_total() {
        assertThat(PageNumbers.readFrom("Terms apply.\nPage 3 of 5")).isEqualTo(numbered(3, 5))
    }

    @Test
    fun the_german_and_french_forms_are_read() {
        assertThat(PageNumbers.readFrom("Seite 2 von 4")).isEqualTo(numbered(2, 4))
        assertThat(PageNumbers.readFrom("Page 1 de 3")).isEqualTo(numbered(1, 3))
    }

    @Test
    fun an_abbreviated_slash_form_after_the_label_is_read() {
        assertThat(PageNumbers.readFrom("p. 1/3 of the schedule")).isEqualTo(numbered(1, 3))
    }

    @Test
    fun a_bare_footer_fraction_is_read_only_from_the_last_lines() {
        assertThat(PageNumbers.readFrom("Lines of the letter\nand more\n2/5")).isEqualTo(numbered(2, 5))
    }

    @Test
    fun a_fraction_in_the_body_is_not_a_page_number() {
        assertThat(PageNumbers.readFrom("Due 12/31 for the first term\nThe rest of the letter\nSee you soon")).isNull()
    }

    @Test
    fun a_label_in_the_body_is_a_reference_to_another_page_and_the_footer_number_is_read() {
        val text = "Lines of the letter one\nlines of the letter two\nlines of the letter three\nas set out on page 5\n" +
            "more text\nmore text\nmore text\nPage 2"

        assertThat(PageNumbers.readFrom(text)).isEqualTo(numbered(2, null))
    }

    @Test
    fun a_label_with_no_total_gives_the_number_without_a_total() {
        assertThat(PageNumbers.readFrom("Page 4")).isEqualTo(numbered(4, null))
    }

    @Test
    fun a_page_that_says_page_seven_of_five_is_misread_and_says_nothing() {
        assertThat(PageNumbers.readFrom("Page 7 of 5")).isNull()
    }

    @Test
    fun the_largest_total_a_page_can_claim_is_read_and_a_longer_one_is_not_a_total() {
        assertThat(PageNumbers.readFrom("Page 1 of ${PageNumbers.MAX_PAGES}")).isEqualTo(numbered(1, PageNumbers.MAX_PAGES))
        // Four digits are not a page count the reader takes: the total is the first one to three digits, so `1 of 1000`
        // reads as the bare label, page one, with no total.
        assertThat(PageNumbers.readFrom("Page 1 of 1000")).isEqualTo(numbered(1, null))
    }

    @Test
    fun a_page_with_no_number_gives_null() {
        assertThat(PageNumbers.readFrom("Thank you for your order.")).isNull()
        assertThat(PageNumbers.readFrom("")).isNull()
    }

    // ------------------------------------------------------------------ the set of numbers

    @Test
    fun a_gap_in_the_numbers_is_a_missing_page() {
        val report = PageNumbers.check(listOf(numbered(1, 4), numbered(2, 4), numbered(4, 4)))

        assertThat(report.missing).containsExactly(3)
        assertThat(report.expectedTotal).isEqualTo(4)
        assertThat(report.numbered).isEqualTo(3)
        assertThat(report.hasWarnings).isTrue()
    }

    @Test
    fun without_a_total_the_gaps_between_the_lowest_and_highest_number_are_missing() {
        val report = PageNumbers.check(listOf(numbered(1, null), numbered(2, null), numbered(4, null)))

        assertThat(report.expectedTotal).isNull()
        assertThat(report.missing).containsExactly(3)
    }

    @Test
    fun a_total_bigger_than_the_pages_read_makes_the_rest_missing() {
        val report = PageNumbers.check(listOf(numbered(1, 5), numbered(2, 5)))

        assertThat(report.missing).containsExactly(3, 4, 5).inOrder()
    }

    @Test
    fun a_number_on_two_pages_is_a_duplicate() {
        val report = PageNumbers.check(listOf(numbered(1, 3), numbered(2, 3), numbered(2, 3)))

        assertThat(report.duplicated).containsExactly(2)
        assertThat(report.missing).containsExactly(3)
    }

    @Test
    fun a_complete_set_has_no_warnings() {
        val report = PageNumbers.check(listOf(numbered(1, 3), numbered(2, 3), numbered(3, 3)))

        assertThat(report.missing).isEmpty()
        assertThat(report.duplicated).isEmpty()
        assertThat(report.hasWarnings).isFalse()
    }

    @Test
    fun one_numbered_page_is_too_few_to_say_anything_about_the_others() {
        val report = PageNumbers.check(listOf(numbered(1, 3), null, null))

        assertThat(report.numbered).isEqualTo(1)
        assertThat(report.missing).isEmpty()
        assertThat(report.expectedTotal).isEqualTo(3)
    }

    @Test
    fun unnumbered_pages_between_numbered_ones_do_not_count_as_missing() {
        val report = PageNumbers.check(listOf(null, numbered(1, 2), numbered(2, 2)))

        assertThat(report.missing).isEmpty()
        assertThat(report.numbered).isEqualTo(2)
    }

    @Test
    fun the_total_most_pages_agree_on_wins() {
        val report = PageNumbers.check(
            listOf(numbered(1, 3), numbered(2, 3), numbered(1, 9)),
        )

        assertThat(report.expectedTotal).isEqualTo(3)
    }

    @Test
    fun an_empty_set_has_nothing_to_report() {
        val report = PageNumbers.check(emptyList())

        assertThat(report).isEqualTo(PageSetReport.NONE)
    }
}
