// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.compose.runtime.Composable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.domain.money.MoneyActions
import app.openscanner.core.model.WarrantyId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ExpenseReportRoute
import app.openscanner.core.navigation.ExpenseRoute
import app.openscanner.core.navigation.InvoiceFileRoute
import app.openscanner.core.navigation.LedgerRoute
import app.openscanner.core.navigation.ReceiptReadRoute
import app.openscanner.core.navigation.WarrantiesRoute
import app.openscanner.core.navigation.WarrantyRoute
import app.openscanner.core.ui.osScreenViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.Locale

/*
 * The money destinations (M2 6.2, FR-AI-008 to FR-AI-013, FR-CNV-015): the ledger, the report, the entry form, the warranties, the
 * receipt reader and the e-invoice reader.
 *
 * Each ViewModel is built here from the repositories the graph gives, as `SearchEntries` does, so the screens take their state and
 * their callbacks and nothing else. Routes that carry an argument read it from the route key.
 */

/**
 * A screen's ViewModel, built with the saved-state handle of its navigation entry, so what the person chose or typed survives process death
 * (R11b-015). [create] receives the handle; a ViewModel that does not take one yet ignores it.
 */
@Composable
private inline fun <reified VM : ViewModel> savedScreenViewModel(
    key: String,
    crossinline create: (SavedStateHandle) -> VM,
): VM = viewModel<VM>(
    key = key,
    factory = viewModelFactory {
        initializer { create(createSavedStateHandle()) }
    },
)

@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MoneyEntries(
    private val navigator: AppNavigator,
    private val expenses: ExpenseRepository,
    private val warranties: WarrantyRepository,
    private val reads: FinancialReadRepository,
    private val documents: DocumentRepository,
    private val actions: MoneyActions,
) : EntryInstaller {
    override val order: Int = 60

    override fun EntryProviderScope<NavKey>.install() {
        entry<LedgerRoute> {
            val viewModel = osScreenViewModel(key = "ledger") { LedgerViewModel(expenses = expenses) }
            LedgerScreen(
                viewModel = viewModel,
                onBack = { navigator.back() },
                onAdd = { navigator.goTo(ExpenseRoute()) },
                onOpenEntry = { id -> navigator.goTo(ExpenseRoute(entryId = id)) },
                onReport = { navigator.goTo(ExpenseReportRoute) },
                onWarranties = { navigator.goTo(WarrantiesRoute) },
                onReadReceipt = { navigator.goTo(ReceiptReadRoute()) },
                stageInvoice = { stream, extension ->
                    actions.stageInvoice(stream, extension, System.currentTimeMillis()).getOrNull()
                },
                onOpenInvoice = { path -> navigator.goTo(InvoiceFileRoute(path)) },
            )
        }

        entry<ExpenseReportRoute> {
            val viewModel = savedScreenViewModel(key = "report") { handle ->
                ReportViewModel(expenses = expenses, actions = actions, handle = handle)
            }
            ReportScreen(viewModel = viewModel, onBack = { navigator.back() })
        }

        entry<ExpenseRoute> { route ->
            val viewModel = osScreenViewModel(key = "expense-${route.entryId}-${route.documentId}") {
                ExpenseEditorViewModel(
                    entryId = route.entryId,
                    documentId = route.documentId,
                    expenses = expenses,
                    reads = reads,
                )
            }
            ExpenseEditorScreen(viewModel = viewModel, onDone = { navigator.back() })
        }

        entry<WarrantiesRoute> {
            val viewModel = osScreenViewModel(key = "warranties") {
                WarrantiesViewModel(warranties = warranties)
            }
            WarrantiesScreen(
                viewModel = viewModel,
                onBack = { navigator.back() },
                onAdd = { navigator.goTo(WarrantyRoute()) },
                onOpen = { id: WarrantyId -> navigator.goTo(WarrantyRoute(warrantyId = id.value)) },
            )
        }

        entry<WarrantyRoute> { route ->
            val viewModel = savedScreenViewModel(key = "warranty-${route.warrantyId}-${route.documentId}") { handle ->
                WarrantyEditorViewModel(
                    warrantyId = route.warrantyId,
                    warranties = warranties,
                    documentList = documents.observeLive(),
                    actions = actions,
                    prefillDocumentId = route.documentId,
                    handle = handle,
                )
            }
            WarrantyEditorScreen(viewModel = viewModel, onDone = { navigator.back() })
        }

        entry<ReceiptReadRoute> { route ->
            val viewModel = osScreenViewModel(key = "receipt-${route.documentId}") {
                FinancialReadViewModel(
                    documentId = route.documentId,
                    filePath = null,
                    actions = actions,
                    expenses = expenses,
                    documentList = documents.observeLive(),
                    defaultCurrency = localeCurrency(Locale.getDefault()),
                    pagesOf = { id -> documents.pages(id) },
                )
            }
            FinancialReadScreen(
                viewModel = viewModel,
                onBack = { navigator.back() },
                onOpenLedger = { navigator.goTo(LedgerRoute) },
                onEditFirst = { id -> navigator.goTo(ExpenseRoute(documentId = id)) },
            )
        }

        entry<InvoiceFileRoute> { route ->
            val viewModel = osScreenViewModel(key = "invoice-${route.path}") {
                FinancialReadViewModel(
                    documentId = null,
                    filePath = route.path,
                    actions = actions,
                    expenses = expenses,
                    documentList = documents.observeLive(),
                    defaultCurrency = localeCurrency(Locale.getDefault()),
                )
            }
            FinancialReadScreen(
                viewModel = viewModel,
                onBack = { navigator.back() },
                onOpenLedger = { navigator.goTo(LedgerRoute) },
                onEditFirst = { id -> navigator.goTo(ExpenseRoute(documentId = id)) },
            )
        }
    }
}
