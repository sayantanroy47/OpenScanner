// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.data.money.ExpenseDraft
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.testing.FakeMoneyStore
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.time.LocalDate

/** Runs `viewModelScope` on a test dispatcher that runs each coroutine at once, so a ViewModel's state is settled when a test reads it. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

/** A ledger over an in-memory store, with a clock the test sets. */
class LedgerFixture(val today: LocalDate = LocalDate.of(2026, 10, 17)) {
    val store = FakeMoneyStore()
    val expenses = ExpenseRepository(store.expenses, TestDispatchers(eager = true), now = { 1_000L })
    val reads = FinancialReadRepository(store.financialReads, TestDispatchers(eager = true), now = { 1_000L })

    suspend fun add(
        on: LocalDate,
        amount: Long,
        currency: String = "EUR",
        category: ExpenseCategoryId? = null,
        vendor: String = "Vendor",
        document: DocumentId? = null,
    ) = expenses.add(
        ExpenseDraft(
            vendor = vendor,
            occurredOn = on,
            amountMinor = amount,
            taxMinor = null,
            currency = currency,
            categoryId = category,
            documentId = document,
        ),
    ).getOrNull()!!
}
