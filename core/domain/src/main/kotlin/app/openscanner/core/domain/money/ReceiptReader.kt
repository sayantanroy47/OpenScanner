// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.Grounding
import app.openscanner.core.domain.extract.MetadataExtractor
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadBox
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadLine
import app.openscanner.core.model.ReadText
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/**
 * Reads the structured values of a receipt from the text OCR recorded (M2 6.2-01, FR-AI-008).
 *
 * The vendor and the date come from the 2.3 extractor, which already reads a letterhead and a date and grounds them. The rest is
 * read here, one line at a time, by rules that are stated, not learned:
 *
 * - a **total** is the amount at the end of a line with a total label (`Total`, `Summe`, `Montant total`); a label that says the
 *   amount is due, to pay or payable beats a plain `Total`, and a total near the foot of the page beats one near the top;
 * - a **subtotal** and a **tax** are read the same way from their own labels; a tax label that says the amount is already included
 *   (`incl. VAT`) or names a registration number is not a tax amount;
 * - a **line item** is a line with a trailing amount that has decimals and a description, above the totals, that is not a payment,
 *   change or label line; a quantity written first (`2 x`, `2×`) is kept as written, and a unit price before the amount is read.
 *
 * Every amount is grounded on the page inside the box it is cited to (NFR-AI-001). A candidate that does not pass is dropped and
 * counted, never corrected. Then the numbers are checked against each other ([CheckRule]): the items against a printed subtotal,
 * the total, or the total less the tax, and the subtotal plus the tax against the total, each within rounding. A failed check
 * flags the read; the read is not changed to make the check pass.
 */
object ReceiptReader {
    /** The least confidence a value needs to be kept, as for the 2.3 extractor. */
    const val MIN_CONFIDENCE: Float = 0.5f

    /** The most line items one receipt is read to; the first ones are kept. */
    const val MAX_LINE_ITEMS: Int = 200

    /** Reads [pages] of one document as a receipt. [today] bounds which dates are plausible, as in the 2.3 extractor. */
    fun read(pages: List<ExtractionPage>, locale: Locale, today: LocalDate): FinancialRead {
        val lines = receiptLinesOf(pages)
        val extraction = MetadataExtractor.extract(pages, locale, today)
        var ungrounded = extraction.ungrounded
        val vendor = extraction.fields[MetadataField.ISSUER]?.toText()
        val date = extraction.fields[MetadataField.DATE]?.toText()

        val firstCurrencyLine = lines.firstOrNull { Currencies.detect(it.text) != null }
        val documentCurrency = firstCurrencyLine?.let { Currencies.detect(it.text) }
        val digits = Currencies.minorDigits(documentCurrency?.code.orEmpty())

        val totals = ArrayList<Candidate>()
        val subtotals = ArrayList<Candidate>()
        val taxes = ArrayList<Candidate>()
        lines.forEachIndexed { index, line ->
            val last = MoneyParser.find(line.text, digits).lastOrNull() ?: return@forEachIndexed
            val kind = kindOf(line.text)
            if (kind == LineKind.OTHER) return@forEachIndexed
            val lineCurrency = Currencies.detect(line.text)
            // A total is written with its decimals, or next to a currency mark. A bare integer on a total line is a count
            // (`Total items 3`), and a count is not an amount. A tax line is taken either way.
            if (!last.hasDecimals && lineCurrency == null && kind != LineKind.TAX) return@forEachIndexed
            val box = line.boxOf(last.start, last.end)
            if (box == null || !Grounding.literalAt(line.page.text, box, last.literal)) {
                ungrounded += 1
                return@forEachIndexed
            }
            val position = if (line.top > BOTTOM_HALF) BOTTOM_BONUS else 0f
            val candidate = Candidate(
                amount = ReadAmount(
                    minor = last.minor,
                    confidence = (kind.base + position).coerceAtMost(1f),
                    pageIndex = line.page.pageIndex,
                    box = box.toReadBox(),
                    literal = last.literal.trim(),
                ),
                lineIndex = index,
                currency = lineCurrency,
            )
            when (kind) {
                LineKind.TOTAL_STRONG, LineKind.TOTAL -> totals += candidate
                LineKind.SUBTOTAL -> subtotals += candidate
                LineKind.TAX -> taxes += candidate
                LineKind.OTHER -> Unit
            }
        }

        val chosenTotal = pick(totals)
        val total = chosenTotal?.amount?.takeIf { it.confidence >= MIN_CONFIDENCE }
        val subtotal = pick(subtotals)?.amount?.takeIf { it.confidence >= MIN_CONFIDENCE }
        val (taxFound, taxUngrounded) = taxAmount(taxes, lines)
        val tax = taxFound?.takeIf { it.confidence >= MIN_CONFIDENCE }
        if (taxUngrounded) ungrounded += 1

        // The currency the total's own line names; failing that, the first one the receipt names anywhere.
        val currencyFromTotal = chosenTotal?.let { candidate ->
            candidate.currency?.let { currencyText(it, lines.getOrNull(candidate.lineIndex)) }
        }
        val currencyFromDocument = documentCurrency?.let { currencyText(it, firstCurrencyLine) }
        val currency = (currencyFromTotal ?: currencyFromDocument)?.takeIf { it.confidence >= MIN_CONFIDENCE }

        val itemRead = readItems(lines, digits, chosenTotal?.lineIndex ?: lines.size)
        ungrounded += itemRead.ungrounded

        return FinancialRead(
            source = FinancialSource.OCR,
            vendor = vendor,
            date = date,
            currency = currency,
            total = total,
            subtotal = subtotal,
            tax = tax,
            lines = itemRead.items,
            checks = checks(itemRead.items, total, subtotal, tax, date, vendor),
            ungrounded = ungrounded,
        )
    }

    // ------------------------------------------------------------------ amounts on lines

    /** An amount on a line, with the line it came from and the currency the line names, if it names one. */
    private class Candidate(
        val amount: ReadAmount,
        val lineIndex: Int,
        val currency: Currencies.Detected?,
    )

    /** The candidate most worth keeping: the most confident, and of equal confidence the one lowest on the page. */
    private fun pick(candidates: List<Candidate>): Candidate? =
        candidates.maxWithOrNull(compareBy<Candidate> { it.amount.confidence }.thenBy { it.lineIndex })

    /**
     * The tax the receipt states. A printed total of the tax is the value; so is a receipt with one tax line. Several rate lines with no
     * printed total are not a value on the page, so their sum is not reported: the second part of the result is true, and the caller
     * counts that as ungrounded (NFR-AI-001).
     */
    private fun taxAmount(taxes: List<Candidate>, lines: List<ReceiptLine>): Pair<ReadAmount?, Boolean> {
        if (taxes.isEmpty()) return null to false
        val printedTotal = taxes.filter { candidate ->
            lines.getOrNull(candidate.lineIndex)?.text?.let { TAX_TOTAL_LABEL.containsMatchIn(it) } == true
        }
        val chosen = when {
            printedTotal.isNotEmpty() -> pick(printedTotal)
            taxes.size == 1 -> taxes.single()
            else -> null
        }
        return if (chosen != null) chosen.amount to false else null to true
    }

    private enum class LineKind(val base: Float) {
        TOTAL_STRONG(STRONG_TOTAL),
        TOTAL(GENERIC_TOTAL),
        SUBTOTAL(SUBTOTAL_BASE),
        TAX(TAX_BASE),
        OTHER(0f),
    }

    private fun kindOf(text: String): LineKind {
        if (SUBTOTAL_LABEL.containsMatchIn(text)) return LineKind.SUBTOTAL
        val isTax = TAX_LABEL.containsMatchIn(text) &&
            !INCLUDED_LABEL.containsMatchIn(text) &&
            !TAX_NUMBER_LABEL.containsMatchIn(text) &&
            (!TOTAL_LABEL.containsMatchIn(text) || TAX_TOTAL_LABEL.containsMatchIn(text))
        if (isTax) return LineKind.TAX
        if (STRONG_TOTAL_LABEL.containsMatchIn(text)) return LineKind.TOTAL_STRONG
        if (TOTAL_LABEL.containsMatchIn(text) && !ITEM_COUNT_LABEL.containsMatchIn(text)) return LineKind.TOTAL
        return LineKind.OTHER
    }

    private fun currencyText(detected: Currencies.Detected, line: ReceiptLine?): ReadText {
        val box = line?.let { l ->
            val start = l.text.indexOf(detected.literal)
            if (start < 0) null else l.boxOf(start, start + detected.literal.length)
        }
        return ReadText(
            value = detected.code,
            confidence = detected.confidence,
            pageIndex = line?.page?.pageIndex ?: 0,
            box = box?.toReadBox(),
            literal = detected.literal,
        )
    }

    // ------------------------------------------------------------------ items

    private class ItemRead(val items: List<ReadLine>, val ungrounded: Int)

    /** The lines above the totals that are items: a description, a trailing amount with decimals, and no payment or label words. */
    private fun readItems(lines: List<ReceiptLine>, digits: Int, totalIndex: Int): ItemRead {
        val items = ArrayList<ReadLine>()
        var ungrounded = 0
        lines.forEachIndexed { index, line ->
            if (index >= totalIndex || items.size >= MAX_LINE_ITEMS) return@forEachIndexed
            val text = line.text
            if (ITEM_EXCLUDED.containsMatchIn(text)) return@forEachIndexed
            val amounts = MoneyParser.find(text, digits)
            val last = amounts.lastOrNull() ?: return@forEachIndexed
            if (!last.hasDecimals) return@forEachIndexed
            // The amount ends the line: what follows it may only be a tax code letter or a currency code.
            if (!TAIL.matches(text.substring(last.end).trim())) return@forEachIndexed
            val head = text.substring(0, last.start).trim()
            val quantity = QUANTITY_FIRST.find(head)
            val description = (quantity?.groupValues?.get(2) ?: head).trim().trimEnd('×', '*', '-', ':', ' ')
            if (description.count { it.isLetter() } < MIN_DESCRIPTION_LETTERS) return@forEachIndexed
            val box = line.boxOf(last.start, last.end)
            if (box == null || !Grounding.literalAt(line.page.text, box, last.literal)) {
                ungrounded += 1
                return@forEachIndexed
            }
            val quantityText = quantity?.groupValues?.get(1)
            // With a quantity, the unit price is the amount before the line's amount, and it needs a third amount to be there:
            // "2 x Butter 1,79" has the quantity and the price only, so its unit price is not read.
            val unit = if (quantityText != null && amounts.size >= 3) amounts[amounts.size - 2] else null
            items += ReadLine(
                description = description,
                quantityText = quantityText,
                unitMinor = unit?.minor,
                amountMinor = last.minor,
                pageIndex = line.page.pageIndex,
                box = box.toReadBox(),
            )
        }
        return ItemRead(items, ungrounded)
    }

    // ------------------------------------------------------------------ checks

    /**
     * The arithmetic and the required fields (FR-AI-008: "Total = Σ lines + tax, or flagged").
     *
     * The items are checked against whichever base the receipt gives: a printed subtotal, the total (a receipt whose prices already
     * include the tax), or the total less the tax. The tolerance is one minor unit per line plus one, which is what rounding each
     * price to the cent can do.
     */
    private fun checks(
        items: List<ReadLine>,
        total: ReadAmount?,
        subtotal: ReadAmount?,
        tax: ReadAmount?,
        date: ReadText?,
        vendor: ReadText?,
    ): List<ReadCheck> {
        val checks = ArrayList<ReadCheck>()
        if (items.isNotEmpty()) {
            val sum = items.sumOf { it.amountMinor }
            val tolerance = items.size + ROUNDING_MINOR
            val bases = listOfNotNull(
                subtotal?.minor,
                total?.minor,
                total?.let { t -> tax?.let { t.minor - it.minor } },
            )
            if (bases.isNotEmpty()) {
                checks += ReadCheck(CheckRule.LINES_SUM, bases.any { abs(sum - it) <= tolerance })
            }
        }
        if (subtotal != null && tax != null && total != null) {
            checks += ReadCheck(CheckRule.TOTAL_ADDS_UP, abs(subtotal.minor + tax.minor - total.minor) <= ROUNDING_MINOR)
        }
        checks += ReadCheck(CheckRule.REQUIRED_FIELD, total != null, detail = "total")
        checks += ReadCheck(CheckRule.REQUIRED_FIELD, date != null, detail = "date")
        checks += ReadCheck(CheckRule.REQUIRED_FIELD, vendor != null, detail = "vendor")
        return checks
    }

    // ------------------------------------------------------------------ shared

    private const val BOTTOM_HALF: Float = 0.5f
    private const val BOTTOM_BONUS: Float = 0.05f
    private const val STRONG_TOTAL: Float = 0.85f
    private const val GENERIC_TOTAL: Float = 0.7f
    private const val SUBTOTAL_BASE: Float = 0.75f
    private const val TAX_BASE: Float = 0.7f
    private const val ROUNDING_MINOR: Long = 1L
    private const val MIN_DESCRIPTION_LETTERS: Int = 2

    private fun PageBox.toReadBox(): ReadBox = ReadBox(left, top, right, bottom)

    private fun ExtractedField.toText(): ReadText = ReadText(
        value = value,
        confidence = confidence,
        pageIndex = pageIndex,
        box = box.toReadBox(),
        literal = literal,
    )

    private val SUBTOTAL_LABEL = Regex(
        """(?i)(sub\s?-?\s?total|zwischensumme|sous[\s-]?total|nettobetrag|\bnetto\b|net\s+(?:amount|total)|total\s+net|excl\.?\s*(?:vat|tax|mwst)|ohne\s+mwst|hors\s+taxes?|ex\s+vat|subtotaal|taxable\s+value|base\s+imponible|imponibile)""",
    )

    private val TAX_LABEL = Regex(
        """(?i)(\bvat\b|\btax\b|\bgst\b|\bigst\b|\bcgst\b|\bsgst\b|\bmwst\b|mehrwertsteuer|\bust\b|umsatzsteuer|\biva\b|\btva\b|\bmoms\b|sales\s+tax|\btaxes\b|\bbtw\b|\bimposta\b|\bimposto\b|\bimpuesto\b)""",
    )

    private val TAX_NUMBER_LABEL = Regex(
        """(?i)(vat\s*(?:no|nr|id|number|reg)|tax\s*(?:id|no|number|nr)|\btin\b|steuernummer|ust-?id|gst\s*(?:no|in|number|identification|reg)|registration|reg\.?\s*no|\b[a-z]{2}\d{8,}\b)""",
    )

    private val INCLUDED_LABEL = Regex("""(?i)(\bincl\b|\binkl\b|\binclud|\binclus|brutto|\bgross\b|\binc\.)""")

    private val TAX_TOTAL_LABEL = Regex("""(?i)(total\s+(?:vat|tax|mwst)|(?:vat|tax|mwst|mehrwertsteuer)\s+total)""")

    private val STRONG_TOTAL_LABEL = Regex(
        """(?i)(grand\s+total|total\s+due|amount\s+due|balance\s+due|amount\s+payable|total\s+payable|to\s+pay|zu\s+zahlen|gesamtbetrag|endbetrag|total\s+ttc|montant\s+(?:total|à\s+payer)|total\s+a\s+pagar|importo\s+totale|totale\s+da\s+pagare|total\s+(?:eur|chf|usd|gbp|inr|jpy)|total\s+amount|te\s+betalen|valor\s+total|importe\s+a\s+pagar)""",
    )

    private val TOTAL_LABEL = Regex("""(?i)(\btotal\b|summe|gesamt|\btotale\b|\bimporte\b|\bmontant\b|\bbetrag\b|\bsaldo\b|totaal|valor\s+total|कुल)""")

    private val ITEM_COUNT_LABEL = Regex("""(?i)(items?\b|articles?\b|artikel|pieces|\bqty\b|quantity|anzahl|st[üu]ck|\bcount\b)""")

    /** Lines that are never items: payments, change, totals, taxes, the receipt's own words, and rounding. */
    private val ITEM_EXCLUDED = Regex(
        """(?i)(total|subtotal|sub\s+total|summe|gesamt|zwischensumme|\bvat\b|\btax\b|mwst|mehrwertsteuer|\bgst\b|\bcgst\b|\bsgst\b|\bigst\b|umsatzsteuer|impuesto|\btaxes\b|\btva\b|\biva\b|\bmoms\b|\bust\b|\bchange\b|\bcash\b|\bbar\b|\bcard\b|\bvisa\b|mastercard|\bamex\b|\bbalance\b|tendered|\btender\b|\bpaid\b|bezahlt|r[üu]ckgeld|wechselgeld|rounding|rundung|\btip\b|gegeben|payment|zahlung|kartenzahlung|amount\s+due|to\s+pay|netto|brutto|saldo|thank|danke|merci|gracias|grazie|receipt|invoice|rechnung|kassenbon|\bbon\b|points|cashback|taxable|imponibile|subtotaal|totaal|\bbtw\b|\bimposta\b|\bimposto\b|incluso|pagar|cambio|vuelto|\bresto\b)""",
    )

    /** A quantity written before a description: `2 x Coffee`, `2× Coffee`. Group 1 is the quantity, group 2 the rest. */
    private val QUANTITY_FIRST = Regex("""^(\d+(?:[.,]\d+)?)\s*[xX×*]\s*(.*)$""")

    /** What may follow an item's amount: nothing, a tax code letter, a currency code or a currency symbol, up to three of them. */
    private val TAIL = Regex("""^[A-Za-z*€£$¥₹]{0,3}$""")
}
