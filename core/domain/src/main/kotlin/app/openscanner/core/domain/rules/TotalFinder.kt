// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.model.findAllIn

/**
 * Reads a receipt's or invoice's total from its recognised lines, so an amount condition (`AMOUNT > 1000`) has a value to compare
 * (FR-WFL-002, extracted-field conditions).
 *
 * A total is the amount on a line that says so: "Total", "Amount due", "To pay", "Summe", "Gesamt" and their kin. The last amount on
 * such a line is the candidate, because a total is written after its items. A line that names a part of the total (a subtotal, a
 * tax, a change, a discount) is not the total and is not a candidate. The candidate with the highest confidence is kept only at
 * [MIN_CONFIDENCE] or above; the rules' hold-when-unsure setting handles the rest.
 *
 * This is text-only and does not ground the value on the page; the rules read it as a fact about the document, the way they read
 * the title. It is not stored: the rules engine reads it when it runs.
 */
object TotalFinder {
    /** The name the amount field has in a rule's conditions. */
    const val FIELD: String = "AMOUNT"

    const val MIN_CONFIDENCE: Float = 0.5f

    private val TOTAL_LABEL = Regex(
        """(?i)(?<!\p{L})(grand total|total due|amount due|balance due|to pay|total|gesamtbetrag|gesamt|summe|montant total|total a payer|totale|importe total|importe)(?!\p{L})""",
    )

    private val STRONG_LABEL = Regex(
        """(?i)(?<!\p{L})(grand total|total due|amount due|balance due|to pay|gesamtbetrag|gesamt|summe|montant total|total a payer)(?!\p{L})""",
    )

    private val PART_OF_TOTAL = Regex(
        """(?i)(?<!\p{L})(tax|vat|mwst|ust|tip|change|cash|card|rounding|discount|savings|saved|points|item|items|qty)(?!\p{L})""",
    )

    /**
     * A line that names a total which is not the amount to pay: a subtotal (`Subtotal`, `Sub-total`, `Sub total`), an amount without
     * tax (`excl. VAT`, `HT`, `hors taxes`). Such a line is never the total, even when it has a strong label (A11e).
     */
    private val NOT_THE_TOTAL = Regex(
        """(?i)(?<!\p{L})(sub[ -]?total|excl|excluding|ht|hors taxes)(?!\p{L})""",
    )

    /** A total written with its tax in: `Total incl. VAT`, `Total TTC`. Its tax word does not make it a part of the total (A11e). */
    private val INCLUSIVE = Regex("""(?i)(?<!\p{L})(incl|inkl|including|inclusive|included|ttc)(?!\p{L})""")

    /**
     * A run of digits with the separators an amount uses; the parser decides what it means. A digit run that is part of a date or
     * a time (`05/10/2026`, `2026-10-05`, `18:30`) is not an amount, so it is not taken. Thousands may be grouped with a space or a
     * thin space, as French and Nordic receipts do (`1 234,50 €`), so the group is one amount, not `234,50` (A11e).
     */
    private val AMOUNT_TOKEN = Regex(
        """(?<![\d/:\-])\d{1,3}(?:[ \u00A0\u202F]\d{3})+(?:[.,]\d{1,2})?(?![\d/:\-])""" +
            """|(?<![\d/:\-])\d[\d.,']*\d(?![\d/:\-])|(?<![\d/:\-])\d(?![\d/:\-])""",
    )

    /** The spaces an amount may group its thousands with; removed before the amount is parsed. */
    private val GROUPING_SPACE = Regex("[ \u00A0\u202F]")

    /** The total read from [lines] (the text of each line, in reading order), or null when no line gives one. */
    fun find(lines: List<String>): ExtractedValue? {
        val candidates = lines.mapIndexedNotNull { index, line -> candidate(line, index, lines.size) }
        val best = candidates.maxByOrNull { it.confidence } ?: return null
        return best.takeIf { it.confidence >= MIN_CONFIDENCE }?.let { ExtractedValue(it.value, it.confidence) }
    }

    private class Candidate(val value: String, val confidence: Float)

    private fun candidate(line: String, index: Int, count: Int): Candidate? {
        if (!TOTAL_LABEL.containsMatchIn(line)) return null
        if (NOT_THE_TOTAL.containsMatchIn(line)) return null
        val inclusive = INCLUSIVE.containsMatchIn(line)
        val amounts = AMOUNT_TOKEN.findAllIn(line).mapNotNull { Amounts.parse(it.value.replace(GROUPING_SPACE, "")) }.toList()
        // A total written with its tax in is followed by the tax on it ("Gesamt 12,50 EUR inkl. 19% MwSt. 1,99"), so its first amount is
        // the total and the tax after it is not. Any other total line is read at its last amount, the figure written after its items.
        val amount = (if (inclusive) amounts.firstOrNull() else amounts.lastOrNull()) ?: return null
        if (PART_OF_TOTAL.containsMatchIn(line) && !STRONG_LABEL.containsMatchIn(line) && !inclusive) return null
        var confidence = BASE
        if (STRONG_LABEL.containsMatchIn(line)) confidence += STRONG_BONUS
        // A total is near the foot of a receipt: the later the line, the surer it is.
        if (count > 0) confidence += LATE_BONUS * (index.toFloat() / count)
        return Candidate(amount.toPlainString(), confidence.coerceIn(0f, 1f))
    }

    private const val BASE = 0.6f
    private const val STRONG_BONUS = 0.2f
    private const val LATE_BONUS = 0.1f
}
