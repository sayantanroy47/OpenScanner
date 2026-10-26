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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
    /** The oldest delete whose undo is still offered: the screen shows its undo, and the later ones wait behind it. */
    val lastDeleted: ExpenseEntry? = null,
    val loaded: Boolean = false,
    /** True when an undo could not put its entry back; the screen says so once, then the view model clears it. */
    val restoreFailed: Boolean = false,
)

/**
 * The expense ledger's list (M2 6.2-03, FR-AI-012).
 *
 * The entries are the period's, narrowed to one category when one is picked. The totals are summed with the same function the report
 * uses ([ExpenseReport.sumByCurrency]), so the ledger and a report over the same period show the same figures. A delete keeps the row it
 * removed, and [undoDelete] puts exactly that row back. Deletes queue: each keeps its undo until the screen shows and dismisses it,
 * so a second delete never makes the first one permanent without an undo.
 */
class LedgerViewModel(
    private val expenses: ExpenseRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val period = MutableStateFlow(MoneyPeriod.THIS_MONTH)
    private val categoryFilter = MutableStateFlow<ExpenseCategoryId?>(null)
    private val pendingUndo = MutableStateFlow<List<ExpenseEntry>>(emptyList())
    private val restoreFailed = MutableStateFlow(false)

    private fun entriesOf(p: MoneyPeriod): Flow<List<ExpenseEntry>> {
        val range = p.range(today())
        return expenses.observeEntries(range.from, range.to)
    }

    private val content: Flow<LedgerUiState> = combine(
        period,
        categoryFilter,
        expenses.observeCategories(),
        period.flatMapLatest { entriesOf(it) },
        pendingUndo,
    ) { p, filter, categories, entries, deleted ->
        val visible = entries.filter { filter == null || it.categoryId == filter }
        LedgerUiState(
            period = p,
            range = p.range(today()),
            categories = categories,
            categoryFilter = filter,
            entries = visible,
            totalsByCurrency = ExpenseReport.sumByCurrency(visible),
            lastDeleted = deleted.firstOrNull(),
            loaded = true,
        )
    }

    val state: StateFlow<LedgerUiState> = combine(content, restoreFailed) { ledger, failed ->
        ledger.copy(restoreFailed = failed)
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
            expenses.delete(entry.id).onSuccess { row -> pendingUndo.update { it + row } }
        }
    }

    /**
     * Puts back the oldest delete whose undo is offered, and moves on to the next one. When the row cannot be written back the entry
     * stays deleted, and [LedgerUiState.restoreFailed] tells the screen, so the person is not left believing it was restored.
     */
    fun undoDelete() {
        val entry = pendingUndo.value.firstOrNull() ?: return
        viewModelScope.launch {
            expenses.restore(entry).onFailure { restoreFailed.value = true }
            pendingUndo.update { list -> list.filterNot { it.id == entry.id } }
        }
    }

    /** The screen has shown that an undo failed, so the notice is not shown again. */
    fun acknowledgeRestoreFailure() {
        restoreFailed.value = false
    }

    /**
     * The undo of the oldest delete was not taken in time, or the screen has moved on: that delete stands and its undo is not
     * offered any more. The next queued delete, if any, is offered next.
     */
    fun dismissUndo() {
        pendingUndo.update { it.drop(1) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS: Long = 5_000
    }
}
