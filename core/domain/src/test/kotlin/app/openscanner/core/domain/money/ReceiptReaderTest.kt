// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.Grounding
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.ReadBox
import app.openscanner.engine.ocr.OcrPageResult
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/**
 * M2 6.2-01, FR-AI-008: receipts read from their text, every value grounded, the arithmetic checked, and a field-accuracy measure over
 * a labelled corpus of receipt texts (the phase's exit bar is 90 %).
 *
 * The corpus is written for these tests: eight receipts in four languages and two number conventions. It measures the rules on texts of
 * this shape; it is not a sample of real receipts, and the report says so.
 */
class ReceiptReaderTest {
    private val today = LocalDate.of(2026, 10, 17)

    /** One labelled receipt: its lines as the recogniser gives them, its locale, and the values a correct read must give. */
    private data class Labelled(
        val id: String,
        val locale: String,
        val lines: List<String>,
        val vendor: String? = null,
        val date: String? = null,
        val currency: String? = null,
        val total: Long? = null,
        val subtotal: Long? = null,
        val tax: Long? = null,
    )

    private val corpus = listOf(
        Labelled(
            id = "uk-supermarket",
            locale = "en-GB",
            lines = listOf(
                "TESCO STORES LTD",
                "12/03/2026 14:22",
                "Milk 1L 1.45",
                "Bread 1.10",
                "Eggs 6 2.30",
                "SUBTOTAL 4.85",
                "VAT 20% 0.97",
                "TOTAL £5.82",
                "CARD PAYMENT 5.82",
            ),
            vendor = "TESCO STORES LTD",
            date = "2026-03-12",
            currency = "GBP",
            total = 582,
            subtotal = 485,
            tax = 97,
        ),
        Labelled(
            id = "de-supermarket",
            locale = "de-DE",
            lines = listOf(
                "REWE Markt GmbH",
                "Datum: 05.03.2026",
                "Brot 1,29 €",
                "Milch 1,09 €",
                "2 x Butter 1,79 €",
                "Summe 4,17 €",
                "davon MwSt 19% 0,67 €",
                "Bar 5,00 €",
                "Rückgeld 0,83 €",
            ),
            vendor = "REWE Markt GmbH",
            date = "2026-03-05",
            currency = "EUR",
            total = 417,
            tax = 67,
        ),
        Labelled(
            id = "us-diner",
            locale = "en-US",
            lines = listOf(
                "Joe's Diner",
                "Date: 10/02/2026",
                "Burger 12.00",
                "Fries 4.50",
                "Subtotal 16.50",
                "Tax 1.42",
                "Total \$17.92",
                "Thank you!",
            ),
            date = "2026-10-02",
            currency = "USD",
            total = 1792,
            subtotal = 1650,
            tax = 142,
        ),
        Labelled(
            id = "swiss-restaurant",
            locale = "de-CH",
            lines = listOf(
                "Restaurant Sonne AG",
                "Rechnung Nr. 4471",
                "23.05.2026",
                "Cordon bleu 28.50",
                "Mineral 4.20",
                "Total CHF 32.70",
                "inkl. MWST 8.1% 2.45",
            ),
            vendor = "Restaurant Sonne AG",
            date = "2026-05-23",
            currency = "CHF",
            total = 3270,
        ),
        Labelled(
            id = "us-grocery",
            locale = "en-US",
            lines = listOf(
                "CORNER MARKET INC",
                "03/14/2026",
                "TOTAL DUE 9.99",
                "CASH 10.00",
                "CHANGE 0.01",
            ),
            vendor = "CORNER MARKET INC",
            date = "2026-03-14",
            total = 999,
        ),
        Labelled(
            id = "fr-bakery",
            locale = "fr-FR",
            lines = listOf(
                "BOULANGERIE DUPONT SARL",
                "Date : 02/04/2026",
                "Baguette 2,40 €",
                "Croissant 1,10 €",
                "TOTAL TTC 3,50 €",
                "dont TVA 5,5% 0,18 €",
            ),
            vendor = "BOULANGERIE DUPONT SARL",
            date = "2026-04-02",
            currency = "EUR",
            total = 350,
            tax = 18,
        ),
        Labelled(
            id = "de-hotel",
            locale = "de-DE",
            lines = listOf(
                "Hotel Alpenblick AG",
                "Datum 01.02.2026",
                "Übernachtung 178,00 €",
                "Frühstück 12,50 €",
                "Gesamtbetrag 190,50 €",
                "MwSt 7% 12,45 €",
            ),
            vendor = "Hotel Alpenblick AG",
            date = "2026-02-01",
            currency = "EUR",
            total = 19050,
            tax = 1245,
        ),
        Labelled(
            id = "us-office",
            locale = "en-US",
            lines = listOf(
                "Office Depot LLC",
                "Date: 06/30/2026",
                "Printer Paper 1,249.00",
                "Toner 89.99",
                "Subtotal 1,338.99",
                "Sales Tax 8.25% 110.42",
                "Total USD 1,449.41",
            ),
            vendor = "Office Depot LLC",
            date = "2026-06-30",
            currency = "USD",
            total = 144941,
            subtotal = 133899,
            tax = 11042,
        ),
        Labelled(
            id = "it-pharmacy",
            locale = "it-IT",
            lines = listOf(
                "FARMACIA CENTRALE SRL",
                "Data 12/05/2026",
                "Aspirina 6,40 €",
                "Cerotti 3,10 €",
                "Totale complessivo 9,50 €",
                "di cui IVA 22% 1,71 €",
            ),
            vendor = "FARMACIA CENTRALE SRL",
            date = "2026-05-12",
            currency = "EUR",
            total = 950,
            tax = 171,
        ),
        Labelled(
            id = "es-grocery",
            locale = "es-ES",
            lines = listOf(
                "SUPERMERCADO LA PAZ S.L.",
                "Fecha: 03/06/2026",
                "Leche 0,95 €",
                "Pan 1,20 €",
                "Subtotal 2,15 €",
                "IVA 4% 0,09 €",
                "TOTAL A PAGAR 2,24 €",
            ),
            vendor = "SUPERMERCADO LA PAZ S.L.",
            date = "2026-06-03",
            currency = "EUR",
            total = 224,
            subtotal = 215,
            tax = 9,
        ),
        Labelled(
            id = "nl-grocery",
            locale = "nl-NL",
            lines = listOf(
                "Albert Heijn B.V.",
                "Datum: 04-07-2026",
                "Melk 1,15",
                "Brood 2,30",
                "Subtotaal 3,45",
                "BTW 9% 0,28",
                "Totaal € 3,73",
            ),
            vendor = "Albert Heijn B.V.",
            date = "2026-07-04",
            currency = "EUR",
            total = 373,
            subtotal = 345,
            tax = 28,
        ),
        Labelled(
            id = "pt-bakery",
            locale = "pt-BR",
            lines = listOf(
                "PADARIA SAO JOSE LTDA",
                "Data: 10/08/2026",
                "Pao 0,75",
                "Cafe 4,50",
                "IVA incluso 0,36",
                "Total a pagar R$ 5,25",
            ),
            vendor = "PADARIA SAO JOSE LTDA",
            date = "2026-08-10",
            currency = "BRL",
            total = 525,
        ),
        Labelled(
            id = "in-gst-electronics",
            locale = "en-IN",
            lines = listOf(
                "Sharma Electronics Pvt Ltd",
                "GSTIN: 07AAACS1234K1Z5",
                "Invoice No: SE/2026/0442",
                "Date: 15/10/2026",
                "Mobile Cover 499.00",
                "Charger 500.00",
                "Taxable Value 999.00",
                "CGST 9% 44.96",
                "SGST 9% 44.96",
                "Grand Total ₹ 1088.92",
            ),
            vendor = "Sharma Electronics Pvt Ltd",
            date = "2026-10-15",
            currency = "INR",
            total = 108892,
            subtotal = 99900,
            tax = 8992,
        ),
        Labelled(
            id = "hi-kirana",
            locale = "en-IN",
            lines = listOf(
                "Ganesh Kirana Store",
                "Date: 20/11/2026",
                "Atta 5kg 180.00",
                "Dal 70.00",
                "कुल राशि ₹ 250.00",
                "Cash ₹ 250.00",
            ),
            date = "2026-11-20",
            currency = "INR",
            total = 25000,
        ),
    )

    private fun pageOf(lines: List<String>): ExtractionPage {
        var top = 0.02f
        val made = lines.map { text -> ocrLine(text, top, 0.03f).also { top += 0.035f } }
        return ExtractionPage("p0", 0, OcrPageResult("p0", made, "en", "test", "1"))
    }

    private fun readOf(item: Labelled): FinancialRead =
        ReceiptReader.read(listOf(pageOf(item.lines)), Locale.forLanguageTag(item.locale), today)

    /** One scored field: its name, and whether the read gave the labelled value. */
    private data class Scored(val field: String, val correct: Boolean)

    private fun scored(item: Labelled, read: FinancialRead): List<Scored> = buildList {
        item.vendor?.let { add(Scored("${item.id}.vendor", read.vendor?.value.equals(it, ignoreCase = true))) }
        item.date?.let { add(Scored("${item.id}.date", read.date?.value == it)) }
        item.currency?.let { add(Scored("${item.id}.currency", read.currency?.value == it)) }
        item.total?.let { add(Scored("${item.id}.total", read.total?.minor == it)) }
        item.subtotal?.let { add(Scored("${item.id}.subtotal", read.subtotal?.minor == it)) }
        item.tax?.let { add(Scored("${item.id}.tax", read.tax?.minor == it)) }
    }

    @Test
    fun the_labelled_corpus_is_read_with_at_least_ninety_percent_field_accuracy() {
        val all = corpus.flatMap { item -> scored(item, readOf(item)) }
        val correct = all.count { it.correct }
        val misses = all.filterNot { it.correct }.map { it.field }

        assertWithMessage("fields read wrongly, of ${all.size}: $misses")
            .that(correct.toDouble() / all.size)
            .isAtLeast(0.9)
    }

    @Test
    fun every_value_the_corpus_reads_is_grounded_on_its_page_inside_its_box() {
        corpus.forEach { item ->
            val page = pageOf(item.lines)
            val read = ReceiptReader.read(listOf(page), Locale.forLanguageTag(item.locale), today)
            val amounts = listOfNotNull(read.total, read.subtotal, read.tax)
            amounts.forEach { amount ->
                val box = amount.box?.toPageBox()
                assertThat(box).isNotNull()
                assertThat(Grounding.literalAt(page.text, box!!, amount.literal)).isTrue()
            }
        }
    }

    @Test
    fun several_tax_rate_lines_with_no_printed_total_are_not_reported_as_their_sum() {
        val lines = listOf(
            "Sharma Electronics",
            "Mobile Cover 499.00",
            "Charger 500.00",
            "Taxable Value 999.00",
            "CGST 9% 44.96",
            "SGST 9% 44.96",
            "Grand Total ₹ 1088.92",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-IN"), today)

        assertThat(read.tax).isNull()
        assertThat(read.total?.minor).isEqualTo(108892L)
        assertThat(read.ungrounded).isAtLeast(1)
        assertThat(read.lines.map { it.description }).containsExactly("Mobile Cover", "Charger").inOrder()
    }

    @Test
    fun a_printed_total_tax_is_the_tax_even_with_its_rate_lines() {
        val lines = listOf(
            "Sharma Electronics",
            "Charger 500.00",
            "CGST 9% 22.50",
            "SGST 9% 22.50",
            "Total tax 45.00",
            "Grand Total ₹ 545.00",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-IN"), today)

        assertThat(read.tax?.minor).isEqualTo(4500L)
        assertThat(read.tax?.literal).isEqualTo("45.00")
    }

    @Test
    fun a_description_keeps_its_last_letter_and_a_quantity_without_a_unit_price_has_no_unit() {
        val lines = listOf(
            "Corner Shop",
            "Lobby Box 12.50",
            "2 x Butter 1,79 €",
            "Total 16.79",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.lines.map { it.description }).containsExactly("Lobby Box", "Butter").inOrder()
        assertThat(read.lines[1].quantityText).isEqualTo("2")
        assertThat(read.lines[1].unitMinor).isNull()
    }

    @Test
    fun a_unit_price_written_after_the_quantity_is_the_unit_and_stays_out_of_the_name() {
        val lines = listOf(
            "Corner Shop",
            "Lobby Box 12.50",
            "2 x 1,79 Butter 3,58",
            "Total 16.08",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.lines.map { it.description }).containsExactly("Lobby Box", "Butter").inOrder()
        assertThat(read.lines[1].quantityText).isEqualTo("2")
        assertThat(read.lines[1].unitMinor).isEqualTo(179L)
        assertThat(read.lines[1].amountMinor).isEqualTo(358L)
    }

    @Test
    fun a_receipt_whose_items_add_up_passes_the_line_sum_check() {
        val read = readOf(corpus.first { it.id == "uk-supermarket" })

        assertThat(read.lines.map { it.description }).containsExactly("Milk 1L", "Bread", "Eggs 6").inOrder()
        assertThat(read.checks.first { it.rule == CheckRule.LINES_SUM }.passed).isTrue()
        assertThat(read.checks.first { it.rule == CheckRule.TOTAL_ADDS_UP }.passed).isTrue()
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun a_receipt_whose_items_do_not_add_up_is_flagged_and_not_corrected() {
        val lines = listOf(
            "SHOP LTD",
            "01/02/2026",
            "Apple 1.00",
            "Pear 2.00",
            "TOTAL £9.00",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.total?.minor).isEqualTo(900L)
        assertThat(read.checks.first { it.rule == CheckRule.LINES_SUM }.passed).isFalse()
        assertThat(read.flagged).isTrue()
        assertThat(read.lines.map { it.amountMinor }).containsExactly(100L, 200L).inOrder()
    }

    @Test
    fun a_receipt_with_no_total_is_flagged_as_missing_it() {
        val lines = listOf("CORNER SHOP LTD", "01/02/2026", "Milk 1.20", "Bread 2.10")

        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.total).isNull()
        assertThat(read.checks.any { it.rule == CheckRule.REQUIRED_FIELD && it.detail == "total" && !it.passed }).isTrue()
        assertThat(read.flagged).isTrue()
    }

    @Test
    fun a_total_label_with_no_amount_and_no_currency_is_a_count_not_a_total() {
        val lines = listOf("SHOP LTD", "01/02/2026", "Total items 3", "Total 4.50")

        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.total?.minor).isEqualTo(450L)
    }

    @Test
    fun a_tax_line_that_says_the_amount_is_included_is_not_read_as_tax() {
        val read = readOf(corpus.first { it.id == "swiss-restaurant" })

        assertThat(read.tax).isNull()
    }

    @Test
    fun a_tax_registration_number_is_not_a_tax_amount() {
        val lines = listOf("SHOP LTD", "01/02/2026", "VAT No 123456789 0.00", "Total £1.00")

        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.tax).isNull()
    }

    @Test
    fun the_currency_is_read_from_the_line_of_the_total_and_its_box_is_on_the_page() {
        val read = readOf(corpus.first { it.id == "de-supermarket" })

        assertThat(read.currency?.value).isEqualTo("EUR")
        assertThat(read.currency?.literal).isEqualTo("€")
        assertThat(read.currency?.box).isNotNull()
    }

    @Test
    fun a_dollar_sign_is_kept_with_less_confidence_than_a_code() {
        val read = readOf(corpus.first { it.id == "us-diner" })

        assertThat(read.currency?.value).isEqualTo("USD")
        assertThat(read.currency!!.confidence).isLessThan(0.9f)
    }

    @Test
    fun the_line_items_stop_at_the_total_and_payment_lines_are_not_items() {
        val read = readOf(corpus.first { it.id == "de-supermarket" })

        assertThat(read.lines.map { it.description }).containsExactly("Brot", "Milch", "Butter").inOrder()
        assertThat(read.lines.last().quantityText).isEqualTo("2")
    }

    @Test
    fun an_empty_text_gives_no_values_and_a_flagged_read() {
        val read = ReceiptReader.read(listOf(pageOf(emptyList())), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.total).isNull()
        assertThat(read.lines).isEmpty()
        assertThat(read.flagged).isTrue()
    }

    @Test
    fun a_total_with_an_included_tax_figure_after_it_is_the_total_not_the_tax() {
        val lines = listOf(
            "Corner Shop",
            "Lobby Box 12.50",
            "Summe 12,50 EUR inkl. 19% MwSt. 1,99",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("de-DE"), today)

        assertThat(read.total?.minor).isEqualTo(1250L)
        assertThat(read.total?.literal).isEqualTo("12,50")
    }

    @Test
    fun a_subtotal_with_a_vat_figure_after_it_is_the_subtotal() {
        val lines = listOf(
            "Corner Shop",
            "Lobby Box 10.00",
            "Subtotal 10,00 19% VAT 1,90",
            "Total 11,90",
        )
        val read = ReceiptReader.read(listOf(pageOf(lines)), Locale.forLanguageTag("en-GB"), today)

        assertThat(read.subtotal?.minor).isEqualTo(1000L)
    }

    private fun ReadBox.toPageBox(): PageBox = PageBox(left, top, right, bottom)
}
