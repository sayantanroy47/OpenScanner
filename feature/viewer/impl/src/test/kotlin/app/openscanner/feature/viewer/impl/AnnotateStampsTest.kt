// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class AnnotateStampsTest {
    private val context = StampContext(
        date = LocalDate.of(2026, 10, 7),
        time = LocalTime.of(9, 5),
        author = "  Asha Rao  ",
        page = 2,
    )

    @Test
    fun the_standard_stamps_are_the_specification_names_and_no_others() {
        assertThat(StampCatalogue.standard).containsExactly(
            "Approved", "NotApproved", "Confidential", "Draft", "Final", "Experimental", "Expired", "Sold",
            "ForComment", "ForPublicRelease", "NotForPublicRelease", "Departmental", "AsIs", "TopSecret",
        ).inOrder()
        assertThat(StampCatalogue.isStandard("Approved")).isTrue()
        assertThat(StampCatalogue.isStandard("Paid")).isFalse()
        assertThat(StampCatalogue.isStandard("approved")).isFalse()
    }

    @Test
    fun paid_and_sign_here_are_starter_custom_stamps_not_standard_ones() {
        assertThat(StampCatalogue.starterText).containsExactly("Paid", "Sign here").inOrder()
        StampCatalogue.starterText.forEach { assertThat(StampCatalogue.isStandard(it)).isFalse() }
    }

    @Test
    fun the_date_token_is_the_day_in_iso_form_with_leading_zeros() {
        assertThat(DynamicStamp.expand("{date}", context)).isEqualTo("2026-10-07")
    }

    @Test
    fun the_time_token_is_twenty_four_hour_with_leading_zeros() {
        assertThat(DynamicStamp.expand("{time}", context)).isEqualTo("09:05")
    }

    @Test
    fun the_datetime_token_is_the_date_then_the_time() {
        assertThat(DynamicStamp.expand("{datetime}", context)).isEqualTo("2026-10-07 09:05")
    }

    @Test
    fun the_author_token_is_the_trimmed_reviewer_name() {
        assertThat(DynamicStamp.expand("By {author}", context)).isEqualTo("By Asha Rao")
    }

    @Test
    fun an_empty_author_leaves_the_author_token_empty_not_the_braces() {
        val anonymous = context.copy(author = "   ")
        assertThat(DynamicStamp.expand("[{author}]", anonymous)).isEqualTo("[]")
    }

    @Test
    fun the_page_token_counts_pages_from_one() {
        assertThat(DynamicStamp.expand("Page {page}", context)).isEqualTo("Page 3")
        assertThat(DynamicStamp.expand("Page {page}", context.copy(page = 0))).isEqualTo("Page 1")
    }

    @Test
    fun several_tokens_in_one_template_are_all_filled() {
        val template = "{author} {date} {time} p{page}"
        assertThat(DynamicStamp.expand(template, context)).isEqualTo("Asha Rao 2026-10-07 09:05 p3")
    }

    @Test
    fun an_unknown_token_stays_as_it_was_typed() {
        assertThat(DynamicStamp.expand("Ref {number} on {date}", context)).isEqualTo("Ref {number} on 2026-10-07")
    }

    @Test
    fun a_template_with_no_tokens_is_unchanged() {
        assertThat(DynamicStamp.expand("Approved for release", context)).isEqualTo("Approved for release")
    }

    @Test
    fun a_token_is_matched_only_in_its_exact_form() {
        assertThat(DynamicStamp.expand("{Date} {dates} {date}", context)).isEqualTo("{Date} {dates} 2026-10-07")
    }

    @Test
    fun the_tokens_the_library_offers_are_the_ones_expansion_knows() {
        val expanded = DynamicStamp.tokens.map { DynamicStamp.expand("{$it}", context) }
        expanded.forEach { assertThat(it).doesNotContain("{") }
    }

    @Test
    fun a_date_at_the_turn_of_the_year_keeps_its_four_digit_year() {
        val newYear = context.copy(date = LocalDate.of(2027, 1, 1), time = LocalTime.MIDNIGHT)
        assertThat(DynamicStamp.expand("{datetime}", newYear)).isEqualTo("2027-01-01 00:00")
    }
}
