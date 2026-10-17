// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.FinancialRead

/**
 * Combines what a document's text said with the payment code or e-invoice embedded in it (FR-AI-009).
 *
 * The embedded read is ground truth: wherever it has a value, that value is used and the text's guess is dropped. The text read only
 * fills what the embedded read does not carry. The checks are the embedded read's own: they say whether the embedded numbers add
 * up, and the text's checks described numbers that are no longer the ones shown, so they are not carried over.
 */
object FinancialOverlay {
    fun merge(text: FinancialRead?, embedded: FinancialRead): FinancialRead {
        if (text == null) return embedded
        return embedded.copy(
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
    }
}
