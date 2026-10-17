// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.domain.money.ExpenseReport
import app.openscanner.core.domain.money.ReportRange
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/** What the ledger shows: the period and its entries, the category narrowing, the totals, and the entry a delete just removed. */
data class LedgerUiState(
    val period: MoneyPeriod = MoneyPeriod.THIS_MONTH,
    val range: ReportRange = MoneyPeriod.THIS_MONTH.range(LocalDate.now()),
    val categories: List<ExpenseCategory> = emptyList(),
    val categoryFilter: ExpenseCategoryId? = null,
    val entries: List<ExpenseEntry> = emptyList(),
    val totalsByCurrency: Map<String, Long> = emptyMap(),
    /** The entry the last delete removed, kept so the screen can offer an undo until it is dismissed. */
    val lastDeleted: ExpenseEntry? = null,
    val loaded: Boolean = false,
)

/**
 * The expense ledger's list (M2 6.2-03, FR-AI-012).
 *
 * The entries are the period's, narrowed to one category when one is picked. The totals are summed with the same function the report
 * uses ([ExpenseReport.sumByCurrency]), so the ledger and a report over the same period show the same figures. A delete keeps the row it
 * removed, and [undoDelete] puts exactly that row back.
 */
class LedgerViewModel(
    private val expenses: ExpenseRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val period = MutableStateFlow(MoneyPeriod.THIS_MONTH)
    private val categoryFilter = MutableStateFlow<ExpenseCategoryId?>(null)
    private val lastDeleted = MutableStateFlow<ExpenseEntry?>(null)

    private fun entriesOf(p: MoneyPeriod): Flow<List<ExpenseEntry>> {
        val range = p.range(today())
        return expenses.observeEntries(range.from, range.to)
    }

    val state: StateFlow<LedgerUiState> = combine(
        period,
        categoryFilter,
        expenses.observeCategories(),
        period.flatMapLatest { entriesOf(it) },
        lastDeleted,
    ) { p, filter, categories, entries, deleted ->
        val visible = entries.filter { filter == null || it.categoryId == filter }
        LedgerUiState(
            period = p,
            range = p.range(today()),
            categories = categories,
            categoryFilter = filter,
            entries = visible,
            totalsByCurrency = ExpenseReport.sumByCurrency(visible),
            lastDeleted = deleted,
            loaded = true,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = LedgerUiState(),
    )

    init {
        // The built-in categories are put in place once the ledger opens; filing an entry needs them.
        viewModelScope.launch { expenses.ensureBuiltInCategories() }
    }

    fun pickPeriod(choice: MoneyPeriod) {
        period.value = choice
    }

    /** Narrows the list to one category, or shows every category again for null. */
    fun pickCategory(id: ExpenseCategoryId?) {
        categoryFilter.value = id
    }

    fun delete(entry: ExpenseEntry) {
        viewModelScope.launch {
            expenses.delete(entry.id).onSuccess { lastDeleted.value = it }
        }
    }

    fun undoDelete() {
        val entry = lastDeleted.value ?: return
        viewModelScope.launch {
            expenses.restore(entry)
            lastDeleted.value = null
        }
    }

    /** The undo was not taken in time, or the screen has moved on: the delete stands and the undo is no longer offered. */
    fun dismissUndo() {
        lastDeleted.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS: Long = 5_000
    }
}
