// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.money.ExpenseReport
import app.openscanner.core.domain.money.LedgerFormat
import app.openscanner.core.domain.money.MoneyUseCases
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** M2 6.2-04, FR-AI-012: the report's period and categories, its totals against the ledger, and the export with or without receipts. */
class ReportViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val fixture = LedgerFixture()
    private val fake = FakeMoneyUseCases()

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()) =
        ReportViewModel(fixture.expenses, fake, handle = handle, today = { fixture.today })

    private fun labels() = ReportLabels(
        reportHeading = "Report", period = "Period", entries = "Entries", totals = "Total", date = "Date", vendor = "Vendor",
        category = "Category", amount = "Amount", warrantyHeading = "Warranty", product = "Product", model = "Model", serial = "Serial",
        purchased = "Purchased", months = "Months", expires = "Expires", status = "Status", statusActive = "Active",
        statusSoon = "Soon", statusExpired = "Expired", item = "Item", detail = "Detail", receipt = "Receipt", photo = "Photo",
        linked = "Linked", notLinked = "Not linked", generated = "Made on", receipts = "Receipts",
        tax = "Tax", currency = "Currency", note = "Note",
    )

    private fun names(category: ExpenseCategory) = category.name

    @Test
    fun the_report_totals_are_the_ledger_totals_for_the_period() = runTest {
        val travel = fixture.expenses.addCategory("Trips").getOrNull()!!.id
        fixture.add(LocalDate.of(2026, 10, 2), 1250, category = travel)
        fixture.add(LocalDate.of(2026, 10, 9), 300, currency = "USD")
        fixture.add(LocalDate.of(2026, 9, 1), 999)
        val vm = viewModel()

        val state = vm.state.first { it.report != null && it.report!!.count == 2 }

        val ledger = fixture.expenses.between(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))
        assertThat(state.report!!.totalsByCurrency).isEqualTo(mapOf("EUR" to 1250L, "USD" to 300L))
        assertThat(state.report!!.totalsByCurrency).isEqualTo(
            ledger.groupBy { it.currency }.mapValues { (_, rows) -> rows.sumOf { it.amountMinor } },
        )
    }

    @Test
    fun a_category_limit_narrows_the_report_and_clearing_it_restores_the_whole_ledger() = runTest {
        val travel = fixture.expenses.addCategory("Trips").getOrNull()!!.id
        fixture.add(LocalDate.of(2026, 10, 2), 1250, category = travel)
        fixture.add(LocalDate.of(2026, 10, 3), 400)
        val vm = viewModel()
        vm.state.first { it.report?.count == 2 }

        vm.toggleCategory(travel)
        val narrowed = vm.state.first { it.report?.count == 1 }
        vm.clearCategories()
        val whole = vm.state.first { it.report?.count == 2 }

        assertThat(narrowed.report!!.totalsByCurrency).isEqualTo(mapOf("EUR" to 1250L))
        assertThat(whole.selected).isEmpty()
    }

    @Test
    fun a_pdf_export_carries_the_receipts_only_when_asked_for() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = viewModel()
        vm.state.first { it.report?.count == 1 }

        vm.export(LedgerFormat.PDF, labels(), ::names, "None")
        vm.state.first { it.exported != null }
        vm.setIncludeReceipts(true)
        vm.export(LedgerFormat.PDF, labels(), ::names, "None")
        vm.state.first { it.includeReceipts }

        assertThat(fake.reportReceipts).containsExactly(false, true).inOrder()
        assertThat(fake.reportFormats).containsExactly(LedgerFormat.PDF, LedgerFormat.PDF)
    }

    @Test
    fun a_csv_export_never_carries_receipts_even_when_the_switch_is_on() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = viewModel()
        vm.state.first { it.report?.count == 1 }
        vm.setIncludeReceipts(true)

        vm.export(LedgerFormat.CSV, labels(), ::names, "None")
        vm.state.first { it.exported != null }

        assertThat(fake.reportReceipts.single()).isFalse()
    }

    @Test
    fun a_finished_export_is_offered_with_its_path_and_format() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        fake.reportResult = OsResult.success("/shared/expenses.xlsx")
        val vm = viewModel()
        vm.state.first { it.report?.count == 1 }

        vm.export(LedgerFormat.XLSX, labels(), ::names, "None")
        val state = vm.state.first { it.exported != null }

        assertThat(state.exported!!.path).isEqualTo("/shared/expenses.xlsx")
        assertThat(state.exported!!.format).isEqualTo(LedgerFormat.XLSX)
        assertThat(state.exporting).isFalse()
    }

    @Test
    fun a_failed_export_says_so_and_offers_nothing() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        fake.reportResult = OsResult.failure(OsError.Failed("report_write"))
        val vm = viewModel()
        vm.state.first { it.report?.count == 1 }

        vm.export(LedgerFormat.PDF, labels(), ::names, "None")
        val state = vm.state.first { it.exportFailed }

        assertThat(state.exported).isNull()
    }

    @Test
    fun choosing_another_period_forgets_the_last_export() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = viewModel()
        vm.state.first { it.report?.count == 1 }
        vm.export(LedgerFormat.CSV, labels(), ::names, "None")
        vm.state.first { it.exported != null }

        vm.pickPeriod(MoneyPeriod.THIS_YEAR)
        val state = vm.state.first { it.period == MoneyPeriod.THIS_YEAR }

        assertThat(state.exported).isNull()
    }

    @Test
    fun a_category_is_chosen_by_its_id() = runTest {
        val vm = viewModel()
        vm.state.first { it.report != null }

        vm.toggleCategory(ExpenseCategoryId("missing"))

        assertThat(vm.state.value.selected).containsExactly(ExpenseCategoryId("missing"))
    }

    /** R11c-005: a report built from a handle that holds the person's choices starts with them, after a process death. */
    @Test
    fun a_report_built_from_a_saved_handle_starts_with_the_saved_choices() = runTest {
        val travel = fixture.expenses.addCategory("Trips").getOrNull()!!.id
        fixture.add(LocalDate.of(2026, 10, 2), 1250, category = travel)
        fixture.add(LocalDate.of(2026, 10, 3), 400)
        val handle = SavedStateHandle(
            mapOf(
                ReportViewModel.KEY_PERIOD to MoneyPeriod.LAST_THREE_MONTHS.name,
                ReportViewModel.KEY_CATEGORIES to arrayListOf(travel.value),
                ReportViewModel.KEY_RECEIPTS to true,
            ),
        )

        val state = viewModel(handle).state.first { it.report?.count == 1 }

        assertThat(state.period).isEqualTo(MoneyPeriod.LAST_THREE_MONTHS)
        assertThat(state.selected).containsExactly(travel)
        assertThat(state.includeReceipts).isTrue()
    }

    /** R11c-005: each choice is written to the handle as it is made, so a process death keeps it. */
    @Test
    fun each_choice_is_written_to_the_handle_as_it_is_made() = runTest {
        val travel = fixture.expenses.addCategory("Trips").getOrNull()!!.id
        fixture.add(LocalDate.of(2026, 10, 2), 1250, category = travel)
        val handle = SavedStateHandle()
        val vm = viewModel(handle)
        vm.state.first { it.report != null }

        vm.pickPeriod(MoneyPeriod.THIS_YEAR)
        vm.toggleCategory(travel)
        vm.setIncludeReceipts(true)

        assertThat(handle.get<String>(ReportViewModel.KEY_PERIOD)).isEqualTo("THIS_YEAR")
        assertThat(handle.get<List<String>>(ReportViewModel.KEY_CATEGORIES)).containsExactly(travel.value)
        assertThat(handle.get<Boolean>(ReportViewModel.KEY_RECEIPTS)).isTrue()
        vm.clearCategories()
        assertThat(handle.get<List<String>>(ReportViewModel.KEY_CATEGORIES)).isEmpty()
    }

    /** R11c-001: choosing All categories shows the whole ledger, so the export of the limited report is no longer offered. */
    @Test
    fun clearing_the_category_limit_forgets_the_last_export() = runTest {
        val travel = fixture.expenses.addCategory("Trips").getOrNull()!!.id
        fixture.add(LocalDate.of(2026, 10, 2), 1250, category = travel)
        fixture.add(LocalDate.of(2026, 10, 3), 400)
        val vm = viewModel()
        vm.state.first { it.report?.count == 2 }
        vm.toggleCategory(travel)
        vm.state.first { it.report?.count == 1 }
        vm.export(LedgerFormat.CSV, labels(), ::names, "None")
        vm.state.first { it.exported != null }

        vm.clearCategories()
        val whole = vm.state.first { it.report?.count == 2 }

        assertThat(whole.exported).isNull()
    }

    /** R11c-002: an export still being written when the period changes is for the old period, so it is not offered. */
    @Test
    fun an_export_that_finishes_after_the_period_changed_is_not_offered() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val gate = CompletableDeferred<Unit>()
        val vm = ReportViewModel(fixture.expenses, GatedWrites(fake, gate), handle = SavedStateHandle(), today = { fixture.today })
        vm.state.first { it.report?.count == 1 }
        vm.export(LedgerFormat.CSV, labels(), ::names, "None")
        vm.state.first { it.exporting }

        vm.pickPeriod(MoneyPeriod.THIS_YEAR)
        gate.complete(Unit)
        val state = vm.state.first { !it.exporting && it.period == MoneyPeriod.THIS_YEAR }

        assertThat(state.exported).isNull()
        assertThat(state.exportFailed).isFalse()
    }
}

/** Holds each report write until [gate] is completed, so a test can change the report while the write is still in progress. */
private class GatedWrites(
    private val inner: FakeMoneyUseCases,
    private val gate: CompletableDeferred<Unit>,
) : MoneyUseCases by inner {
    override suspend fun writeReport(
        report: ExpenseReport,
        format: LedgerFormat,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        title: String,
        labels: ReportLabels,
        includeReceipts: Boolean,
    ): OsResult<String> {
        gate.await()
        return inner.writeReport(report, format, categoryName, uncategorised, title, labels, includeReceipts)
    }
}
