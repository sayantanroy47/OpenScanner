// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.domain.money.ExpenseReport
import app.openscanner.core.domain.money.LedgerFormat
import app.openscanner.core.domain.money.MoneyUseCases
import app.openscanner.core.domain.money.ReportLabels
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
import java.time.LocalDate

/** A report that was written to the share folder, ready to be shared. */
data class ExportedReport(val path: String, val format: LedgerFormat)

/** What the report screen shows: its period, the categories it is limited to, the report itself, and the last export. */
data class ReportUiState(
    val period: MoneyPeriod = MoneyPeriod.THIS_MONTH,
    val range: ReportRange = MoneyPeriod.THIS_MONTH.range(LocalDate.now()),
    val categories: List<ExpenseCategory> = emptyList(),
    /** The categories the report is limited to; empty means all of them. */
    val selected: Set<ExpenseCategoryId> = emptySet(),
    val report: ExpenseReport? = null,
    /** Whether a PDF export carries the report's receipts as an appendix. */
    val includeReceipts: Boolean = false,
    val exporting: Boolean = false,
    val exported: ExportedReport? = null,
    val exportFailed: Boolean = false,
)

/**
 * The expense report (M2 6.2-04, FR-AI-012): a date range and a set of categories, the totals they give, and the export of the report as CSV,
 * XLSX or PDF. A PDF can carry the receipts of its entries as an appendix.
 *
 * The report is built from the ledger's own entries with the same function the ledger's totals use, so the report's totals are the ledger's
 * totals over the same range.
 */
class ReportViewModel(
    private val expenses: ExpenseRepository,
    private val actions: MoneyUseCases,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val period = MutableStateFlow(MoneyPeriod.THIS_MONTH)
    private val selected = MutableStateFlow<Set<ExpenseCategoryId>>(emptySet())
    private val receipts = MutableStateFlow(false)
    private val exported = MutableStateFlow<ExportedReport?>(null)
    private val exporting = MutableStateFlow(false)
    private val exportFailed = MutableStateFlow(false)

    private fun entriesOf(p: MoneyPeriod): Flow<List<ExpenseEntry>> {
        val range = p.range(today())
        return expenses.observeEntries(range.from, range.to)
    }

    val state: StateFlow<ReportUiState> = combine(
        period,
        selected,
        expenses.observeCategories(),
        period.flatMapLatest { entriesOf(it) },
        combine(exported, exporting, exportFailed, receipts) { e, busy, failed, withReceipts ->
            ExportState(e, busy, failed, withReceipts)
        },
    ) { p, chosen, categories, entries, export ->
        val range = p.range(today())
        val report = ExpenseReport.build(
            all = entries,
            categories = categories,
            range = range,
            categoryIds = chosen.takeIf { it.isNotEmpty() },
        )
        ReportUiState(
            period = p,
            range = range,
            categories = categories,
            selected = chosen,
            report = report,
            includeReceipts = export.receipts,
            exporting = export.busy,
            exported = export.exported,
            exportFailed = export.failed,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = ReportUiState(),
    )

    fun pickPeriod(choice: MoneyPeriod) {
        period.value = choice
        exported.value = null
    }

    /** Adds the category to the report's limit, or removes it. An empty set is the whole ledger. */
    fun toggleCategory(id: ExpenseCategoryId) {
        selected.value = if (id in selected.value) selected.value - id else selected.value + id
        exported.value = null
    }

    fun clearCategories() {
        selected.value = emptySet()
    }

    /** Chooses whether a PDF export carries the receipts as an appendix. */
    fun setIncludeReceipts(include: Boolean) {
        receipts.value = include
        exported.value = null
    }

    /**
     * Writes the current report as [format] and offers it for sharing. [labels] are the PDF's words, [displayName] names a category as the person's
     * language shows it, and [uncategorised] names the entries that have no category.
     */
    fun export(
        format: LedgerFormat,
        labels: ReportLabels,
        displayName: (ExpenseCategory) -> String,
        uncategorised: String,
    ) {
        // An export already being written is not started again: a second tap would write and offer the same report twice.
        if (exporting.value) return
        val report = state.value.report ?: return
        val categories = state.value.categories
        val names: (ExpenseCategoryId?) -> String = { id ->
            categories.firstOrNull { it.id == id }?.let(displayName) ?: uncategorised
        }
        exporting.value = true
        exportFailed.value = false
        // A writer that throws (a full disk, a PDF that will not build) is a failed export the screen names, not an app that ends (A12d-005).
        launchGuarded("the report export failed", onFailure = { exporting.value = false; exportFailed.value = true }) {
            val result = actions.writeReport(
                report = report,
                format = format,
                categoryName = names,
                uncategorised = uncategorised,
                title = labels.reportHeading,
                labels = labels,
                includeReceipts = format == LedgerFormat.PDF && receipts.value,
            )
            exporting.value = false
            result.fold(
                onSuccess = { path -> exported.value = ExportedReport(path, format) },
                onFailure = { exportFailed.value = true },
            )
        }
    }

    /** The export-related flows, gathered so the state's combine stays within its typed arity. */
    private data class ExportState(
        val exported: ExportedReport?,
        val busy: Boolean,
        val failed: Boolean,
        val receipts: Boolean,
    )

    private companion object {
        const val STOP_TIMEOUT_MS: Long = 5_000
    }
}
