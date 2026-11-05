// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.money.LedgerFormat
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import com.google.common.truth.Truth.assertThat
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

    private fun viewModel() = ReportViewModel(fixture.expenses, fake, today = { fixture.today })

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
}
