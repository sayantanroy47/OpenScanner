// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * The money screens in every variant of the matrix (both themes, the glass tiers, RTL and 200 % text), with data and without.
 *
 * Baselines are not recorded here: the owner's build pass records them (Roborazzi needs Gradle, which this phase did not run). The
 * ledger, the report, the receipt read, the entry form and the warranty editor each have a case; their ViewModels are built over the
 * fake use-case seam in FakeMoneyUseCases.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoneyScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val today = LocalDate.of(2026, 10, 17)

    @Test
    fun ledgerWithEntries() {
        val fixture = LedgerFixture(today)
        runBlocking {
            fixture.add(LocalDate.of(2026, 10, 2), 1250, vendor = "Rail")
            fixture.add(LocalDate.of(2026, 10, 9), 4599, vendor = "Bistro")
        }
        val viewModel = LedgerViewModel(fixture.expenses, today = { today })
        screenshot.setContent {
            LedgerScreen(
                viewModel = viewModel,
                onBack = {},
                onAdd = {},
                onOpenEntry = {},
                onReport = {},
                onWarranties = {},
                onReadReceipt = {},
                stageInvoice = { _, _ -> null },
                onOpenInvoice = {},
            )
        }
        screenshot.capture("money_ledger_entries")
    }

    @Test
    fun ledgerEmpty() {
        val fixture = LedgerFixture(today)
        val viewModel = LedgerViewModel(fixture.expenses, today = { today })
        screenshot.setContent {
            LedgerScreen(
                viewModel = viewModel,
                onBack = {},
                onAdd = {},
                onOpenEntry = {},
                onReport = {},
                onWarranties = {},
                onReadReceipt = {},
                stageInvoice = { _, _ -> null },
                onOpenInvoice = {},
            )
        }
        screenshot.capture("money_ledger_empty")
    }

    @Test
    fun expenseEditorForANewEntry() {
        val fixture = LedgerFixture(today)
        val viewModel = ExpenseEditorViewModel(
            entryId = null,
            documentId = null,
            expenses = fixture.expenses,
            reads = fixture.reads,
            // The test's own day: with the default, the new entry showed the day the test ran, and the baseline changed daily.
            today = { today },
            defaultCurrency = "EUR",
        )
        screenshot.setContent { ExpenseEditorScreen(viewModel = viewModel, onDone = {}) }
        screenshot.capture("money_expense_new")
    }

    @Test
    fun warrantiesWithOneProduct() {
        val fixture = LedgerFixture(today)
        val store = fixture.store
        val warranties = app.openscanner.core.data.money.WarrantyRepository(
            warranties = store.warranties,
            dispatchers = app.openscanner.core.testing.TestDispatchers(eager = true),
            now = { 1L },
        )
        runBlocking {
            warranties.save(
                app.openscanner.core.data.money.WarrantyDraft(
                    product = "Kettle",
                    model = "K-2",
                    serial = "SN-1",
                    purchasedOn = LocalDate.of(2025, 1, 15),
                    months = 24,
                ),
            )
        }
        val viewModel = WarrantiesViewModel(warranties, today = { today })
        screenshot.setContent {
            WarrantiesScreen(viewModel = viewModel, onBack = {}, onAdd = {}, onOpen = {})
        }
        screenshot.capture("money_warranties_list")
    }

    @Test
    fun reportWithTotalsAndTheReceiptsSwitch() {
        val fixture = LedgerFixture(today)
        runBlocking { fixture.add(LocalDate.of(2026, 10, 2), 1250, vendor = "Rail") }
        val viewModel = ReportViewModel(fixture.expenses, FakeMoneyUseCases(), handle = SavedStateHandle(), today = { today })
        screenshot.setContent { ReportScreen(viewModel = viewModel, onBack = {}) }
        screenshot.capture("money_report_totals")
    }

    @Test
    fun receiptReadFlaggedWithItsGstSignatureNotice() {
        val fake = FakeMoneyUseCases().apply {
            documentRead = app.openscanner.core.model.FinancialRead(
                source = app.openscanner.core.model.FinancialSource.GST_QR,
                profile = "GST e-invoice",
                number = app.openscanner.core.model.ReadText("INV-1", 1f),
                total = app.openscanner.core.model.ReadAmount(118050, 1f),
                signatureNotChecked = true,
                checks = listOf(
                    app.openscanner.core.model.ReadCheck(app.openscanner.core.model.CheckRule.REQUIRED_FIELD, false, "date"),
                ),
            )
        }
        val fixture = LedgerFixture(today)
        val viewModel = FinancialReadViewModel(
            documentId = "doc-1",
            filePath = null,
            actions = fake,
            expenses = fixture.expenses,
            documentList = flowOf(emptyList()),
            defaultCurrency = "INR",
        )
        screenshot.setContent {
            FinancialReadScreen(viewModel = viewModel, onBack = {}, onOpenLedger = {}, onEditFirst = {})
        }
        screenshot.capture("money_receipt_read_gst")
    }

    @Test
    fun warrantyEditorForANewProduct() {
        val fixture = LedgerFixture(today)
        val viewModel = WarrantyEditorViewModel(
            warrantyId = null,
            warranties = app.openscanner.core.data.money.WarrantyRepository(
                warranties = fixture.store.warranties,
                dispatchers = app.openscanner.core.testing.TestDispatchers(eager = true),
                now = { 1L },
                today = { today },
            ),
            documentList = flowOf(emptyList()),
            actions = FakeMoneyUseCases(),
            handle = SavedStateHandle(),
        )
        screenshot.setContent { WarrantyEditorScreen(viewModel = viewModel, onDone = {}) }
        screenshot.capture("money_warranty_new")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
