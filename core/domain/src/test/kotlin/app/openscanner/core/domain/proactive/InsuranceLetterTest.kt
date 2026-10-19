// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.ocrPage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/**
 * The insurance letter the emulator test reads (M6 6.3), line for line as PP-OCRv5 recorded it on the device. Its Details sheet
 * showed no proactive chips; these are what it has to offer.
 */
class InsuranceLetterTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val today = LocalDate.of(2026, 10, 18)

    private val lines = listOf(
        "Northwind Insurance AG",
        "Hauptstrasse 5, 10115 Berlin",
        "Berlin, 3 October 2026",
        "Policy renewal notice",
        "Dear Ms. Example,",
        "your home insurance policy HP-778812 renews on 1 December 2026.",
        "The yearly premium is EUR 412.80, due by 15 November 2026.",
        "Please call us on +49 30 1234567 or write to service@northwind.example.",
        "Kind regards,",
        "Northwind Insurance AG",
    )

    private val text = lines.joinToString("\n")

    @Test
    fun the_letter_offers_its_phone_number_e_mail_amount_address_and_dates() {
        val found = EntityFinder.find(text, pageIndex = 0, locale = gb, today = today)

        assertThat(found.filter { it.kind == EntityKind.PHONE }.map { it.value }).containsExactly("+49301234567")
        assertThat(found.filter { it.kind == EntityKind.EMAIL }.map { it.value }).containsExactly("service@northwind.example")
        assertThat(found.filter { it.kind == EntityKind.AMOUNT }.map { it.text }).containsExactly("EUR 412.80")
        assertThat(found.filter { it.kind == EntityKind.ADDRESS }.map { it.text }).containsExactly("Hauptstrasse 5")
        assertThat(found.filter { it.kind == EntityKind.DATE }.map { it.value })
            .containsExactly("2026-10-03", "2026-12-01", "2026-11-15").inOrder()
    }

    @Test
    fun the_renewal_and_the_payment_are_due_dates() {
        val page = ExtractionPage("p0", 0, ocrPage(*lines.map { it to 0.03f }.toTypedArray()))

        val due = DueDateFinder.find(listOf(page), gb, today)

        assertThat(due.map { it.kind to it.date }).containsExactly(
            DueKind.DUE to LocalDate.of(2026, 11, 15),
            DueKind.RENEWAL to LocalDate.of(2026, 12, 1),
        ).inOrder()
    }

    @Test
    fun a_currency_code_ending_one_line_and_a_number_starting_the_next_are_not_one_amount() {
        val found = EntityFinder.find("TOTAL\nEUR\n14\nPaid by card", pageIndex = 0, locale = gb, today = today)

        assertThat(found.filter { it.kind == EntityKind.AMOUNT }).isEmpty()
    }

    @Test
    fun a_line_of_prices_is_not_a_phone_number() {
        val found = EntityFinder.find("Printer paper A4 (box) 2 24.90 49.80", pageIndex = 0, locale = gb, today = today)

        assertThat(found.filter { it.kind == EntityKind.PHONE }).isEmpty()
    }
}
