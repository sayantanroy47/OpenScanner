// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadLine
import app.openscanner.core.model.ReadTaxLine
import app.openscanner.core.model.ReadText
import app.openscanner.engine.pdf.PdfAttachment
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

/**
 * Reads an e-invoice (M2 6.2-02, FR-AI-009, FR-CNV-015): the XML that ZUGFeRD, Factur-X and XRechnung carry, either as a standalone
 * file or embedded in a PDF. Two syntaxes are read, and both give the same values:
 *
 * - **CII** (`CrossIndustryInvoice`, UN/CEFACT), which ZUGFeRD and Factur-X use;
 * - **UBL** (`Invoice` or `CreditNote`, OASIS), which XRechnung uses, and which Factur-X and ZUGFeRD also allow.
 *
 * The values are the EN 16931 business terms the app shows: the number (BT-1), the issue date (BT-2), the currency (BT-5), the
 * seller (BT-27), the buyer (BT-44), the buyer reference (BT-10, required by XRechnung), the payee account (BT-84), the total before
 * tax (BT-109), the tax (BT-110), the total with tax (BT-112) and the amount due (BT-115). Each line and each tax breakdown row is
 * read too.
 *
 * The arithmetic is checked: the lines add up to the line total, the total before tax plus the tax is the total with tax, and the
 * breakdown adds up to the tax. The checks are what the EN 16931 rules check for these sums; the full rule set (Schematron) is not
 * run. A document whose XML declares a DTD or an entity is refused: an invoice has no need of one, and a DTD is how a file reaches
 * outside itself.
 */
object EInvoiceReader {
    /** The largest XML this reader will parse: a real invoice is kilobytes, and a larger file is not one. */
    const val MAX_BYTES: Int = 5 * 1024 * 1024

    /** The e-invoice in [bytes], or null when it is not a CII or UBL invoice, is too large, or declares a DTD or entity. */
    fun read(bytes: ByteArray): FinancialRead? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        if (declaresDtdOrEntity(bytes)) return null
        val root = parse(bytes) ?: return null
        return when (root.localName) {
            "CrossIndustryInvoice" -> cii(root)
            "Invoice", "CreditNote" -> ubl(root)
            else -> null
        }
    }

    /**
     * Whether the XML declares a DTD or an entity. The bytes are read as UTF-8 and as both UTF-16 byte orders: an XML file may be any of
     * them, and a UTF-16 file read as UTF-8 hides its DOCTYPE from the check, leaving the parser's own switch as the only guard.
     */
    private fun declaresDtdOrEntity(bytes: ByteArray): Boolean =
        listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).any { charset ->
            val text = String(bytes, charset)
            text.contains("<!DOCTYPE") || text.contains("<!ENTITY")
        }

    /** The first XML attachment of a PDF that is an e-invoice, or null when none is. */
    fun fromAttachments(attachments: List<PdfAttachment>): FinancialRead? = attachments.asSequence()
        .filter { it.name.endsWith(".xml", ignoreCase = true) || it.mimeType.contains("xml", ignoreCase = true) }
        .mapNotNull { read(it.bytes) }
        .firstOrNull()

    // ------------------------------------------------------------------ the common shape

    /** What either syntax gives, before it becomes a [FinancialRead]. Amounts are the document's own decimal text. */
    private class Fields(
        val profile: String?,
        val number: String?,
        val issued: String?,
        val due: String?,
        val currency: String?,
        val seller: String?,
        val buyer: String?,
        val buyerReference: String?,
        val payeeAccount: String?,
        val lineTotal: String?,
        val taxBasis: String?,
        val taxTotal: String?,
        val grandTotal: String?,
        val amountDue: String?,
        val breakdown: List<Row>,
        val items: List<Item>,
        /** A UBL credit note: its amounts are money given back, so its total is read as a negative amount. */
        val credit: Boolean = false,
    )

    private class Row(val rate: String?, val basis: String?, val tax: String?)

    private class Item(val description: String?, val quantity: String?, val unit: String?, val amount: String?)

    private fun toRead(f: Fields): FinancialRead {
        val code = f.currency?.uppercase()
        val digits = Currencies.minorDigits(code ?: DEFAULT_CURRENCY)
        val lineTotal = minor(f.lineTotal, digits)
        val taxBasis = minor(f.taxBasis, digits)
        val taxTotal = minor(f.taxTotal, digits)
        val grand = minor(f.grandTotal, digits)
        val due = minor(f.amountDue, digits)
        val issued = isoDate(f.issued)
        val dueOn = isoDate(f.due)
        val items = f.items.mapNotNull { item ->
            val amount = minor(item.amount, digits) ?: return@mapNotNull null
            ReadLine(
                description = item.description?.takeIf { it.isNotBlank() } ?: item.quantity.orEmpty(),
                quantityText = item.quantity,
                unitMinor = minor(item.unit, digits),
                amountMinor = amount,
            )
        }
        val breakdown = f.breakdown.mapNotNull { row ->
            val basis = minor(row.basis, digits) ?: return@mapNotNull null
            val tax = minor(row.tax, digits) ?: return@mapNotNull null
            ReadTaxLine(ratePercent = row.rate, basisMinor = basis, taxMinor = tax)
        }
        val checks = ArrayList<ReadCheck>()
        checks += required("number", f.number)
        checks += required("issued", issued)
        checks += required("currency", code)
        checks += required("seller", f.seller)
        checks += required("buyer", f.buyer)
        checks += required("grandTotal", grand)
        checks += required("amountDue", due)
        // The profile's name, not the identifier it came from: the XRechnung guideline is a long URN that only contains the name.
        if (profileName(f.profile) == XRECHNUNG) checks += required("buyerReference", f.buyerReference)
        if (items.isNotEmpty() && lineTotal != null) {
            val sum = items.sumOf { it.amountMinor }
            checks += ReadCheck(CheckRule.LINES_SUM, abs(sum - lineTotal) <= items.size + ROUNDING_MINOR)
        }
        if (taxBasis != null && taxTotal != null && grand != null) {
            checks += ReadCheck(CheckRule.TOTAL_ADDS_UP, abs(taxBasis + taxTotal - grand) <= ROUNDING_MINOR)
        }
        if (breakdown.isNotEmpty() && taxBasis != null && taxTotal != null) {
            val basisOk = abs(breakdown.sumOf { it.basisMinor } - taxBasis) <= breakdown.size + ROUNDING_MINOR
            val taxOk = abs(breakdown.sumOf { it.taxMinor } - taxTotal) <= breakdown.size + ROUNDING_MINOR
            checks += ReadCheck(CheckRule.TAX_BREAKDOWN_SUMS, basisOk && taxOk)
        }
        return FinancialRead(
            source = FinancialSource.E_INVOICE,
            profile = profileName(f.profile),
            number = f.number?.let { certain(it) },
            vendor = f.seller?.let { certain(it) },
            buyer = f.buyer?.let { certain(it) },
            payeeAccount = f.payeeAccount?.let { certain(Iban.normalize(it)) },
            date = issued?.let { certain(it.toString()) },
            dueDate = dueOn?.let { certain(it.toString()) },
            currency = code?.let { certain(it) },
            // A credit note's total is written as a positive amount, but it takes money back: it is read as negative, so nothing
            // downstream files it as spending.
            total = grand?.let { ReadAmount(minor = if (f.credit) -it else it, confidence = CERTAIN) },
            subtotal = taxBasis?.let { ReadAmount(minor = it, confidence = CERTAIN) },
            tax = taxTotal?.let { ReadAmount(minor = it, confidence = CERTAIN) },
            lines = items,
            taxLines = breakdown,
            checks = checks,
        )
    }

    private fun required(detail: String, value: Any?): ReadCheck =
        ReadCheck(CheckRule.REQUIRED_FIELD, value != null, detail = detail)

    private fun certain(value: String): ReadText = ReadText(value = value, confidence = CERTAIN, literal = value)

    // ------------------------------------------------------------------ CII

    private fun cii(root: Element): FinancialRead? {
        val trx = root.child("SupplyChainTradeTransaction") ?: return null
        val agreement = trx.child("ApplicableHeaderTradeAgreement") ?: return null
        val settlement = trx.child("ApplicableHeaderTradeSettlement") ?: return null
        val summation = settlement.child("SpecifiedTradeSettlementHeaderMonetarySummation")
        val currency = settlement.text("InvoiceCurrencyCode")
        // BT-110 is the tax in the invoice's currency. An invoice that also states its tax in the accounting currency (BT-111)
        // writes a second TaxTotalAmount with that currency's code, in either order, so the one in the invoice's currency is taken.
        val taxTotal = summation?.childrenNamed("TaxTotalAmount")?.let { inCurrency(it, currency) }
        return toRead(
            Fields(
                profile = root.text("ExchangedDocumentContext", "GuidelineSpecifiedDocumentContextParameter", "ID"),
                number = root.text("ExchangedDocument", "ID"),
                issued = root.text("ExchangedDocument", "IssueDateTime", "DateTimeString")?.let { ciiDate(it) },
                due = settlement.text("SpecifiedTradePaymentTerms", "DueDateDateTime", "DateTimeString")?.let { ciiDate(it) },
                currency = currency,
                seller = agreement.text("SellerTradeParty", "Name"),
                buyer = agreement.text("BuyerTradeParty", "Name"),
                buyerReference = agreement.text("BuyerReference"),
                payeeAccount = settlement.text("SpecifiedTradeSettlementPaymentMeans", "PayeePartyCreditorFinancialAccount", "IBANID"),
                lineTotal = summation.text("LineTotalAmount"),
                taxBasis = summation.text("TaxBasisTotalAmount"),
                taxTotal = taxTotal?.textContent?.trim()?.takeIf { it.isNotEmpty() },
                grandTotal = summation.text("GrandTotalAmount"),
                amountDue = summation.text("DuePayableAmount"),
                breakdown = settlement.childrenNamed("ApplicableTradeTax").map { tax ->
                    Row(
                        rate = tax.text("RateApplicablePercent"),
                        basis = tax.text("BasisAmount"),
                        tax = tax.text("CalculatedAmount"),
                    )
                },
                items = trx.childrenNamed("IncludedSupplyChainTradeLineItem").map { item ->
                    Item(
                        description = item.text("SpecifiedTradeProduct", "Name"),
                        quantity = item.text("SpecifiedLineTradeDelivery", "BilledQuantity"),
                        unit = item.text("SpecifiedLineTradeAgreement", "NetPriceProductTradePrice", "ChargeAmount"),
                        amount = item.text(
                            "SpecifiedLineTradeSettlement",
                            "SpecifiedTradeSettlementLineMonetarySummation",
                            "LineTotalAmount",
                        ),
                    )
                },
                // A CII credit note is a CrossIndustryInvoice with a credit note's type code (381 and its kin, UNTDID 1001).
                credit = root.text("ExchangedDocument", "TypeCode")?.let { it in CREDIT_NOTE_TYPES } == true,
            ),
        )
    }

    /** A CII date is `YYYYMMDD` with format 102; anything else is not a date this reader trusts. */
    private fun ciiDate(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.length != 8 || !trimmed.all { it.isDigit() }) return null
        return "${trimmed.substring(0, 4)}-${trimmed.substring(4, 6)}-${trimmed.substring(6, 8)}"
    }

    // ------------------------------------------------------------------ UBL

    private fun ubl(root: Element): FinancialRead {
        val currency = root.text("DocumentCurrencyCode")
        // BT-110 and its breakdown sit in the TaxTotal whose amount is in the document's currency. An invoice that also states
        // its tax in the accounting currency (BT-111) has a second TaxTotal, with no breakdown, which may come first.
        val taxTotals = root.childrenNamed("TaxTotal")
        val taxTotal = taxTotals.firstOrNull { total -> total.child("TaxAmount")?.let { it.currencyId() == currency } == true }
            ?: taxTotals.firstOrNull { it.child("TaxSubtotal") != null }
            ?: taxTotals.firstOrNull()
        return toRead(
            Fields(
                profile = root.text("CustomizationID"),
                number = root.text("ID"),
                issued = root.text("IssueDate"),
                due = root.text("DueDate"),
                currency = currency,
                seller = root.text("AccountingSupplierParty", "Party", "PartyName", "Name")
                    ?: root.text("AccountingSupplierParty", "Party", "PartyLegalEntity", "RegistrationName"),
                buyer = root.text("AccountingCustomerParty", "Party", "PartyName", "Name")
                    ?: root.text("AccountingCustomerParty", "Party", "PartyLegalEntity", "RegistrationName"),
                buyerReference = root.text("BuyerReference"),
                payeeAccount = root.text("PaymentMeans", "PayeeFinancialAccount", "ID"),
                lineTotal = root.text("LegalMonetaryTotal", "LineExtensionAmount"),
                taxBasis = root.text("LegalMonetaryTotal", "TaxExclusiveAmount"),
                taxTotal = taxTotal.text("TaxAmount"),
                grandTotal = root.text("LegalMonetaryTotal", "TaxInclusiveAmount"),
                amountDue = root.text("LegalMonetaryTotal", "PayableAmount"),
                breakdown = taxTotal?.childrenNamed("TaxSubtotal")?.map { sub ->
                    Row(
                        rate = sub.text("TaxCategory", "Percent"),
                        basis = sub.text("TaxableAmount"),
                        tax = sub.text("TaxAmount"),
                    )
                }.orEmpty(),
                items = (root.childrenNamed("InvoiceLine") + root.childrenNamed("CreditNoteLine")).map { line ->
                    Item(
                        description = line.text("Item", "Name"),
                        quantity = line.text("InvoicedQuantity") ?: line.text("CreditedQuantity"),
                        unit = line.text("Price", "PriceAmount"),
                        amount = line.text("LineExtensionAmount"),
                    )
                },
                credit = root.localName == "CreditNote",
            ),
        )
    }

    // ------------------------------------------------------------------ XML helpers

    private fun parse(bytes: ByteArray): Element? = runCatching {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        factory.isXIncludeAware = false
        // Where the parser supports it, a DOCTYPE is an error; where it does not, the text check above has already refused one.
        runCatching { factory.setFeature(DISALLOW_DOCTYPE, true) }
        factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
    }.getOrNull()

    private fun Element.childrenNamed(name: String): List<Element> {
        val out = ArrayList<Element>()
        var node: Node? = firstChild
        while (node != null) {
            if (node is Element && node.localName == name) out += node
            node = node.nextSibling
        }
        return out
    }

    private fun Element.child(name: String): Element? = childrenNamed(name).firstOrNull()

    /** The `currencyID` an amount element is written in, or null when it names none. */
    private fun Element.currencyId(): String? = getAttribute("currencyID").trim().takeIf { it.isNotEmpty() }

    /**
     * The amount among [amounts] written in [currency]: the one whose `currencyID` is that code, failing that one with no code,
     * failing that the first. Null when there is none.
     */
    private fun inCurrency(amounts: List<Element>, currency: String?): Element? =
        amounts.firstOrNull { currency != null && it.currencyId().equals(currency, ignoreCase = true) }
            ?: amounts.firstOrNull { it.currencyId() == null }
            ?: amounts.firstOrNull()

    /** The text of the element at the path [names], by local name, or null when there is none or it is empty. */
    private fun Element?.text(vararg names: String): String? {
        var current: Element? = this
        for (name in names) current = current?.child(name) ?: return null
        return current?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------ values

    /** The decimal text as minor units of a currency with [digits] decimal places, or null when it is not a number. */
    private fun minor(text: String?, digits: Int): Long? {
        val trimmed = text?.trim() ?: return null
        val number = runCatching { BigDecimal(trimmed) }.getOrNull() ?: return null
        if (number.precision() > MAX_PRECISION) return null
        return runCatching {
            // An amount with more decimals than its currency has is refused, not rounded: the value would be a guess (as in PaymentCodes).
            number.setScale(digits, RoundingMode.UNNECESSARY).movePointRight(digits).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
        }.getOrNull()
    }

    /** An ISO `yyyy-MM-dd` date, or null when the text is not one. */
    private fun isoDate(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }

    /** The profile's name from its guideline or customisation identifier. */
    private fun profileName(identifier: String?): String? {
        val id = identifier?.lowercase() ?: return null
        return when {
            "xrechnung" in id -> XRECHNUNG
            "zugferd" in id -> "ZUGFeRD"
            "factur-x" in id -> "Factur-X"
            "en16931" in id -> "EN 16931"
            else -> null
        }
    }

    /** The UNTDID 1001 document types EN 16931 counts as credit notes. */
    private val CREDIT_NOTE_TYPES: Set<String> = setOf("81", "83", "261", "262", "296", "308", "381", "396", "420", "458", "532")

    private const val XRECHNUNG: String = "XRechnung"
    private const val DEFAULT_CURRENCY: String = "EUR"
    private const val CERTAIN: Float = 1f
    private const val ROUNDING_MINOR: Long = 1L
    private const val MAX_PRECISION: Int = 18
    private const val DISALLOW_DOCTYPE: String = "http://apache.org/xml/features/disallow-doctype-decl"
}
