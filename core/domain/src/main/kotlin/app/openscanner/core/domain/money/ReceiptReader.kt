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
import app.openscanner.core.model.findAllIn
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/**
 * Reads the structured values of a receipt from the text OCR recorded (M2 6.2-01, FR-AI-008).
 *
 * The page is first read as printed rows: a recogniser that reads region by region gives a row's label and its amount as two
 * lines, and they are joined back into one ([rowsOf]). The vendor and the date come from the 2.3 extractor, which already reads a
 * letterhead and a date and grounds them; a receipt whose shop name has no company word and is not printed larger takes the first
 * plain name at the head of the page instead, which is where a receipt prints it. The rest is read here, one row at a time, by
 * rules that are stated, not learned:
 *
 * - a **total** is the amount at the end of a line with a total label (`Total`, `Summe`, `Montant total`); a label that says the
 *   amount is due, to pay or payable beats a plain `Total`, and a total near the foot of the page beats one near the top;
 * - a **subtotal** and a **tax** are read the same way from their own labels; a tax label that says the amount is already included
 *   (`incl. VAT`) or names a registration number is not a tax amount;
 * - a **line item** is a line with a trailing amount that has decimals and a description, above the totals, that is not a payment,
 *   change or label line; a quantity written first (`2 x`, `2×`) or after the description (`Cappuccino 2 x 3.50 7.00`) is kept as
 *   written, and a unit price before the amount is read.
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
        val rows = pages.map { page -> ExtractionPage(page.pageId, page.pageIndex, rowsOf(page.text)) }
        val lines = receiptLinesOf(rows)

        val firstCurrencyLine = lines.firstOrNull { Currencies.detect(it.text) != null }
        val printedCurrency = firstCurrencyLine?.let { Currencies.detect(it.text) }
        // A yen sign on a page whose totals carry decimals is the yuan: yen has no minor digits, so a total with decimals cannot be yen.
        val yuan = printedCurrency?.literal == YEN_SIGN && totalsWithDecimals(lines)
        val documentCurrency = printedCurrency?.let { currencyAs(it, yuan) }
        val digits = Currencies.minorDigits(documentCurrency?.code.orEmpty())

        val extraction = MetadataExtractor.extract(rows, dateOrderLocale(locale, documentCurrency?.code), today)
        var ungrounded = extraction.ungrounded
        val vendor = extraction.fields[MetadataField.ISSUER]?.toText() ?: heading(lines)
        val date = extraction.fields[MetadataField.DATE]?.toText()

        val totals = ArrayList<Candidate>()
        val subtotals = ArrayList<Candidate>()
        val taxes = ArrayList<Candidate>()
        lines.forEachIndexed { index, line ->
            val kind = kindOf(line.text)
            if (kind == LineKind.OTHER) return@forEachIndexed
            // A total line that names a count (`TOTAL 3 ITEMS 14.98`) states its money with decimals; the bare integer beside the
            // count word is the count, and a line with no amount but the count (`Total items 3`) is not a total.
            val countLine = kind == LineKind.TOTAL && ITEM_COUNT_LABEL.containsMatchIn(line.text)
            // A total whose label runs into its amount (`TOTAL14.98`) is read with the label's last letter blanked. Every position is kept,
            // so the box the amount is cited to is still the one on the page.
            val scanned = if (kind.isTotal) unglued(line.text) else line.text
            val amounts = MoneyParser.find(scanned, digits).let { found -> if (countLine) found.filter { it.hasDecimals } else found }
            // A total label with no amount on its own line takes the amount on the next line, as narrow receipts print it.
            val stated = statedAmount(kind, scanned, amounts)?.let { Stated(it, line, reduced = false) }
                ?: if (kind.isTotal && !countLine) nextLineAmount(lines, index, digits) else null
            if (stated == null) return@forEachIndexed
            val last = stated.found
            val amountLine = stated.line
            val lineCurrency = (Currencies.detect(line.text) ?: Currencies.detect(amountLine.text))?.let { currencyAs(it, yuan) }
            // A total is written with its decimals, or next to a currency mark. A currency with no minor digits (yen, won) never
            // prints decimals, so there an integer is the amount. A tax line is taken either way.
            if (!last.hasDecimals && lineCurrency == null && digits > 0 && kind != LineKind.TAX) return@forEachIndexed
            val box = amountLine.boxOf(last.start, last.end)
            if (box == null || !Grounding.literalAt(amountLine.page.text, box, last.literal)) {
                ungrounded += 1
                return@forEachIndexed
            }
            val position = if (amountLine.top > BOTTOM_HALF) BOTTOM_BONUS else 0f
            val base = if (stated.reduced) kind.base * NEXT_LINE_FACTOR else kind.base
            val candidate = Candidate(
                amount = ReadAmount(
                    minor = last.minor,
                    confidence = (base + position).coerceAtMost(1f),
                    pageIndex = amountLine.page.pageIndex,
                    box = box.toReadBox(),
                    literal = last.literal.trim(),
                ),
                lineIndex = index,
                line = amountLine,
                currency = lineCurrency,
            )
            when (kind) {
                LineKind.TOTAL_STRONG, LineKind.TOTAL -> totals += candidate
                LineKind.SUBTOTAL -> subtotals += candidate
                LineKind.TAX -> taxes += candidate
                LineKind.OTHER -> Unit
            }
        }

        val subtotal = pick(subtotals)?.amount?.takeIf { it.confidence >= MIN_CONFIDENCE }
        val (taxFound, taxUngrounded) = taxAmount(taxes, lines)
        val tax = taxFound?.takeIf { it.confidence >= MIN_CONFIDENCE }
        if (taxUngrounded) ungrounded += 1

        val chosenTotal = pickTotal(totals, subtotal, tax, lines, digits)
        val total = chosenTotal?.amount?.takeIf { it.confidence >= MIN_CONFIDENCE }

        // The currency the total's own line names; failing that, the first one the receipt names anywhere.
        val currencyFromTotal = chosenTotal?.let { candidate ->
            candidate.currency?.let { currencyText(it, candidate.line) }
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

    /**
     * An amount on a line, with the line it came from and the currency the line names, if it names one. [lineIndex] is the label's line
     * (the line the row starts on), and [line] the line the amount is written on, which is the next line for a label printed above its amount.
     */
    private class Candidate(
        val amount: ReadAmount,
        val lineIndex: Int,
        val line: ReceiptLine,
        val currency: Currencies.Detected?,
    )

    /** An amount a total or subtotal states: the amount, the line it is written on, and whether it came from the line after its label. */
    private class Stated(val found: MoneyParser.Found, val line: ReceiptLine, val reduced: Boolean)

    /** The candidate most worth keeping: the most confident, and of equal confidence the one lowest on the page. */
    private fun pick(candidates: List<Candidate>): Candidate? =
        candidates.maxWithOrNull(compareBy<Candidate> { it.amount.confidence }.thenBy { it.lineIndex })

    /**
     * The total the receipt states. Among the candidates within [NEAR_TOTAL] of the most confident one, those the rest of the receipt agrees with
     * win: the subtotal plus the tax makes the total, or the items above it add up to it. Of those the largest is taken, and then the one lowest on
     * the page. With none agreeing, the choice is the one it has always been (A12c-106).
     */
    private fun pickTotal(
        totals: List<Candidate>,
        subtotal: ReadAmount?,
        tax: ReadAmount?,
        lines: List<ReceiptLine>,
        digits: Int,
    ): Candidate? {
        val top = totals.maxOfOrNull { it.amount.confidence } ?: return null
        val near = totals.filter { top - it.amount.confidence <= NEAR_TOTAL + FLOAT_SLACK }
        val agreeing = near.filter { agrees(it, subtotal, tax, lines, digits) }
        return if (agreeing.isNotEmpty()) {
            agreeing.maxWithOrNull(compareBy<Candidate> { it.amount.minor }.thenBy { it.lineIndex })
        } else {
            pick(totals)
        }
    }

    /** True when the subtotal plus the tax is [candidate], or the items above it add up to it within rounding. */
    private fun agrees(candidate: Candidate, subtotal: ReadAmount?, tax: ReadAmount?, lines: List<ReceiptLine>, digits: Int): Boolean {
        val wanted = candidate.amount.minor
        if (subtotal != null && tax != null && abs(subtotal.minor + tax.minor - wanted) <= ROUNDING_MINOR) return true
        val items = readItems(lines, digits, candidate.lineIndex).items
        return items.isNotEmpty() && abs(items.sumOf { it.amountMinor } - wanted) <= items.size + ROUNDING_MINOR
    }

    /**
     * The amount on the line after a total label that has none, when that line is nothing but an amount with at most a currency mark beside
     * it. Narrow receipts print `TOTAL` above its figure; the amount is read at a lower confidence than one on the label's own line.
     */
    private fun nextLineAmount(lines: List<ReceiptLine>, index: Int, digits: Int): Stated? {
        val line = lines[index]
        val next = lines.getOrNull(index + 1)?.takeIf { it.page.pageIndex == line.page.pageIndex } ?: return null
        val found = MoneyParser.find(next.text, digits).singleOrNull() ?: return null
        val rest = next.text.substring(0, found.start) + next.text.substring(found.end)
        return if (TAIL.matches(rest.trim())) Stated(found, next, reduced = true) else null
    }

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

    /**
     * The amount a line states. A total or subtotal that also names a tax clause (`Summe 12,50 EUR inkl. 19% MwSt. 1,99`) states its own
     * amount before that clause, so the last amount before the clause is taken, and the tax figure after it is not read as the total.
     * With no clause, or no amount before it, the line's last amount is taken, as a total written after its label always has been.
     */
    private fun statedAmount(kind: LineKind, text: String, amounts: List<MoneyParser.Found>): MoneyParser.Found? {
        val clause = if (kind == LineKind.TAX) null else TAX_CLAUSE.find(text)?.range?.first
        val beforeClause = if (clause == null) null else amounts.lastOrNull { it.end <= clause }
        return beforeClause ?: amounts.lastOrNull()
    }

    private enum class LineKind(val base: Float) {
        TOTAL_STRONG(STRONG_TOTAL),
        TOTAL(GENERIC_TOTAL),
        SUBTOTAL(SUBTOTAL_BASE),
        TAX(TAX_BASE),
        OTHER(0f),
        ;

        val isTotal: Boolean get() = this == TOTAL_STRONG || this == TOTAL
    }

    private fun kindOf(text: String): LineKind {
        if (SUBTOTAL_LABEL.containsMatchIn(text)) return LineKind.SUBTOTAL
        val isTax = TAX_LABEL.containsMatchIn(text) &&
            !INCLUDED_LABEL.containsMatchIn(text) &&
            !TAX_NUMBER_LABEL.containsMatchIn(text) &&
            (!TOTAL_LABEL.containsMatchIn(text) || TAX_TOTAL_LABEL.containsMatchIn(text))
        if (isTax) return LineKind.TAX
        if (taxIncludedInTotal(text)) return LineKind.OTHER
        val strong = STRONG_TOTAL_LABEL.containsMatchIn(text)
        val generic = TOTAL_LABEL.containsMatchIn(text)
        // Savings, discounts, tenders and payments carry a total label too (`Total savings 2.00`); they are not the total.
        if ((strong || generic) && NOT_A_TOTAL.containsMatchIn(text)) return LineKind.OTHER
        if (strong) return LineKind.TOTAL_STRONG
        if (generic) return LineKind.TOTAL
        return LineKind.OTHER
    }

    /**
     * True when a tax word comes before the total word and the line says the amount is included, as `GST included in total 1.36` does. That
     * figure is the tax inside the total, not the total, and a total word after it does not make it one (A12c-106).
     */
    private fun taxIncludedInTotal(text: String): Boolean {
        val tax = TAX_LABEL.find(text)?.range?.first ?: return false
        val total = TOTAL_LABEL.find(text)?.range?.first ?: return false
        return tax < total && INCLUDED_LABEL.containsMatchIn(text)
    }

    /**
     * True when a total on the page is written with two decimals. A yen sign on such a page is the yuan, since yen has no decimals (A12c-109).
     */
    private fun totalsWithDecimals(lines: List<ReceiptLine>): Boolean =
        lines.any { line ->
            kindOf(line.text).isTotal && MoneyParser.find(unglued(line.text), TWO_DIGITS).any { it.hasDecimals }
        }

    /** The currency a printed symbol stands for. A yen sign is the yuan on a page whose totals carry decimals (A12c-109). */
    private fun currencyAs(detected: Currencies.Detected, yuan: Boolean): Currencies.Detected =
        if (yuan && detected.literal == YEN_SIGN && detected.code == "JPY") {
            Currencies.Detected(YUAN_CODE, Currencies.UNSURE, YEN_SIGN)
        } else {
            detected
        }

    /**
     * The locale whose day and month order is used for a numeric date both of whose first parts are 12 or less (A12c-110). A part over 12
     * settles the order by itself, whatever the locale says. Otherwise the currency the receipt prints says where it was written, and only then
     * the phone's locale: a pound, euro, rupee or Australian dollar is day first, a dollar is month first.
     */
    private fun dateOrderLocale(locale: Locale, currency: String?): Locale = when (currency.orEmpty()) {
        in DAY_FIRST_CURRENCIES -> Locale.UK
        USD_CODE -> Locale.US
        else -> locale
    }

    /**
     * [text] with the last letter of a total word blanked when a digit runs straight on from it (`TOTAL14.98`, as OCR sometimes joins a label to
     * its amount). The text keeps its length, so every position in it is still the position on the page.
     */
    private fun unglued(text: String): String {
        val glued = GLUED_TOTAL.findAllIn(text).toList()
        if (glued.isEmpty()) return text
        val chars = text.toCharArray()
        glued.forEach { chars[it.range.last] = ' ' }
        return String(chars)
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

    // ------------------------------------------------------------------ the shop's name

    /**
     * The shop's name as a receipt prints it: the first row at the head of the first page that is a short name, with no digits to
     * speak of and none of the words of an address, a tax number, a date or a total. Only the first such row is taken; a receipt
     * that starts with something else has no vendor read rather than a guessed one.
     */
    private fun heading(lines: List<ReceiptLine>): ReadText? {
        val firstPage = lines.firstOrNull()?.page?.pageIndex ?: return null
        val line = lines.firstOrNull { it.page.pageIndex == firstPage && it.top < HEADING_AREA } ?: return null
        val text = line.text.trim()
        val fits = text.count(Char::isLetter) >= MIN_HEADING_LETTERS &&
            text.count(Char::isDigit) < MAX_HEADING_DIGITS &&
            text.split(' ').size <= MAX_HEADING_WORDS &&
            !text.first().isDigit() &&
            !HEADING_REJECT.containsMatchIn(text)
        if (!fits) return null
        val box = line.boxOf(0, line.text.length) ?: return null
        if (!Grounding.literalAt(line.page.text, box, text)) return null
        return ReadText(
            value = text,
            confidence = HEADING_CONFIDENCE,
            pageIndex = line.page.pageIndex,
            box = box.toReadBox(),
            literal = text,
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
            val amounts = itemAmounts(text, digits)
            val last = amounts.lastOrNull() ?: return@forEachIndexed
            if (!last.hasDecimals) return@forEachIndexed
            // The amount ends the line: what follows it may only be a tax code letter or a currency code.
            if (!TAIL.matches(text.substring(last.end).trim())) return@forEachIndexed
            val head = text.substring(0, last.start).trim()
            val quantity = QUANTITY_FIRST.find(head)
            val afterQuantity = quantity?.groupValues?.get(2)
            // A unit price straight after the quantity, `2 x 1,79 Butter 3,58`, is the unit price and is kept out of the name.
            val leadingUnit = afterQuantity?.let { UNIT_FIRST.find(it) }
            // A price column before the amount: `Cappuccino 2 x 3.50 7.00`, `Printer paper 2 24.90 49.80`, `Toner 89.00 89.00`.
            val priced = if (quantity == null) PRICE_BEFORE.find(head) else null
            // A currency mark before the amount (`Tea ¥6.50`) is not part of the name.
            val description = (leadingUnit?.groupValues?.get(2) ?: afterQuantity ?: priced?.groupValues?.get(1) ?: head)
                .trim().trimEnd('×', '*', '-', ':', '¥', '€', '£', '$', '₹', ' ')
            if (description.count { it.isLetter() } < MIN_DESCRIPTION_LETTERS) return@forEachIndexed
            val box = line.boxOf(last.start, last.end)
            if (box == null || !Grounding.literalAt(line.page.text, box, last.literal)) {
                ungrounded += 1
                return@forEachIndexed
            }
            val quantityText = quantity?.groupValues?.get(1) ?: priced?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }
            // With a quantity first, the unit price is the amount before the line's amount, and it needs a third amount to be there:
            // "2 x Butter 1,79" has the quantity and the price only, so its unit price is not read. A price column is that amount.
            // A unit price written after the quantity, "2 x 1,79 Butter 3,58", is read from there instead.
            val unit = when {
                priced != null && amounts.size >= 2 -> amounts[amounts.size - 2]
                leadingUnit != null -> MoneyParser.find(leadingUnit.groupValues[1], digits).lastOrNull()
                quantity != null && amounts.size >= 3 -> amounts[amounts.size - 2]
                else -> null
            }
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

    /**
     * The amounts on an item line, found as [MoneyParser.find] finds them, except that a figure written with a space as its thousands
     * separator (`1 189.00`) with another amount after it is a quantity and a price: the space is a column gap. Without this, `Toner 1 189.00
     * 189.00` read the unit price as 1189.00. The replacement keeps every position, so the boxes and the literal the item is cited to are the
     * page's own; only the amounts come from the replaced text, and the last amount, which is never replaced, is the item's amount.
     */
    private fun itemAmounts(text: String, digits: Int): List<MoneyParser.Found> {
        val found = MoneyParser.find(text, digits)
        val split = found.dropLast(1).filter { it.hasDecimals && it.literal.contains(' ') }
        if (split.isEmpty()) return found
        val chars = text.toCharArray()
        split.forEach { amount -> for (at in amount.start until amount.end) if (chars[at] == ' ') chars[at] = COLUMN_GAP }
        return MoneyParser.find(String(chars), digits)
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
    private const val HEADING_AREA: Float = 0.25f
    private const val HEADING_CONFIDENCE: Float = 0.6f
    private const val MIN_HEADING_LETTERS: Int = 3
    private const val MAX_HEADING_DIGITS: Int = 3
    private const val MAX_HEADING_WORDS: Int = 6

    /** How far below the most confident total a candidate may sit and still be weighed by the arithmetic (A12c-106). */
    private const val NEAR_TOTAL: Float = 0.1f

    /** Float slack for [NEAR_TOTAL], so a candidate exactly 0.1 below the top is inside it. */
    private const val FLOAT_SLACK: Float = 0.001f

    /** The confidence a total read from the line after its label keeps, as a share of the label's own (A12c-108). */
    private const val NEXT_LINE_FACTOR: Float = 0.85f

    private const val TWO_DIGITS: Int = 2
    private const val COLUMN_GAP: Char = '|'
    private const val YEN_SIGN: String = "¥"
    private const val YUAN_CODE: String = "CNY"
    private const val USD_CODE: String = "USD"
    private val DAY_FIRST_CURRENCIES: Set<String> = setOf("GBP", "EUR", "INR", "AUD")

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

    /** Where a line says the amount is already part of a tax figure: the included labels and the tax words after them. */
    private val TAX_CLAUSE =
        Regex("""(?i)(\bincl\b|\binkl\b|\binclud|\binclus|brutto|\bgross\b|\binc\.|\bvat\b|\btax\b|\bmwst\b|mehrwertsteuer)""")

    private val TAX_TOTAL_LABEL = Regex("""(?i)(total\s+(?:vat|tax|mwst)|(?:vat|tax|mwst|mehrwertsteuer)\s+total)""")

    private val STRONG_TOTAL_LABEL = Regex(
        """(?i)(grand\s+total|total\s+due|amount\s+due|balance\s+due|amount\s+payable|total\s+payable|to\s+pay|zu\s+zahlen|gesamtbetrag|endbetrag|total\s+ttc|montant\s+(?:total|à\s+payer)|total\s+a\s+pagar|importo\s+totale|totale\s+da\s+pagare|total\s+(?:eur|chf|usd|gbp|inr|jpy)|total\s+amount|te\s+betalen|valor\s+total|importe\s+a\s+pagar)""",
    )

    /** A total label, also where a digit runs straight on from it (`TOTAL14.98`, which OCR joins when the gap is narrow). */
    @Suppress("ktlint:standard:max-line-length")
    private val TOTAL_LABEL =
        Regex("""(?i)(\bt[o0]tal(?:\b|(?=\d))|summe|gesamt|\btotale\b|\bimporte\b|\bmontant\b|\bbetrag\b|\bsaldo\b|totaal|valor\s+total|कुल)""")

    /** The total words a digit may run straight on from, which [unglued] blanks. */
    private val GLUED_TOTAL = Regex("""(?i)\b(?:t[o0]tal|summe|gesamt|totale|totaal)(?=\d)""")

    /**
     * Words that say a line with a total word is about money that is not the total: savings, a discount, a tender, a payment, points, a gratuity
     * or rounding. `Total savings 2.00` is not the amount the person pays.
     */
    private val NOT_A_TOTAL = Regex("""(?i)(saving|discount|tender|\bpaid\b|points|gratuity|rounding|rabatt|ersparnis|gespart)""")

    private val ITEM_COUNT_LABEL = Regex("""(?i)(items?\b|articles?\b|artikel|pieces|\bqty\b|quantity|anzahl|st[üu]ck|\bcount\b)""")

    /** Lines that are never items: payments, change, totals, taxes, the receipt's own words, and rounding. */
    private val ITEM_EXCLUDED = Regex(
        """(?i)(t[o0]tal|subtotal|sub\s+total|summe|gesamt|zwischensumme|\bvat\b|\btax\b|mwst|mehrwertsteuer|\bgst\b|\bcgst\b|\bsgst\b|\bigst\b|umsatzsteuer|impuesto|\btaxes\b|\btva\b|\biva\b|\bmoms\b|\bust\b|\bchange\b|\bcash\b|\bbar\b|\bcard\b|\bvisa\b|mastercard|\bamex\b|\bbalance\b|tendered|\btender\b|\bpaid\b|bezahlt|r[üu]ckgeld|wechselgeld|rounding|rundung|\btip\b|gegeben|payment|zahlung|kartenzahlung|amount\s+due|to\s+pay|netto|brutto|saldo|thank|danke|merci|gracias|grazie|receipt|invoice|rechnung|kassenbon|\bbon\b|points|cashback|taxable|imponibile|subtotaal|totaal|\bbtw\b|\bimposta\b|\bimposto\b|incluso|pagar|cambio|vuelto|\bresto\b)""",
    )

    /** Words that say a row at the head of a receipt is not the shop's name. */
    private val HEADING_REJECT = Regex(
        """(?i)(?<!\p{L})(receipt|quittung|kassenbon|beleg|invoice|rechnung|facture|factura|bill|welcome|willkommen|bienvenue|date|datum|time|uhrzeit|total|summe|vat|tax|mwst|ust|tel|phone|fax|street|str|strasse|straße|road|avenue|table|tisch|order|cashier|kasse)(?!\p{L})|@|www\.|https?://""",
    )

    /**
     * A description followed by a price column: group 1 the description (it has a letter), group 2 a quantity if one is written,
     * then the unit price with its decimals, which ends the text it is matched against.
     */
    private val PRICE_BEFORE = Regex("""^(.*?\p{L}.*?)\s+(?:(\d+)\s*[xX×*]?\s+)?(\d{1,3}(?:[.,' ]\d{3})*[.,]\d{2})$""")

    /** A quantity written before a description: `2 x Coffee`, `2× Coffee`. Group 1 is the quantity, group 2 the rest. */
    private val QUANTITY_FIRST = Regex("""^(\d+(?:[.,]\d+)?)\s*[xX×*]\s*(.*)$""")

    /**
     * A unit price written straight after the quantity, before the description: `2 x 1,79 Butter`. Group 1 is the price, group 2 the
     * description that follows it.
     */
    private val UNIT_FIRST = Regex("""^(\d{1,3}(?:[.,' ]\d{3})*[.,]\d{2})\s+(.*)$""")

    /** What may follow an item's amount: nothing, a tax code letter, a currency code or a currency symbol, up to three of them. */
    private val TAIL = Regex("""^[A-Za-z*€£$¥₹]{0,3}$""")
}
