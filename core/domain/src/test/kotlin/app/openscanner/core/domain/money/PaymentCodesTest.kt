// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialSource
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M2 6.2-02, FR-AI-009: the payment codes a bill carries, read exactly, and refused when they do not hold together. */
class PaymentCodesTest {
    private val germanIban = "DE89370400440532013000"
    private val swissIban = "CH4431999123000889012"

    // ------------------------------------------------------------------ IBAN check digits

    @Test
    fun a_valid_iban_passes_its_check_digits_with_or_without_spaces() {
        assertThat(Iban.isValid(germanIban)).isTrue()
        assertThat(Iban.isValid("DE89 3704 0044 0532 0130 00")).isTrue()
        assertThat(Iban.isValid("gb82west12345698765432")).isTrue()
    }

    @Test
    fun an_iban_with_a_wrong_check_digit_is_refused() {
        assertThat(Iban.isValid("DE89370400440532013001")).isFalse()
    }

    @Test
    fun an_iban_of_the_wrong_shape_is_refused() {
        assertThat(Iban.isValid("DE89")).isFalse()
        assertThat(Iban.isValid("1289370400440532013000")).isFalse()
        assertThat(Iban.isValid("DEXX370400440532013000")).isFalse()
    }

    // ------------------------------------------------------------------ UPI

    @Test
    fun a_upi_payment_code_gives_the_payee_the_amount_and_the_reference() {
        val read = PaymentCodes.read("upi://pay?pa=cafe@okaxis&pn=Cafe%20Blue&am=120.50&cu=INR&tr=TXN42")!!

        assertThat(read.source).isEqualTo(FinancialSource.UPI)
        assertThat(read.payeeAccount?.value).isEqualTo("cafe@okaxis")
        assertThat(read.vendor?.value).isEqualTo("Cafe Blue")
        assertThat(read.total?.minor).isEqualTo(12050L)
        assertThat(read.currency?.value).isEqualTo("INR")
        assertThat(read.number?.value).isEqualTo("TXN42")
        assertThat(read.total?.confidence).isEqualTo(PaymentCodes.CERTAIN)
    }

    @Test
    fun a_upi_code_with_no_amount_has_no_total_and_defaults_to_rupees() {
        val read = PaymentCodes.read("upi://pay?pa=shop@ybl&pn=Shop")!!

        assertThat(read.total).isNull()
        assertThat(read.currency?.value).isEqualTo("INR")
    }

    @Test
    fun a_upi_code_without_an_address_or_with_a_bad_one_is_refused() {
        assertThat(PaymentCodes.read("upi://pay?pn=Shop&am=1.00")).isNull()
        assertThat(PaymentCodes.read("upi://pay?pa=no-at-sign&am=1.00")).isNull()
        assertThat(PaymentCodes.read("upi://pay?pa=two words@upi")).isNull()
    }

    @Test
    fun a_upi_amount_with_more_decimals_than_the_currency_is_refused() {
        assertThat(PaymentCodes.read("upi://pay?pa=shop@upi&am=12.505&cu=INR")).isNull()
    }

    @Test
    fun a_upi_code_that_is_not_a_payment_is_refused() {
        assertThat(PaymentCodes.read("upi://mandate?pa=shop@upi")).isNull()
    }

    // ------------------------------------------------------------------ EPC (SEPA)

    private fun epc(amount: String = "EUR12.50", iban: String = germanIban, name: String = "Joe Doe"): String = listOf(
        "BCD",
        "002",
        "1",
        "SCT",
        "ABCDEFGH",
        name,
        iban,
        amount,
        "",
        "RF18539007547034",
        "Thanks",
    ).joinToString("\n")

    @Test
    fun an_epc_code_gives_the_beneficiary_the_amount_and_the_structured_reference() {
        val read = PaymentCodes.read(epc())!!

        assertThat(read.source).isEqualTo(FinancialSource.EPC)
        assertThat(read.vendor?.value).isEqualTo("Joe Doe")
        assertThat(read.payeeAccount?.value).isEqualTo(germanIban)
        assertThat(read.total?.minor).isEqualTo(1250L)
        assertThat(read.currency?.value).isEqualTo("EUR")
        assertThat(read.number?.value).isEqualTo("RF18539007547034")
    }

    @Test
    fun an_epc_code_with_no_amount_is_still_a_payment_code() {
        val read = PaymentCodes.read(epc(amount = ""))!!

        assertThat(read.total).isNull()
    }

    @Test
    fun an_epc_code_whose_iban_does_not_validate_is_refused() {
        assertThat(PaymentCodes.read(epc(iban = "DE89370400440532013001"))).isNull()
    }

    @Test
    fun an_epc_code_in_another_currency_than_euro_is_refused() {
        assertThat(PaymentCodes.read(epc(amount = "USD12.50"))).isNull()
    }

    @Test
    fun an_epc_code_with_the_wrong_service_tag_or_too_few_lines_is_refused() {
        assertThat(PaymentCodes.read(epc().replaceFirst("BCD", "XYZ"))).isNull()
        assertThat(PaymentCodes.read("BCD\n001\n1\nSCT\nBIC")).isNull()
    }

    @Test
    fun an_epc_code_that_ends_at_its_last_filled_element_is_read() {
        val endsAtAmount = PaymentCodes.read("BCD\n002\n1\nSCT\n\nJoe Doe\n$germanIban\nEUR12.50")!!
        val endsAtIban = PaymentCodes.read("BCD\n002\n1\nSCT\n\nJoe Doe\n$germanIban")!!

        assertThat(endsAtAmount.total?.minor).isEqualTo(1250L)
        assertThat(endsAtAmount.number).isNull()
        assertThat(endsAtIban.payeeAccount?.value).isEqualTo(germanIban)
        assertThat(endsAtIban.total).isNull()
    }

    @Test
    fun an_epc_code_in_any_of_the_standards_character_sets_is_read_and_an_unknown_one_is_refused() {
        assertThat(PaymentCodes.read(epc().replaceFirst("002\n1\n", "002\n2\n"))?.total?.minor).isEqualTo(1250L)
        assertThat(PaymentCodes.read(epc().replaceFirst("002\n1\n", "002\n9\n"))).isNull()
    }

    // ------------------------------------------------------------------ Swiss QR-bill

    private fun swiss(
        iban: String = swissIban,
        currency: String = "CHF",
        amount: String = "199.95",
        referenceType: String = "QRR",
    ): String {
        val lines = MutableList(31) { "" }
        lines[0] = "SPC"
        lines[1] = "0200"
        lines[2] = "1"
        lines[3] = iban
        lines[4] = "S"
        lines[5] = "Robert Schneider AG"
        lines[6] = "Rue du Lac"
        lines[7] = "1268"
        lines[8] = "2501"
        lines[9] = "Biel"
        lines[10] = "CH"
        lines[18] = amount
        lines[19] = currency
        lines[20] = "S"
        lines[21] = "Pia-Maria Rutschmann-Schnyder"
        lines[22] = "Grosse Marktgasse"
        lines[23] = "28"
        lines[24] = "9400"
        lines[25] = "Rorschach"
        lines[26] = "CH"
        lines[27] = referenceType
        lines[28] = "210000000003139471430009017"
        lines[29] = "Order of 15.09.2019"
        lines[30] = "EPD"
        return lines.joinToString("\n")
    }

    @Test
    fun a_swiss_qr_bill_gives_the_creditor_the_amount_in_francs_and_the_reference() {
        val read = PaymentCodes.read(swiss())!!

        assertThat(read.source).isEqualTo(FinancialSource.SWISS_QR)
        assertThat(read.vendor?.value).isEqualTo("Robert Schneider AG")
        assertThat(read.payeeAccount?.value).isEqualTo(swissIban)
        assertThat(read.total?.minor).isEqualTo(19995L)
        assertThat(read.currency?.value).isEqualTo("CHF")
        assertThat(read.number?.value).isEqualTo("210000000003139471430009017")
    }

    @Test
    fun a_swiss_qr_bill_with_a_currency_other_than_francs_or_euros_is_refused() {
        assertThat(PaymentCodes.read(swiss(currency = "USD"))).isNull()
    }

    @Test
    fun a_swiss_qr_bill_with_an_iban_outside_switzerland_and_liechtenstein_is_refused() {
        assertThat(PaymentCodes.read(swiss(iban = germanIban))).isNull()
    }

    @Test
    fun a_swiss_qr_bill_with_an_unknown_reference_type_is_refused() {
        assertThat(PaymentCodes.read(swiss(referenceType = "XYZ"))).isNull()
    }

    @Test
    fun a_swiss_qr_bill_with_no_amount_is_a_bill_the_payer_fills_in() {
        assertThat(PaymentCodes.read(swiss(amount = ""))!!.total).isNull()
    }

    @Test
    fun a_payment_code_read_has_a_check_that_the_payee_is_present() {
        val read = PaymentCodes.read(swiss())!!

        assertThat(read.checks.single().rule).isEqualTo(CheckRule.REQUIRED_FIELD)
        assertThat(read.checks.single().passed).isTrue()
    }

    @Test
    fun text_that_is_no_payment_code_is_not_read_as_one() {
        assertThat(PaymentCodes.read("https://example.com/receipt/42")).isNull()
        assertThat(PaymentCodes.read("")).isNull()
    }
}
