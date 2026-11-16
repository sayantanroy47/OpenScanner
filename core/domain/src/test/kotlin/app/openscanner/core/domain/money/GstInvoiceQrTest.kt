// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadText
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Base64

/** M2 6.2-06, FR-AI-009: the signed QR of an Indian GST e-invoice is decoded into its fields, and its signature is never claimed as checked. */
class GstInvoiceQrTest {
    private val irn = "0123456789abcdef".repeat(4)

    private fun base64Url(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

    /** A token built the way the test needs it: a header, claims, and an arbitrary signature that nothing checks. */
    private fun token(
        claims: String,
        header: String = """{"alg":"RS256","typ":"JWT"}""",
        signature: String = "not-a-real-signature",
    ): String = "${base64Url(header)}.${base64Url(claims)}.${base64Url(signature)}"

    private val claims = """
        {"Version":"1.1","Irn":"$irn","SellerGstin":"27AAPFU0939F1ZV","BuyerGstin":"29AABCT1332L000",
         "DocNo":"INV/2026/0042","DocTyp":"INV","DocDt":"15/10/2026","TotInvVal":1180.50,"ItemCnt":2}
    """.trimIndent()

    private fun checkOf(read: app.openscanner.core.model.FinancialRead, rule: CheckRule, detail: String) =
        read.checks.single { it.rule == rule && it.detail == detail }

    @Test
    fun the_claims_give_the_gstins_document_number_date_total_and_irn() {
        val read = GstInvoiceQr.read(token(claims))!!

        assertThat(read.source).isEqualTo(FinancialSource.GST_QR)
        assertThat(read.sellerTaxId?.value).isEqualTo("27AAPFU0939F1ZV")
        assertThat(read.buyerTaxId?.value).isEqualTo("29AABCT1332L000")
        assertThat(read.number?.value).isEqualTo("INV/2026/0042")
        assertThat(read.irn?.value).isEqualTo(irn)
        assertThat(read.date?.value).isEqualTo("2026-10-15")
        assertThat(read.currency?.value).isEqualTo("INR")
        assertThat(read.total).isEqualTo(ReadAmount(minor = 118050L, confidence = 1f))
    }

    @Test
    fun the_signature_is_marked_as_not_checked_and_the_read_says_so_in_its_shape() {
        val read = GstInvoiceQr.read(token(claims))!!

        assertThat(read.signatureNotChecked).isTrue()
        assertThat(read.profile).isEqualTo("GST e-invoice")
    }

    @Test
    fun a_consistent_gst_code_passes_its_checks_and_is_not_flagged() {
        val read = GstInvoiceQr.read(token(claims))!!

        assertThat(read.checks.all { it.passed }).isTrue()
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun the_reader_does_not_check_the_signature_so_a_changed_one_reads_the_same() {
        val genuine = GstInvoiceQr.read(token(claims, signature = "signed-by-the-irp"))!!
        val forged = GstInvoiceQr.read(token(claims, signature = "signed-by-nobody"))!!

        assertThat(forged).isEqualTo(genuine)
        assertThat(forged.signatureNotChecked).isTrue()
    }

    @Test
    fun claims_nested_as_a_json_string_in_data_are_read_when_the_flat_claims_are_absent() {
        @Suppress("ktlint:standard:max-line-length")
        val nested = """{"Version":"1.1","data":"{\"Irn\":\"$irn\",\"SellerGstin\":\"27AAPFU0939F1ZV\",\"DocNo\":\"A-1\",\"DocDt\":\"01/02/2026\",\"TotInvVal\":5}"}"""

        val read = GstInvoiceQr.read(token(nested))!!

        assertThat(read.number?.value).isEqualTo("A-1")
        assertThat(read.date?.value).isEqualTo("2026-02-01")
        assertThat(read.total?.minor).isEqualTo(500L)
    }

    @Test
    fun a_flat_claim_wins_over_the_same_claim_nested_in_data() {
        val both = """{"DocNo":"FLAT","data":"{\"DocNo\":\"NESTED\",\"Irn\":\"$irn\"}"}"""

        assertThat(GstInvoiceQr.read(token(both))!!.number?.value).isEqualTo("FLAT")
    }

    @Test
    fun a_malformed_irn_or_gstin_fails_its_shape_check_and_flags_the_read() {
        val badIrn = claims.replace(irn, "not-hex")
        val badGstin = claims.replace("27AAPFU0939F1ZV", "27AAPFU0939")

        val withBadIrn = GstInvoiceQr.read(token(badIrn))!!
        val withBadGstin = GstInvoiceQr.read(token(badGstin))!!

        assertThat(checkOf(withBadIrn, CheckRule.IDENTIFIER_FORMAT, "irn").passed).isFalse()
        assertThat(withBadIrn.flagged).isTrue()
        assertThat(checkOf(withBadGstin, CheckRule.IDENTIFIER_FORMAT, "sellerGstin").passed).isFalse()
    }

    @Test
    fun a_missing_total_or_date_is_flagged_as_a_missing_required_field() {
        val noTotal = claims.replace(""""TotInvVal":1180.50,""", "")

        val read = GstInvoiceQr.read(token(noTotal))!!

        assertThat(read.total).isNull()
        assertThat(checkOf(read, CheckRule.REQUIRED_FIELD, "grandTotal").passed).isFalse()
        assertThat(read.flagged).isTrue()
    }

    @Test
    fun a_credit_note_is_read_as_money_given_back_and_filed_as_a_negative_entry() {
        val read = GstInvoiceQr.read(token(claims.replace(""""DocTyp":"INV"""", """"DocTyp":"CRN"""")))!!

        assertThat(read.total?.minor).isEqualTo(-118050L)
        // A refund nets the period's total, so its draft keeps the sign (A12c-218).
        assertThat(ReadToLedger.draft(read, null, "INR", "Seller")!!.amountMinor).isEqualTo(-118050L)
    }

    @Test
    fun a_token_that_is_not_a_three_part_jws_is_not_read() {
        assertThat(GstInvoiceQr.read("only.two")).isNull()
        assertThat(GstInvoiceQr.read("a..c")).isNull()
        assertThat(GstInvoiceQr.read("eyJ.not-base64!.x")).isNull()
    }

    @Test
    fun a_token_with_no_alg_in_its_header_is_not_read() {
        assertThat(GstInvoiceQr.read(token(claims, header = """{"typ":"JWT"}"""))).isNull()
    }

    @Test
    fun a_token_with_no_invoice_claims_is_not_read_as_an_invoice() {
        assertThat(GstInvoiceQr.read(token("""{"sub":"someone","exp":1}"""))).isNull()
    }

    @Test
    fun the_payment_code_reader_sends_a_signed_token_to_the_gst_reader() {
        val read = PaymentCodes.read(token(claims))!!

        assertThat(read.source).isEqualTo(FinancialSource.GST_QR)
    }

    @Test
    fun the_embedded_gst_read_keeps_its_signature_flag_when_the_text_is_merged_under_it() {
        val fromText = app.openscanner.core.model.FinancialRead(
            source = FinancialSource.OCR,
            vendor = ReadText("Sharma Electronics", 0.8f),
            total = ReadAmount(999999, 0.5f),
        )
        val embedded = GstInvoiceQr.read(token(claims))!!

        val merged = FinancialOverlay.merge(fromText, embedded)

        assertThat(merged.signatureNotChecked).isTrue()
        assertThat(merged.total?.minor).isEqualTo(118050L)
        assertThat(merged.vendor?.value).isEqualTo("Sharma Electronics")
    }
}
