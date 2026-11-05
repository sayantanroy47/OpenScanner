// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.ReadCheck
import kotlin.math.abs

/**
 * Combines what a document's text said with the payment code or e-invoice embedded in it (FR-AI-009).
 *
 * The embedded read is ground truth: wherever it has a value, that value is used and the text's guess is dropped. The text read only
 * fills what the embedded read does not carry. The checks are the embedded read's own: they say whether the embedded numbers add
 * up, and the text's checks described numbers that are no longer the ones shown, so they are not carried over. Where the text supplied
 * the subtotal or the tax beside an embedded total, the total check is run again on the values now shown (A12c-117).
 */
object FinancialOverlay {
    /** The rounding one minor unit a subtotal plus a tax may differ from the total by, as [ReceiptReader] allows. */
    private const val ROUNDING_MINOR: Long = 1L

    fun merge(text: FinancialRead?, embedded: FinancialRead): FinancialRead {
        if (text == null) return embedded
        val merged = embedded.copy(
            number = embedded.number ?: text.number,
            vendor = embedded.vendor ?: text.vendor,
            buyer = embedded.buyer ?: text.buyer,
            payeeAccount = embedded.payeeAccount ?: text.payeeAccount,
            sellerTaxId = embedded.sellerTaxId ?: text.sellerTaxId,
            buyerTaxId = embedded.buyerTaxId ?: text.buyerTaxId,
            irn = embedded.irn ?: text.irn,
            date = embedded.date ?: text.date,
            dueDate = embedded.dueDate ?: text.dueDate,
            currency = embedded.currency ?: text.currency,
            total = embedded.total ?: text.total,
            subtotal = embedded.subtotal ?: text.subtotal,
            tax = embedded.tax ?: text.tax,
            lines = embedded.lines.ifEmpty { text.lines },
            ungrounded = text.ungrounded,
        )
        return recheckTotal(merged, embedded)
    }

    /**
     * The subtotal plus the tax, against the total, once more when the text brought one of the two. The embedded read checked its own
     * numbers only, so a text subtotal or tax beside its total has no check yet. A failed check is shown; nothing is corrected.
     */
    private fun recheckTotal(merged: FinancialRead, embedded: FinancialRead): FinancialRead {
        if (embedded.subtotal != null && embedded.tax != null && embedded.total != null) return merged
        val subtotal = merged.subtotal ?: return merged
        val tax = merged.tax ?: return merged
        val total = merged.total ?: return merged
        val passed = abs(subtotal.minor + tax.minor - total.minor) <= ROUNDING_MINOR
        val others = merged.checks.filterNot { it.rule == CheckRule.TOTAL_ADDS_UP }
        return merged.copy(checks = others + ReadCheck(CheckRule.TOTAL_ADDS_UP, passed))
    }
}
