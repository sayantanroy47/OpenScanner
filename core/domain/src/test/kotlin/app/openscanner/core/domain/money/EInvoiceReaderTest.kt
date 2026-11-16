// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadCheck
import app.openscanner.engine.pdf.PdfAttachment
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M2 6.2-02, FR-CNV-015, FR-AI-009: e-invoices in both syntaxes, their values, their arithmetic and what is refused. */
class EInvoiceReaderTest {
    private fun checkOf(read: app.openscanner.core.model.FinancialRead, rule: CheckRule, detail: String? = null): ReadCheck? =
        read.checks.firstOrNull { it.rule == rule && (detail == null || it.detail == detail) }

    private val cii = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rsm:CrossIndustryInvoice xmlns:rsm="urn:un:unece:uncefact:data:standard:CrossIndustryInvoice:100"
            xmlns:ram="urn:un:unece:uncefact:data:standard:ReusableAggregateBusinessInformationEntity:100"
            xmlns:udt="urn:un:unece:uncefact:data:standard:UnqualifiedDataType:100">
          <rsm:ExchangedDocumentContext>
            <ram:GuidelineSpecifiedDocumentContextParameter>
              <ram:ID>urn:cen.eu:en16931:2017#compliant#urn:xeinkauf.de:kosit:xrechnung_3.0</ram:ID>
            </ram:GuidelineSpecifiedDocumentContextParameter>
          </rsm:ExchangedDocumentContext>
          <rsm:ExchangedDocument>
            <ram:ID>INV-2026-001</ram:ID>
            <ram:TypeCode>380</ram:TypeCode>
            <ram:IssueDateTime><udt:DateTimeString format="102">20261015</udt:DateTimeString></ram:IssueDateTime>
          </rsm:ExchangedDocument>
          <rsm:SupplyChainTradeTransaction>
            <ram:IncludedSupplyChainTradeLineItem>
              <ram:AssociatedDocumentLineDocument><ram:LineID>1</ram:LineID></ram:AssociatedDocumentLineDocument>
              <ram:SpecifiedTradeProduct><ram:Name>Consulting</ram:Name></ram:SpecifiedTradeProduct>
              <ram:SpecifiedLineTradeAgreement>
                <ram:NetPriceProductTradePrice><ram:ChargeAmount>100.00</ram:ChargeAmount></ram:NetPriceProductTradePrice>
              </ram:SpecifiedLineTradeAgreement>
              <ram:SpecifiedLineTradeDelivery><ram:BilledQuantity unitCode="HUR">2</ram:BilledQuantity></ram:SpecifiedLineTradeDelivery>
              <ram:SpecifiedLineTradeSettlement>
                <ram:SpecifiedTradeSettlementLineMonetarySummation><ram:LineTotalAmount>200.00</ram:LineTotalAmount></ram:SpecifiedTradeSettlementLineMonetarySummation>
              </ram:SpecifiedLineTradeSettlement>
            </ram:IncludedSupplyChainTradeLineItem>
            <ram:ApplicableHeaderTradeAgreement>
              <ram:BuyerReference>04011000-1234512345-06</ram:BuyerReference>
              <ram:SellerTradeParty><ram:Name>Acme Services GmbH</ram:Name></ram:SellerTradeParty>
              <ram:BuyerTradeParty><ram:Name>Beispiel AG</ram:Name></ram:BuyerTradeParty>
            </ram:ApplicableHeaderTradeAgreement>
            <ram:ApplicableHeaderTradeSettlement>
              <ram:InvoiceCurrencyCode>EUR</ram:InvoiceCurrencyCode>
              <ram:SpecifiedTradeSettlementPaymentMeans>
                <ram:PayeePartyCreditorFinancialAccount><ram:IBANID>DE89370400440532013000</ram:IBANID></ram:PayeePartyCreditorFinancialAccount>
              </ram:SpecifiedTradeSettlementPaymentMeans>
              <ram:ApplicableTradeTax>
                <ram:CalculatedAmount>38.00</ram:CalculatedAmount>
                <ram:TypeCode>VAT</ram:TypeCode>
                <ram:BasisAmount>200.00</ram:BasisAmount>
                <ram:CategoryCode>S</ram:CategoryCode>
                <ram:RateApplicablePercent>19.00</ram:RateApplicablePercent>
              </ram:ApplicableTradeTax>
              <ram:SpecifiedTradePaymentTerms>
                <ram:DueDateDateTime><udt:DateTimeString format="102">20261115</udt:DateTimeString></ram:DueDateDateTime>
              </ram:SpecifiedTradePaymentTerms>
              <ram:SpecifiedTradeSettlementHeaderMonetarySummation>
                <ram:LineTotalAmount>200.00</ram:LineTotalAmount>
                <ram:TaxBasisTotalAmount>200.00</ram:TaxBasisTotalAmount>
                <ram:TaxTotalAmount currencyID="EUR">38.00</ram:TaxTotalAmount>
                <ram:GrandTotalAmount>238.00</ram:GrandTotalAmount>
                <ram:DuePayableAmount>238.00</ram:DuePayableAmount>
              </ram:SpecifiedTradeSettlementHeaderMonetarySummation>
            </ram:ApplicableHeaderTradeSettlement>
          </rsm:SupplyChainTradeTransaction>
        </rsm:CrossIndustryInvoice>
    """.trimIndent()

    private val ubl = """
        <?xml version="1.0" encoding="UTF-8"?>
        <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
            xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
            xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
          <cbc:CustomizationID>urn:cen.eu:en16931:2017</cbc:CustomizationID>
          <cbc:ID>R-77</cbc:ID>
          <cbc:IssueDate>2026-02-01</cbc:IssueDate>
          <cbc:DueDate>2026-03-01</cbc:DueDate>
          <cbc:InvoiceTypeCode>380</cbc:InvoiceTypeCode>
          <cbc:DocumentCurrencyCode>GBP</cbc:DocumentCurrencyCode>
          <cac:AccountingSupplierParty><cac:Party><cac:PartyName><cbc:Name>Northwind Ltd</cbc:Name></cac:PartyName></cac:Party></cac:AccountingSupplierParty>
          <cac:AccountingCustomerParty><cac:Party><cac:PartyLegalEntity><cbc:RegistrationName>Contoso plc</cbc:RegistrationName></cac:PartyLegalEntity></cac:Party></cac:AccountingCustomerParty>
          <cac:PaymentMeans><cac:PayeeFinancialAccount><cbc:ID>GB82WEST12345698765432</cbc:ID></cac:PayeeFinancialAccount></cac:PaymentMeans>
          <cac:TaxTotal>
            <cbc:TaxAmount currencyID="GBP">10.00</cbc:TaxAmount>
            <cac:TaxSubtotal>
              <cbc:TaxableAmount>50.00</cbc:TaxableAmount>
              <cbc:TaxAmount>10.00</cbc:TaxAmount>
              <cac:TaxCategory><cbc:Percent>20</cbc:Percent></cac:TaxCategory>
            </cac:TaxSubtotal>
          </cac:TaxTotal>
          <cac:LegalMonetaryTotal>
            <cbc:LineExtensionAmount>50.00</cbc:LineExtensionAmount>
            <cbc:TaxExclusiveAmount>50.00</cbc:TaxExclusiveAmount>
            <cbc:TaxInclusiveAmount>60.00</cbc:TaxInclusiveAmount>
            <cbc:PayableAmount>60.00</cbc:PayableAmount>
          </cac:LegalMonetaryTotal>
          <cac:InvoiceLine>
            <cbc:ID>1</cbc:ID>
            <cbc:InvoicedQuantity>5</cbc:InvoicedQuantity>
            <cbc:LineExtensionAmount>50.00</cbc:LineExtensionAmount>
            <cac:Item><cbc:Name>Widgets</cbc:Name></cac:Item>
            <cac:Price><cbc:PriceAmount>10.00</cbc:PriceAmount></cac:Price>
          </cac:InvoiceLine>
        </Invoice>
    """.trimIndent()

    @Test
    fun a_cii_invoice_gives_its_number_dates_parties_currency_and_totals() {
        val read = EInvoiceReader.read(cii.toByteArray())!!

        assertThat(read.source).isEqualTo(FinancialSource.E_INVOICE)
        assertThat(read.number?.value).isEqualTo("INV-2026-001")
        assertThat(read.date?.value).isEqualTo("2026-10-15")
        assertThat(read.dueDate?.value).isEqualTo("2026-11-15")
        assertThat(read.vendor?.value).isEqualTo("Acme Services GmbH")
        assertThat(read.buyer?.value).isEqualTo("Beispiel AG")
        assertThat(read.currency?.value).isEqualTo("EUR")
        assertThat(read.payeeAccount?.value).isEqualTo("DE89370400440532013000")
        assertThat(read.total?.minor).isEqualTo(23800L)
        assertThat(read.subtotal?.minor).isEqualTo(20000L)
        assertThat(read.tax?.minor).isEqualTo(3800L)
    }

    @Test
    fun a_cii_invoice_gives_its_lines_and_its_tax_breakdown() {
        val read = EInvoiceReader.read(cii.toByteArray())!!

        assertThat(read.lines.single().description).isEqualTo("Consulting")
        assertThat(read.lines.single().quantityText).isEqualTo("2")
        assertThat(read.lines.single().amountMinor).isEqualTo(20000L)
        assertThat(read.lines.single().unitMinor).isEqualTo(10000L)
        assertThat(read.taxLines.single().ratePercent).isEqualTo("19.00")
        assertThat(read.taxLines.single().basisMinor).isEqualTo(20000L)
        assertThat(read.taxLines.single().taxMinor).isEqualTo(3800L)
    }

    @Test
    fun a_cii_invoice_with_the_xrechnung_guideline_is_named_xrechnung() {
        assertThat(EInvoiceReader.read(cii.toByteArray())!!.profile).isEqualTo("XRechnung")
    }

    @Test
    fun a_consistent_cii_invoice_passes_every_check() {
        val read = EInvoiceReader.read(cii.toByteArray())!!

        assertThat(read.flagged).isFalse()
        assertThat(read.checks.map { it.rule }).contains(CheckRule.LINES_SUM)
        assertThat(read.checks.all { it.passed }).isTrue()
    }

    @Test
    fun lines_that_do_not_add_up_to_the_line_total_flag_the_invoice() {
        // The first line total is the line item's; the header's own total is the second occurrence.
        val tampered = cii.replaceFirst(
            "<ram:LineTotalAmount>200.00</ram:LineTotalAmount>",
            "<ram:LineTotalAmount>210.00</ram:LineTotalAmount>",
        )
        val read = EInvoiceReader.read(tampered.toByteArray())!!

        assertThat(checkOf(read, CheckRule.LINES_SUM)!!.passed).isFalse()
        assertThat(read.flagged).isTrue()
    }

    @Test
    fun a_grand_total_that_is_not_the_base_plus_tax_flags_the_invoice() {
        val tampered = cii.replace("<ram:GrandTotalAmount>238.00", "<ram:GrandTotalAmount>250.00")
        val read = EInvoiceReader.read(tampered.toByteArray())!!

        assertThat(checkOf(read, CheckRule.TOTAL_ADDS_UP)!!.passed).isFalse()
    }

    @Test
    fun an_xrechnung_invoice_without_a_buyer_reference_flags_the_missing_reference() {
        val tampered = cii.replace("<ram:BuyerReference>04011000-1234512345-06</ram:BuyerReference>", "")
        val read = EInvoiceReader.read(tampered.toByteArray())!!

        assertThat(checkOf(read, CheckRule.REQUIRED_FIELD, "buyerReference")!!.passed).isFalse()
    }

    @Test
    fun a_ubl_invoice_gives_the_same_values_in_its_own_syntax() {
        val read = EInvoiceReader.read(ubl.toByteArray())!!

        assertThat(read.number?.value).isEqualTo("R-77")
        assertThat(read.date?.value).isEqualTo("2026-02-01")
        assertThat(read.vendor?.value).isEqualTo("Northwind Ltd")
        assertThat(read.buyer?.value).isEqualTo("Contoso plc")
        assertThat(read.currency?.value).isEqualTo("GBP")
        assertThat(read.payeeAccount?.value).isEqualTo("GB82WEST12345698765432")
        assertThat(read.total?.minor).isEqualTo(6000L)
        assertThat(read.subtotal?.minor).isEqualTo(5000L)
        assertThat(read.tax?.minor).isEqualTo(1000L)
        assertThat(read.profile).isEqualTo("EN 16931")
        assertThat(read.lines.single().description).isEqualTo("Widgets")
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun a_ubl_credit_note_is_read_as_money_given_back_and_filed_as_a_negative_entry() {
        val credit = ubl.replace("<Invoice xmlns", "<CreditNote xmlns").replace("</Invoice>", "</CreditNote>")
        val read = EInvoiceReader.read(credit.toByteArray())!!

        assertThat(read.total?.minor).isEqualTo(-6000L)
        assertThat(read.flagged).isFalse()
        // A refund nets the period's total, so its draft keeps the sign and the tax comes back with it (A12c-218).
        val draft = ReadToLedger.draft(read, null, "GBP", "Northwind Ltd")!!
        assertThat(draft.amountMinor).isEqualTo(-6000L)
        assertThat(draft.taxMinor).isEqualTo(-1000L)
    }

    @Test
    fun a_cii_invoice_that_also_states_its_tax_in_the_accounting_currency_gives_the_tax_in_its_own() {
        val twoTaxes = cii.replace(
            """<ram:TaxTotalAmount currencyID="EUR">38.00</ram:TaxTotalAmount>""",
            """<ram:TaxTotalAmount currencyID="CHF">36.10</ram:TaxTotalAmount><ram:TaxTotalAmount currencyID="EUR">38.00</ram:TaxTotalAmount>""",
        )
        val read = EInvoiceReader.read(twoTaxes.toByteArray())!!

        assertThat(read.tax?.minor).isEqualTo(3800L)
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun a_ubl_invoice_that_also_states_its_tax_in_the_accounting_currency_gives_the_tax_and_breakdown_in_its_own() {
        val twoTaxes = ubl.replace(
            "<cac:TaxTotal>",
            """<cac:TaxTotal><cbc:TaxAmount currencyID="EUR">11.50</cbc:TaxAmount></cac:TaxTotal><cac:TaxTotal>""",
        )
        val read = EInvoiceReader.read(twoTaxes.toByteArray())!!

        assertThat(read.tax?.minor).isEqualTo(1000L)
        assertThat(read.taxLines.single().taxMinor).isEqualTo(1000L)
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun a_cii_credit_note_is_read_as_money_given_back_and_filed_as_a_negative_entry() {
        val credit = cii.replace("<ram:TypeCode>380</ram:TypeCode>", "<ram:TypeCode>381</ram:TypeCode>")
        val read = EInvoiceReader.read(credit.toByteArray())!!

        assertThat(read.total?.minor).isEqualTo(-23800L)
        assertThat(read.flagged).isFalse()
        // A refund nets the period's total, so its draft keeps the sign and the tax comes back with it (A12c-218).
        val draft = ReadToLedger.draft(read, null, "EUR", "Acme Services GmbH")!!
        assertThat(draft.amountMinor).isEqualTo(-23800L)
        assertThat(draft.taxMinor).isEqualTo(-3800L)
    }

    @Test
    fun a_document_that_declares_a_doctype_is_refused_whatever_it_says() {
        val withEntity = """<?xml version="1.0"?><!DOCTYPE Invoice [<!ENTITY x "y">]><Invoice/>"""

        assertThat(EInvoiceReader.read(withEntity.toByteArray())).isNull()
    }

    @Test
    fun a_utf_16_document_that_declares_a_doctype_is_refused_too() {
        val withEntity = """<?xml version="1.0" encoding="UTF-16"?><!DOCTYPE Invoice [<!ENTITY x "y">]><Invoice/>"""

        assertThat(EInvoiceReader.read(withEntity.toByteArray(Charsets.UTF_16LE))).isNull()
        assertThat(EInvoiceReader.read(withEntity.toByteArray(Charsets.UTF_16BE))).isNull()
    }

    @Test
    fun xml_that_is_not_an_invoice_is_not_read_as_one() {
        assertThat(EInvoiceReader.read("<note><to>Tove</to></note>".toByteArray())).isNull()
        assertThat(EInvoiceReader.read("not xml at all".toByteArray())).isNull()
        assertThat(EInvoiceReader.read(ByteArray(0))).isNull()
    }

    @Test
    fun an_embedded_xml_attachment_is_found_among_a_pdfs_files() {
        val files = listOf(
            PdfAttachment("notes.txt", "text/plain", "hello".toByteArray()),
            PdfAttachment("factur-x.xml", "text/xml", cii.toByteArray()),
        )

        assertThat(EInvoiceReader.fromAttachments(files)?.number?.value).isEqualTo("INV-2026-001")
    }

    @Test
    fun a_pdf_with_no_invoice_attached_gives_no_invoice() {
        assertThat(EInvoiceReader.fromAttachments(listOf(PdfAttachment("a.pdf", "application/pdf", ByteArray(4))))).isNull()
    }

    @Test
    fun an_oversized_document_is_not_parsed() {
        val huge = ByteArray(EInvoiceReader.MAX_BYTES + 1)

        assertThat(EInvoiceReader.read(huge)).isNull()
    }
}
