// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.database.ExpenseCategoryEntity
import app.openscanner.core.database.ExpenseDao
import app.openscanner.core.testing.FakeMoneyStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/**
 * A store that throws must end a screen's load or write with the screen's own message, not end the app (A12d-005). These tests make the
 * store throw where a form opens, and check that the form still opens, blank, and says what went wrong.
 */
class StoreFailureTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val store = FakeMoneyStore()

    /** The fake store, with the category seed made to throw, as a full or failing disk does. */
    private val failingSeed: ExpenseDao = object : ExpenseDao by store.expenses {
        override suspend fun seedCategories(categories: List<ExpenseCategoryEntity>) {
            throw IllegalStateException("disk full")
        }
    }

    private val failing = ExpenseRepository(failingSeed, TestDispatchers(eager = true), now = { 1_000L })

    @Test
    fun a_form_whose_store_throws_as_it_opens_shows_the_storage_problem_and_stays_open() = runTest {
        val vm = ExpenseEditorViewModel(
            entryId = null,
            documentId = null,
            expenses = failing,
            reads = FinancialReadRepository(store.financialReads, TestDispatchers(eager = true), now = { 1_000L }),
            today = { LocalDate.of(2026, 10, 17) },
            defaultCurrency = "EUR",
            locale = Locale.US,
        )

        val state = vm.state.first { it.loaded }

        assertThat(state.problem).isEqualTo(FormProblem.STORAGE)
        assertThat(state.saving).isFalse()
        assertThat(state.isNew).isTrue()
    }
}
