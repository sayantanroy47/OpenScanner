// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.data.money.ExpenseDraft
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FinancialRead
import java.time.LocalDate

/**
 * Turns what was read from a receipt into the ledger entry the person is asked to confirm (M2 6.2-03, FR-AI-012).
 *
 * The draft is a suggestion: the screen shows it in the entry form, and nothing is filed until the person saves it. A read with no total
 * gives no draft, because an entry without an amount is not a ledger line; the person types the amount instead.
 */
object ReadToLedger {
    /**
     * The entry [read] suggests, or null when the read has no total. The vendor falls back to [fallbackVendor] and the currency to
     * [defaultCurrency].
     *
     * The date is only what the receipt shows: a receipt with no date gives a draft with a null date, which the ledger will not
     * file until the person enters one (A12c-214). A negative total is a refund or a credit note; it is kept as a negative entry, so
     * it nets the period's total (A12c-218).
     */
    fun draft(
        read: FinancialRead,
        documentId: DocumentId?,
        defaultCurrency: String,
        fallbackVendor: String,
    ): ExpenseDraft? {
        val total = read.total?.minor ?: return null
        val date = read.date?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        // A refund's tax comes back with it: a tax the receipt prints as a positive figure takes the sign of its total.
        val tax = read.tax?.minor?.let { if ((it < 0) != (total < 0)) -it else it }
        return ExpenseDraft(
            vendor = read.vendor?.value?.takeIf { it.isNotBlank() } ?: fallbackVendor,
            occurredOn = date,
            amountMinor = total,
            taxMinor = tax,
            currency = read.currency?.value?.uppercase() ?: defaultCurrency,
            categoryId = null,
            documentId = documentId,
        )
    }
}
