// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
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
 * report, receipt and warranty-editor screens are not in this file: their ViewModels take the money use cases, which need the OCR
 * engine and the export pipeline, and building those as fakes was beyond this phase.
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
            today = { today },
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
            WarrantiesScreen(viewModel = viewModel, onAdd = {}, onOpen = {})
        }
        screenshot.capture("money_warranties_list")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
