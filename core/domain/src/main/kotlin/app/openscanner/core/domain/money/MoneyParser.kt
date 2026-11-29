// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.findAllIn
import app.openscanner.core.model.replaceEach

/**
 * Reads money amounts as receipts and invoices print them (FR-AI-008).
 *
 * The two conventions are `1,234.56` (points for decimals, commas for thousands) and `1.234,56` (the other way round), and a
 * receipt may print either, with a space or an apostrophe for thousands. The decimal separator is the one that is followed by
 * the currency's minor digits or fewer; a separator followed by exactly three digits is a thousands separator, so `1,234` is one
 * thousand two hundred and thirty-four, and `1,23` is one and twenty-three hundredths.
 *
 * An amount is returned in minor units, so `12,50` in EUR is `1250` and `1234` in JPY is `1234`. A value with more decimals than
 * the currency has is not an amount of that currency and is refused rather than rounded.
 */
object MoneyParser {
    /** An amount found in a line of text: its value in minor units and where in the line it was written. */
    data class Found(
        val minor: Long,
        val start: Int,
        val end: Int,
        /** The text exactly as written, sign and separators included. */
        val literal: String,
        /** True when the amount had a decimal part (`12,50`, not `1250`), which a total and a quantity are told apart by. */
        val hasDecimals: Boolean,
    )

    /** Every amount in [line], in order, that is not part of a date, a percentage, a code or a word. */
    fun find(line: String, digits: Int): List<Found> {
        val out = ArrayList<Found>()
        AMOUNT.findAllIn(line).forEach { match ->
            val literal = match.value
            if (match.range.last + 1 < line.length && line[match.range.last + 1] == '%') return@forEach
            val decoded = decode(match, digits) ?: return@forEach
            out += Found(
                minor = decoded.first,
                start = match.range.first,
                end = match.range.last + 1,
                literal = literal,
                hasDecimals = decoded.second,
            )
        }
        return out
    }

    /** The amount [text] is, when the whole of it is one amount with an optional currency mark around it; null otherwise. */
    fun parseWhole(text: String, digits: Int): Long? {
        val trimmed = text.trim()
        // Taking a mark away can leave a space at either end (`€ 12,50`, `12,50 EUR`), and that space is not part of the amount.
        val stripped = stripCurrency(trimmed).trim()
        val found = find(stripped, digits).singleOrNull() ?: return null
        return found.minor.takeIf { found.start == 0 && found.end == stripped.length }
    }

    /**
     * Decodes one match into minor units and whether it had a decimal part, or null when it does not fit [digits] decimal places.
     */
    private fun decode(match: MatchResult, digits: Int): Pair<Long, Boolean>? {
        val sign = if (match.groupValues[1].isNotEmpty()) -1L else 1L
        var whole = match.groupValues[2]
        var separator = match.groupValues[3]
        var fraction = match.groupValues[4]
        // The thousands groups are greedy, so `1.234,567` arrives as one integer with a third group `,567`. The point has already
        // shown the thousands separator, so a different last mark (a comma here) is the decimal one and its digits are the fraction.
        val marks = whole.filterNot { it.isDigit() }
        if (separator.isEmpty() && marks.length > 1 && marks.last() in ".," && marks.last() != marks.first()) {
            val at = whole.lastIndexOf(marks.last())
            separator = marks.last().toString()
            fraction = whole.substring(at + 1)
            whole = whole.substring(0, at)
        }
        // A currency with three minor digits (the dinars) prints its amounts with three decimals, so `12.500` there is twelve and a
        // half, not twelve thousand five hundred. One mark followed by three digits is its decimal point; two marks are thousands.
        if (digits == THREE_DIGITS && separator.isEmpty() && marks.length == 1 && marks[0] in ".,") {
            val at = whole.indexOf(marks[0])
            separator = marks
            fraction = whole.substring(at + 1)
            whole = whole.substring(0, at)
        }
        val integerDigits = whole.filter { it.isDigit() }
        if (integerDigits.isEmpty() || integerDigits.length > MAX_INTEGER_DIGITS) return null
        val hasDecimals = separator.isNotEmpty()
        if (!hasDecimals) {
            val units = integerDigits.toLongOrNull()?.times(pow10(digits)) ?: return null
            return sign * units to false
        }
        if (fraction.length > digits) return null
        val paddedFraction = fraction.padEnd(digits, '0')
        val units = (integerDigits + paddedFraction).toLongOrNull() ?: return null
        return sign * units to true
    }

    private fun pow10(digits: Int): Long {
        var value = 1L
        repeat(digits) { value *= 10 }
        return value
    }

    /**
     * Removes the currency marks around an amount before a whole-text read: symbols, and three-letter words only when they are a
     * known ISO code. Any other three-letter word stays, so "Tax 12,50" is not read as the amount 12,50.
     */
    private fun stripCurrency(text: String): String =
        CURRENCY_CODE.replaceEach(text.replace(CURRENCY_SYMBOL, "")) { match ->
            if (Currencies.isKnown(match.value)) "" else match.value
        }

    private val CURRENCY_SYMBOL = Regex("""€|£|₹|\$|¥|₩|₺|₱|₪|zł|Kč|CHF|Fr\.""")
    private val CURRENCY_CODE = Regex("""\b[A-Za-z]{3}\b""")

    private const val MAX_INTEGER_DIGITS: Int = 12
    private const val THREE_DIGITS: Int = 3

    /** The ISO codes that may sit straight before an amount, `EUR12,50`, as alternatives in a lookbehind. */
    private val CODE_BEFORE: String = Currencies.codes.joinToString("|")

    /**
     * Group 1: an optional minus sign. Group 2: the integer part, with thousands separators or without; the Indian grouping
     * (`1,08,892`, lakhs and crores in pairs of digits) is tried first. Group 3: the decimal separator, when there is a decimal
     * part. Group 4: the decimal digits.
     *
     * The lookbehind keeps the match from starting inside a word, a code or a date (`12.10.2026` is not `12.10`), and the lookahead
     * keeps it from ending in the middle of one. A known currency code or a colon right before the number is allowed as well,
     * so `EUR12,50` and `Total:12.50` are read; a colon after a digit is still a time or a reference, not a mark. The rupee's
     * and the franc's abbreviations with their point (`Rs.250.00`, `RS.250`, `Fr.12.50`) may sit straight before it too.
     */
    private val AMOUNT = Regex(
        """(?:(?<![\p{L}\d./:#-])|(?<=\b(?:$CODE_BEFORE))|(?<=\p{L}:)|(?<=\b(?:Rs|RS|Fr)\.))""" +
            """(-|−)?(\d{1,2}(?:,\d{2})+,\d{3}|\d{1,3}(?:[.,'   ]\d{3})+|\d+)(?:([.,])(\d+))?(?![\d]|[.,/:-]\d)""",
    )
}
