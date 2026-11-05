// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.ocrPage
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ActionItemFinderTest {
    private fun page(vararg lines: String, index: Int = 0): ExtractionPage =
        ExtractionPage("p$index", index, ocrPage(*lines.map { it to 0.04f }.toTypedArray()))

    private fun find(vararg pages: ExtractionPage) = ActionItemFinder.find(pages.toList())

    private fun kindOf(line: String) = find(page(line)).single().kind

    // ------------------------------------------------------------------ the date a request is for (A3-016)

    @Test
    fun a_reply_by_a_date_carries_that_date_on_the_request_not_as_a_due_date() {
        val found = find(page("Please reply by 5 November 2026")).single()

        assertThat(found.kind).isEqualTo(ActionKind.REPLY)
        assertThat(found.byDate).isEqualTo(java.time.LocalDate.of(2026, 11, 5))
    }

    @Test
    fun return_by_a_date_is_a_return_request_with_that_date() {
        val found = find(page("Return by 12 March 2027")).single()

        assertThat(found.kind).isEqualTo(ActionKind.RETURN)
        assertThat(found.byDate).isEqualTo(java.time.LocalDate.of(2027, 3, 12))
    }

    @Test
    fun a_request_with_no_by_date_has_none() {
        assertThat(find(page("Please reply to the letter above")).single().byDate).isNull()
    }

    @Test
    fun a_date_further_along_the_line_is_not_taken_as_the_deadline() {
        assertThat(find(page("Please reply to the office, closed on 5 November 2026")).single().byDate).isNull()
    }

    // ------------------------------------------------------------------ each language

    @Test
    fun an_english_request_to_sign_and_return_is_a_sign_action_with_its_line_as_the_literal() {
        val found = find(page("Please sign and return the enclosed form"))

        assertThat(found).hasSize(1)
        assertThat(found.single().kind).isEqualTo(ActionKind.SIGN)
        assertThat(found.single().literal).isEqualTo("Please sign and return the enclosed form")
    }

    @Test
    fun a_german_request_to_pay_is_a_pay_action() {
        assertThat(kindOf("Bitte überweisen Sie den Betrag bis Freitag")).isEqualTo(ActionKind.PAY)
    }

    @Test
    fun a_german_request_to_sign_is_a_sign_action() {
        assertThat(kindOf("Bitte unterschreiben Sie das Formular")).isEqualTo(ActionKind.SIGN)
    }

    @Test
    fun a_french_request_to_reply_is_a_reply_action() {
        assertThat(kindOf("Merci de répondre avant le 5 novembre")).isEqualTo(ActionKind.REPLY)
    }

    @Test
    fun a_spanish_request_to_pay_is_a_pay_action() {
        assertThat(kindOf("Por favor pague antes del viernes")).isEqualTo(ActionKind.PAY)
    }

    @Test
    fun the_other_kinds_are_read_too() {
        assertThat(kindOf("Please return this form")).isEqualTo(ActionKind.RETURN)
        assertThat(kindOf("Bring this letter to your appointment")).isEqualTo(ActionKind.BRING)
        assertThat(kindOf("Call us to confirm the visit")).isEqualTo(ActionKind.CALL)
        assertThat(kindOf("Please confirm your email address")).isEqualTo(ActionKind.CONFIRM)
        assertThat(kindOf("Please reply by Friday")).isEqualTo(ActionKind.REPLY)
    }

    @Test
    fun when_two_kinds_are_on_one_line_the_first_in_order_is_the_kind() {
        // "please pay" and "call us" are both here; a payment is what the person must do first.
        assertThat(kindOf("Please pay, or call us to talk it over")).isEqualTo(ActionKind.PAY)
    }

    // ------------------------------------------------------------------ no false readings

    @Test
    fun an_ordinary_line_with_no_request_gives_nothing() {
        assertThat(find(page("Invoice total 120,00 EUR", "Thank you for your order"))).isEmpty()
    }

    @Test
    fun a_dated_line_with_no_request_is_a_date_and_not_an_action() {
        assertThat(find(page("Payment due 17.10.2026"))).isEmpty()
    }

    @Test
    fun a_line_too_short_to_be_a_request_is_not_read() {
        assertThat(find(page("Sign"))).isEmpty()
    }

    // ------------------------------------------------------------------ grounding

    @Test
    fun a_word_with_no_place_on_the_page_cannot_make_up_a_request() {
        val lines = listOf(
            OcrLine(
                listOf(
                    OcrWord(text = "Please", corners = boxed(0.05f, 0.1f, 0.2f, 0.14f), confidence = 0.9f),
                    // The word "sign" was recognised with no box: it is not on the page where anyone can see it.
                    OcrWord(text = "sign", corners = emptyList(), confidence = 0.9f),
                ),
            ),
        )
        val page = ExtractionPage("p0", 0, OcrPageResult("p0", lines, "en", "test", "1"))

        assertThat(ActionItemFinder.find(listOf(page))).isEmpty()
    }

    // ------------------------------------------------------------------ confidence, pages and shape

    @Test
    fun a_request_that_leads_its_line_is_more_confident_than_one_in_the_middle() {
        val leading = find(page("Please sign the form")).single().confidence
        val inside = find(page("We ask that you please sign the form")).single().confidence

        assertThat(leading).isGreaterThan(inside)
    }

    @Test
    fun a_request_on_a_later_page_is_a_little_less_confident_and_still_kept() {
        val first = find(page("Please sign the form", index = 0)).single().confidence
        val later = find(page("Please sign the form", index = 1)).single().confidence

        assertThat(later).isLessThan(first)
        assertThat(later).isAtLeast(ActionItemFinder.MIN_CONFIDENCE)
    }

    @Test
    fun the_same_line_on_two_pages_is_one_action_with_the_better_reading() {
        val found = find(page("Please sign the form", index = 1), page("Please sign the form", index = 0))

        assertThat(found).hasSize(1)
        assertThat(found.single().pageIndex).isEqualTo(0)
    }

    @Test
    fun requests_with_different_spacing_and_case_have_the_same_key() {
        val one = find(page("Please sign the form")).single().itemKey
        val two = find(page("please   SIGN the form.")).single().itemKey

        assertThat(one).isEqualTo(two)
    }

    @Test
    fun a_long_line_is_cut_for_its_literal_so_a_paragraph_is_not_carried_whole() {
        val long = "Please sign " + "the enclosed form and the schedule ".repeat(10)

        val literal = find(page(long)).single().literal

        assertThat(literal.length).isAtMost(ActionItemFinder.MAX_LITERAL)
        assertThat(literal).startsWith("Please sign")
    }

    @Test
    fun actions_come_back_in_the_order_they_first_appear_on_the_pages() {
        val found = find(page("Please reply by Friday", "Call us to confirm the visit"))

        assertThat(found.map { it.kind }).containsExactly(ActionKind.REPLY, ActionKind.CALL).inOrder()
    }

    private fun boxed(left: Float, top: Float, right: Float, bottom: Float) = listOf(
        app.openscanner.core.model.Point(left, top),
        app.openscanner.core.model.Point(right, top),
        app.openscanner.core.model.Point(right, bottom),
        app.openscanner.core.model.Point(left, bottom),
    )

    @Test
    fun a_request_in_capitals_with_accents_is_still_found() {
        assertThat(kindOf("BITTE ÜBERWEISEN SIE DEN BETRAG")).isEqualTo(ActionKind.PAY)
    }
}
