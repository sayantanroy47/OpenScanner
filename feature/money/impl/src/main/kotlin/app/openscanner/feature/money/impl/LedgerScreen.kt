// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.ui.OsScreen
import kotlinx.coroutines.launch
import java.io.InputStream
import java.util.Locale

/** The text of a period's segment. */
@Composable
internal fun periodLabel(period: MoneyPeriod): String = stringResource(
    when (period) {
        MoneyPeriod.THIS_MONTH -> R.string.os_feature_money_impl_period_month
        MoneyPeriod.LAST_THREE_MONTHS -> R.string.os_feature_money_impl_period_quarter
        MoneyPeriod.THIS_YEAR -> R.string.os_feature_money_impl_period_year
    },
)

/** The ledger (M2 6.2-03, FR-AI-012): the period's entries and their totals, with the ways to add to it. */
@Composable
fun LedgerScreen(
    viewModel: LedgerViewModel,
    onAdd: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onReport: () -> Unit,
    onWarranties: () -> Unit,
    onReadReceipt: () -> Unit,
    /** Copies the picked e-invoice into the app's folder and returns its path, or null when the copy failed. */
    stageInvoice: suspend (InputStream, String) -> String?,
    onOpenInvoice: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostState = remember { SnackbarHostState() }
    val locale = remember { Locale.getDefault() }
    val deletedMessage = stringResource(R.string.os_feature_money_impl_deleted)
    val undoLabel = stringResource(R.string.os_feature_money_impl_undo)

    LaunchedEffect(state.lastDeleted) {
        if (state.lastDeleted != null) {
            val result = hostState.showSnackbar(message = deletedMessage, actionLabel = undoLabel)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete() else viewModel.dismissUndo()
        }
    }

    val pickInvoice = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val pdf = context.contentResolver.getType(uri).orEmpty().contains("pdf")
                val stream = context.contentResolver.openInputStream(uri)
                val path = stream?.use { stageInvoice(it, if (pdf) "pdf" else "xml") }
                if (path != null) onOpenInvoice(path)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        OsScreen(
            title = stringResource(R.string.os_feature_money_impl_ledger_title),
            subtitle = stringResource(R.string.os_feature_money_impl_ledger_subtitle),
            trailing = {
                OsIconButton(
                    icon = OsIcons.Add,
                    contentDescription = stringResource(R.string.os_feature_money_impl_action_add),
                    onClick = onAdd,
                )
            },
        ) { modifier ->
            LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                item {
                    OsSegmentedControl(
                        options = MoneyPeriod.entries.toList(),
                        selected = state.period,
                        onSelect = viewModel::pickPeriod,
                        label = { periodLabel(it) },
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                }
                item {
                    Row(
                        Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OsChip(
                            text = stringResource(R.string.os_feature_money_impl_category_all),
                            selected = state.categoryFilter == null,
                            onClick = { viewModel.pickCategory(null) },
                            tone = ChipTone.INK,
                        )
                        state.categories.forEach { category ->
                            OsChip(
                                text = categoryLabel(category),
                                selected = state.categoryFilter == category.id,
                                onClick = { viewModel.pickCategory(category.id) },
                                tone = ChipTone.INK,
                            )
                        }
                    }
                }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                        Text(
                            text = stringResource(R.string.os_feature_money_impl_totals),
                            style = MaterialTheme.typography.labelLarge,
                            color = OsTheme.colors.inkMuted,
                        )
                        state.totalsByCurrency.forEach { (currency, total) ->
                            Text(
                                text = MoneyFormat.display(total, currency, locale),
                                style = MaterialTheme.typography.headlineSmall,
                                color = OsTheme.colors.ink,
                            )
                        }
                    }
                }
                if (state.loaded && state.entries.isEmpty()) {
                    item {
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_money_impl_empty_title),
                            message = stringResource(R.string.os_feature_money_impl_empty_message),
                            action = {
                                OsPrimaryButton(
                                    text = stringResource(R.string.os_feature_money_impl_action_add),
                                    onClick = onAdd,
                                )
                            },
                        )
                    }
                }
                items(state.entries, key = { it.id.value }) { entry ->
                    EntryRow(
                        entry = entry,
                        categoryName = state.categories.firstOrNull { it.id == entry.categoryId }?.let { categoryLabel(it) },
                        locale = locale,
                        onOpen = { onOpenEntry(entry.id.value) },
                        onDelete = { viewModel.delete(entry) },
                    )
                }
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_action_report),
                            onClick = onReport,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_action_read),
                            onClick = onReadReceipt,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_action_invoice),
                            onClick = { pickInvoice.launch(INVOICE_TYPES) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_action_warranties),
                            onClick = onWarranties,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        OsSnackbarHost(hostState, Modifier.align(Alignment.BottomCenter))
    }
}

/** One entry of the ledger: its vendor, its date and category, its amount, and a delete the undo follows. */
@Composable
private fun EntryRow(
    entry: ExpenseEntry,
    categoryName: String?,
    locale: Locale,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val subtitle = listOfNotNull(entry.occurredOn.toString(), categoryName).joinToString(" · ")
    OsListRow(
        title = entry.vendor.ifBlank { entry.note },
        subtitle = subtitle,
        onClick = onOpen,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = MoneyFormat.display(entry.amountMinor, entry.currency, locale),
                    style = MaterialTheme.typography.labelLarge,
                    color = OsTheme.colors.ink,
                )
                Spacer(Modifier.width(4.dp))
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_money_impl_delete),
                    onClick = onDelete,
                    size = 40.dp,
                )
            }
        },
    )
}

private val INVOICE_TYPES: Array<String> = arrayOf("application/pdf", "text/xml", "application/xml")
