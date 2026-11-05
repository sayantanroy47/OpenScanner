// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadCheck
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A12c-117: a text subtotal or tax that joins an embedded total is checked against it once more. */
class FinancialOverlayTest {
    private fun amount(minor: Long) = ReadAmount(minor = minor, confidence = 0.9f, literal = minor.toString())

    private val textRead = FinancialRead(
        source = FinancialSource.OCR,
        subtotal = amount(1000),
        tax = amount(190),
        total = amount(1190),
    )

    @Test
    fun a_text_subtotal_and_tax_beside_an_embedded_total_are_checked_against_it() {
        val embedded = FinancialRead(source = FinancialSource.UPI, total = amount(1190))

        val merged = FinancialOverlay.merge(textRead, embedded)

        assertThat(merged.checks.first { it.rule == CheckRule.TOTAL_ADDS_UP }.passed).isTrue()
        assertThat(merged.flagged).isFalse()
    }

    @Test
    fun a_text_tax_that_does_not_add_up_to_the_embedded_total_is_flagged_and_not_corrected() {
        val embedded = FinancialRead(source = FinancialSource.UPI, total = amount(1190))
        val textWrongTax = textRead.copy(tax = amount(100))

        val merged = FinancialOverlay.merge(textWrongTax, embedded)

        assertThat(merged.tax?.minor).isEqualTo(100L)
        assertThat(merged.total?.minor).isEqualTo(1190L)
        assertThat(merged.checks.first { it.rule == CheckRule.TOTAL_ADDS_UP }.passed).isFalse()
        assertThat(merged.flagged).isTrue()
    }

    @Test
    fun an_embedded_read_with_its_own_numbers_keeps_its_own_checks() {
        val embedded = FinancialRead(
            source = FinancialSource.E_INVOICE,
            subtotal = amount(500),
            tax = amount(95),
            total = amount(595),
            checks = listOf(ReadCheck(CheckRule.TOTAL_ADDS_UP, passed = true)),
        )

        val merged = FinancialOverlay.merge(textRead, embedded)

        assertThat(merged.subtotal?.minor).isEqualTo(500L)
        assertThat(merged.checks).containsExactly(ReadCheck(CheckRule.TOTAL_ADDS_UP, passed = true))
    }
}
