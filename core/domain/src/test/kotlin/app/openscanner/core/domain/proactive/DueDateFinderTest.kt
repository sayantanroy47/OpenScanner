// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.ocrPage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class DueDateFinderTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val today = LocalDate.of(2026, 10, 17)

    private fun page(vararg lines: String, index: Int = 0): ExtractionPage {
        val ocr = ocrPage(*lines.map { it to 0.04f }.toTypedArray())
        return ExtractionPage("p$index", index, ocr)
    }

    private fun find(vararg pages: ExtractionPage, locale: Locale = gb) =
        DueDateFinder.find(pages.toList(), locale, today)

    // ------------------------------------------------------------------ each kind of line

    @Test
    fun a_payment_due_line_gives_a_due_date() {
        val found = find(page("Payment due 17.10.2026"))

        assertThat(found).hasSize(1)
        assertThat(found.single().kind).isEqualTo(DueKind.DUE)
        assertThat(found.single().date).isEqualTo(LocalDate.of(2026, 10, 17))
        assertThat(found.single().literal).isEqualTo("17.10.2026")
    }

    @Test
    fun a_valid_until_line_gives_an_expiry() {
        val found = find(page("Valid until 3 Nov 2027"))

        assertThat(found.single().kind).isEqualTo(DueKind.EXPIRY)
        assertThat(found.single().date).isEqualTo(LocalDate.of(2027, 11, 3))
    }

    @Test
    fun an_appointment_line_gives_an_appointment() {
        val found = find(page("Appointment: 9 May 2027"))

        assertThat(found.single().kind).isEqualTo(DueKind.APPOINTMENT)
        assertThat(found.single().date).isEqualTo(LocalDate.of(2027, 5, 9))
    }

    @Test
    fun a_renewal_line_gives_a_renewal() {
        val found = find(page("Renewal date 01/02/2027"))

        assertThat(found.single().kind).isEqualTo(DueKind.RENEWAL)
        assertThat(found.single().date).isEqualTo(LocalDate.of(2027, 2, 1))
    }

    @Test
    fun an_expiry_word_wins_over_due_when_both_are_on_the_line() {
        val found = find(page("Expires, payment due 17.10.2026"))

        assertThat(found.single().kind).isEqualTo(DueKind.EXPIRY)
    }

    @Test
    fun a_date_on_a_line_with_no_kind_word_is_not_a_due_date() {
        assertThat(find(page("Invoice date 17.10.2026"))).isEmpty()
    }

    @Test
    fun an_invoice_date_beside_a_due_date_on_one_line_is_not_a_due_date() {
        val found = find(page("Invoice date: 05.10.2026 Due date: 04.11.2026"))

        assertThat(found.map { it.date }).containsExactly(LocalDate.of(2026, 11, 4))
        assertThat(found.single().kind).isEqualTo(DueKind.DUE)
    }

    @Test
    fun a_kind_word_before_one_date_does_not_make_the_next_date_on_the_line_that_kind() {
        val found = find(page("Valid until 01.01.2030, issued 01.01.2020"))

        assertThat(found.map { it.date }).containsExactly(LocalDate.of(2030, 1, 1))
    }

    @Test
    fun a_line_about_a_birth_is_never_a_due_date() {
        assertThat(find(page("Born 12.03.1980, payment due 17.10.2026"))).isEmpty()
        assertThat(find(page("Date of birth: 12 March 1980 valid until 2030"))).isEmpty()
    }

    @Test
    fun a_german_line_is_read_in_german() {
        val de = Locale.forLanguageTag("de-DE")
        val found = find(page("Fällig bis 17.10.2026"), locale = de)

        assertThat(found.single().kind).isEqualTo(DueKind.DUE)
        assertThat(found.single().date).isEqualTo(LocalDate.of(2026, 10, 17))
    }

    // ------------------------------------------------------------------ confidence and the threshold

    @Test
    fun a_word_before_the_date_gives_more_confidence_than_one_after_it() {
        val before = find(page("Due 17.10.2026")).single().confidence
        val after = find(page("17.10.2026 is the due date")).single().confidence

        assertThat(before).isGreaterThan(after)
    }

    @Test
    fun a_later_page_gives_slightly_less_confidence_than_the_first() {
        val first = find(page("Due 17.10.2026", index = 0)).single().confidence
        val second = find(page("Due 17.10.2026", index = 1)).single().confidence

        assertThat(second).isLessThan(first)
        assertThat(second).isAtLeast(DueDateFinder.MIN_CONFIDENCE)
    }

    @Test
    fun every_candidate_is_at_least_the_minimum_confidence_and_at_most_one() {
        val found = find(page("Due 17.10.2026", "Valid until 2027-01-01", index = 0), page("Due 18.10.2026", index = 1))

        assertThat(found).isNotEmpty()
        found.forEach { candidate ->
            assertThat(candidate.confidence).isAtLeast(DueDateFinder.MIN_CONFIDENCE)
            assertThat(candidate.confidence).isAtMost(1f)
        }
    }

    // ------------------------------------------------------------------ the shape of the result

    @Test
    fun the_same_kind_and_date_on_two_lines_is_one_candidate_with_the_better_reading() {
        val found = find(page("Due 17.10.2026", "payment due 17.10.2026 today"))

        assertThat(found).hasSize(1)
    }

    @Test
    fun the_same_date_for_two_kinds_is_two_candidates() {
        val found = find(page("Due 17.10.2026", "Valid until 17.10.2026"))

        assertThat(found.map { it.kind }).containsExactly(DueKind.DUE, DueKind.EXPIRY)
    }

    @Test
    fun candidates_come_back_in_date_order() {
        val found = find(page("Valid until 2027-05-01", "Due 17.10.2026", "Renewal 1 Mar 2027"))

        assertThat(found.map { it.date }).isInOrder()
    }

    @Test
    fun a_past_date_is_still_found_because_the_screen_decides_whether_a_reminder_can_fire() {
        val found = find(page("Due 2.1.2020"))

        assertThat(found.single().date).isEqualTo(LocalDate.of(2020, 1, 2))
    }

    @Test
    fun a_date_too_far_ahead_is_rejected_by_the_date_reader() {
        assertThat(find(page("Due 1.1.2045"))).isEmpty()
    }

    @Test
    fun an_impossible_date_is_rejected() {
        assertThat(find(page("Due 31.02.2026"))).isEmpty()
    }

    @Test
    fun a_page_with_no_text_gives_nothing() {
        assertThat(DueDateFinder.find(emptyList(), gb, today)).isEmpty()
        assertThat(find(page(""))).isEmpty()
    }

    @Test
    fun an_expiry_line_in_capitals_with_an_umlaut_gives_a_due_date() {
        val found = find(page("GÜLTIG BIS 17.10.2027"))

        assertThat(found).hasSize(1)
        assertThat(found.single().kind).isEqualTo(DueKind.EXPIRY)
    }
}
