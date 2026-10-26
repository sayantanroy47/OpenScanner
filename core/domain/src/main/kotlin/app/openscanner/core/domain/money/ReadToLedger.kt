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
     * The entry [read] suggests, or null when the read has no total. The vendor falls back to [fallbackVendor] and the date to
     * [fallbackDate] when the read has neither; the currency falls back to [defaultCurrency].
     *
     * A negative total (a credit note) gives no draft either: a refund is money coming back, not spending, and the ledger holds
     * no negative entries. The person can still type the amount in by hand.
     */
    fun draft(
        read: FinancialRead,
        documentId: DocumentId?,
        defaultCurrency: String,
        fallbackVendor: String,
        fallbackDate: LocalDate,
    ): ExpenseDraft? {
        val total = read.total?.minor?.takeIf { it >= 0 } ?: return null
        val date = read.date?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: fallbackDate
        return ExpenseDraft(
            vendor = read.vendor?.value?.takeIf { it.isNotBlank() } ?: fallbackVendor,
            occurredOn = date,
            amountMinor = total,
            taxMinor = read.tax?.minor,
            currency = read.currency?.value?.uppercase() ?: defaultCurrency,
            categoryId = null,
            documentId = documentId,
        )
    }
}
