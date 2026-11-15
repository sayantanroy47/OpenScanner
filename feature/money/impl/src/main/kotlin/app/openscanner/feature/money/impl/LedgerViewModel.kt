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
import app.openscanner.core.model.ExpenseId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
    /** True when a delete could not be written, so the entry is still there; the screen says so once, then the view model clears it. */
    val deleteFailed: Boolean = false,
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
    private val deleteFailed = MutableStateFlow(false)
    private val deleting = HashSet<ExpenseId>()

    /** The day the periods are counted from: today when the ledger opens, and again each time the screen comes back to the front. */
    private val day = MutableStateFlow(today())

    private fun entriesOf(p: MoneyPeriod, d: LocalDate): Flow<List<ExpenseEntry>> {
        val range = p.range(d)
        return expenses.observeEntries(range.from, range.to)
    }

    private val content: Flow<LedgerUiState> = combine(
        period,
        categoryFilter,
        expenses.observeCategories(),
        combine(period, day) { p, d -> p to d }.flatMapLatest { (p, d) -> entriesOf(p, d) },
        pendingUndo,
    ) { p, filter, categories, entries, deleted ->
        val visible = entries.filter { filter == null || it.categoryId == filter }
        LedgerUiState(
            period = p,
            range = p.range(day.value),
            categories = categories,
            categoryFilter = filter,
            entries = visible,
            totalsByCurrency = ExpenseReport.sumByCurrency(visible),
            lastDeleted = deleted.firstOrNull(),
            loaded = true,
        )
    }

    val state: StateFlow<LedgerUiState> = combine(content, restoreFailed, deleteFailed) { ledger, restore, deletion ->
        ledger.copy(restoreFailed = restore, deleteFailed = deletion)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = LedgerUiState(),
    )

    init {
        // The built-in categories are put in place once the ledger opens; filing an entry needs them.
        launchGuarded("the built-in categories failed to load", onFailure = {}) { expenses.ensureBuiltInCategories() }
    }

    fun pickPeriod(choice: MoneyPeriod) {
        period.value = choice
    }

    /**
     * Counts the periods from today again. The screen calls it when it comes back to the front, so a month that ended while the
     * ledger was away is not still shown as this month (R11b-014).
     */
    fun refreshToday() {
        day.value = today()
    }

    /** Narrows the list to one category, or shows every category again for null. */
    fun pickCategory(id: ExpenseCategoryId?) {
        categoryFilter.value = id
    }

    fun delete(entry: ExpenseEntry) {
        // A row whose delete is being written is not asked again: a second tap would find it gone and report a failure.
        if (!deleting.add(entry.id)) return
        launchGuarded("deleting the entry failed", onFailure = { deleteFailed.value = true }) {
            try {
                expenses.delete(entry.id)
                    .onSuccess { row -> pendingUndo.update { it + row } }
                    .onFailure { deleteFailed.value = true }
            } finally {
                deleting.remove(entry.id)
            }
        }
    }

    /** The screen has shown that a delete failed, so the notice is not shown again. */
    fun acknowledgeDeleteFailure() {
        deleteFailed.value = false
    }

    /**
     * Puts back the oldest delete whose undo is offered, and moves on to the next one. When the row cannot be written back the entry
     * stays deleted, and [LedgerUiState.restoreFailed] tells the screen, so the person is not left believing it was restored.
     */
    fun undoDelete() {
        val entry = pendingUndo.value.firstOrNull() ?: return
        launchGuarded("restoring the entry failed", onFailure = { restoreFailed.value = true }) {
            try {
                expenses.restore(entry).onFailure { restoreFailed.value = true }
            } finally {
                // The undo is taken either way: a row that cannot be written back is not offered again, and the notice says it stayed deleted.
                pendingUndo.update { list -> list.filterNot { it.id == entry.id } }
            }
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
