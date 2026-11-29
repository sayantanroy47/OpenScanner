// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.findAllIn

/**
 * The reference numbers written in a document's text: an invoice number, a policy number, an order or claim number (M6 6.3,
 * FR-AI-015). Two documents that carry the same one are related.
 *
 * Only a number that a label names is read: `Invoice INV-1042`, `Policy No. 7712390`, `Ref: AB/2026/7`, `Rechnungsnr. 2026-0091`.
 * A bare number is not one, because a bare number is a price, a postcode or a house number. The value must hold a digit and be at
 * least four characters, and it is kept in the form two texts can be compared in: upper case, letters and digits only, so
 * `INV-1042` and `inv 1042` are the same reference.
 */
object ReferenceNumbers {
    private const val MIN_LENGTH = 4

    /** The digits a value with no letter needs before it can be a reference: fewer are a count, a price or a year. */
    private const val MIN_DIGITS = 5

    /** A year, or a year and a month, which a label often sits beside and which is not a reference. */
    private val YEAR = Regex("""(19|20)\d{2}([-/.]\d{1,2})?""")

    /** The normalised reference numbers in [text], as a set. */
    fun find(text: String): Set<String> {
        val found = LinkedHashSet<String>()
        LABELLED.findAllIn(text).forEach { match ->
            val value = match.groupValues[1]
            val normalised = value.filter { it.isLetterOrDigit() }.uppercase()
            if (normalised.length >= MIN_LENGTH && normalised.any { it.isDigit() } && isReference(value, normalised)) found += normalised
        }
        return found
    }

    /** A value is a reference when it has a letter, or enough digits, and it is not a year. `Case 2025` is a year, not a case number. */
    private fun isReference(value: String, normalised: String): Boolean {
        if (YEAR.matches(value)) return false
        return value.any { it.isLetter() } || normalised.count { it.isDigit() } >= MIN_DIGITS
    }

    private val LABELLED = Regex(
        """(?iu)(?<!\p{L})(?:invoice|inv|rechnung|rechnungs-?nr|policy|police|order|bestell\w*|booking|reference|ref|referenz|""" +
            """contract|vertrag|claim|schaden|account|konto|customer|kunde|case|ticket|serial|serien|facture|factura|""" +
            """fattura|number|nummer|no|nr|número|numero)\b\.?\s*""" +
            """(?:(?:no|nr|number|nummer|num|id|n°|#)\.?\s*)?[:#]?\s*""" +
            """([A-Z0-9][A-Z0-9\-/]{2,}[A-Z0-9])(?![\p{L}\d])""",
    )
}
