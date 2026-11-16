// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsLog
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.ui.OsWorkbenchListFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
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

/**
 * The ledger (M2 6.2-03, FR-AI-012): the period's entries and their totals, with the ways to add to it.
 *
 * A list screen on the workbench's frame (R.14): the back arrow, "Expenses" and its one line, "Add an entry" as the + icon, and
 * "Read a receipt" as the one action pinned at the foot. Everyday choices are the period (three segments) and one row that opens the
 * category sheet, so the eight category chips are gone. Totals are a figure, and Report, E-invoice and Warranties are three tiles.
 */
@Composable
fun LedgerScreen(
    viewModel: LedgerViewModel,
    onBack: () -> Unit,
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
    // Back at the front the periods are counted from today again, so a month that ended while the ledger was away is not still this month.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshToday()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val hostState = remember { SnackbarHostState() }
    val locale = remember { Locale.getDefault() }
    val deletedMessage = stringResource(R.string.os_feature_money_impl_deleted)
    val undoLabel = stringResource(R.string.os_feature_money_impl_undo)
    val restoreFailedMessage = stringResource(R.string.os_feature_money_impl_restore_failed)
    val deleteFailedMessage = stringResource(R.string.os_feature_money_impl_problem_delete)
    var pickingCategory by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.lastDeleted) {
        if (state.lastDeleted != null) {
            val result = hostState.showSnackbar(message = deletedMessage, actionLabel = undoLabel)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete() else viewModel.dismissUndo()
        }
    }

    LaunchedEffect(state.restoreFailed) {
        if (state.restoreFailed) {
            hostState.showSnackbar(message = restoreFailedMessage)
            viewModel.acknowledgeRestoreFailure()
        }
    }

    LaunchedEffect(state.deleteFailed) {
        if (state.deleteFailed) {
            hostState.showSnackbar(message = deleteFailedMessage)
            viewModel.acknowledgeDeleteFailure()
        }
    }

    val invoiceOpenFailed = stringResource(R.string.os_feature_money_impl_invoice_open_failed)
    val pickInvoice = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                // The type lookup and the first read may wait on a document provider, which can be cloud-backed: both leave the main thread.
                // A provider that refuses the file, or a file that has gone, is a file that did not open; it must not end the app.
                val path = try {
                    withContext(Dispatchers.IO) {
                        val typedAsPdf = context.contentResolver.getType(uri).orEmpty().contains("pdf")
                        context.contentResolver.openInputStream(uri)?.buffered()?.use { input ->
                            // A file provider may report a PDF as a generic type, so the file's opening bytes decide when the type does not.
                            val pdf = typedAsPdf || input.startsWithPdfSignature()
                            stageInvoice(input, if (pdf) "pdf" else "xml")
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    OsLog.e("Money", "invoice copy failed", failure)
                    null
                }
                if (path != null) {
                    onOpenInvoice(path)
                } else {
                    hostState.showSnackbar(message = invoiceOpenFailed)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        OsWorkbenchListFrame(
            title = stringResource(R.string.os_feature_money_impl_ledger_title),
            onBack = onBack,
            meta = stringResource(R.string.os_feature_money_impl_ledger_subtitle),
            primaryLabel = stringResource(R.string.os_feature_money_impl_action_read),
            onPrimary = onReadReceipt,
            primaryIcon = OsIcons.Receipt,
            actions = {
                OsIconButton(
                    icon = OsIcons.Add,
                    contentDescription = stringResource(R.string.os_feature_money_impl_action_add),
                    onClick = onAdd,
                )
            },
        ) { modifier ->
            LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = OsSpacing.xl)) {
                item {
                    OsSegmentedControl(
                        options = MoneyPeriod.entries.toList(),
                        selected = state.period,
                        onSelect = viewModel::pickPeriod,
                        label = { periodLabel(it) },
                        modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs),
                    )
                }
                item {
                    CategoryRow(
                        selectedName = state.categories
                            .firstOrNull { it.id == state.categoryFilter }
                            ?.let { categoryLabel(it) }
                            ?: stringResource(R.string.os_feature_money_impl_category_all_long),
                        onOpen = { pickingCategory = true },
                    )
                }
                // A "Total" heading over nothing read as a missing number; with no entries in the period the empty state says so.
                if (state.totalsByCurrency.isNotEmpty())
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs)) {
                            Text(
                                text = stringResource(R.string.os_feature_money_impl_totals),
                                style = MaterialTheme.typography.labelLarge,
                                color = OsTheme.colors.inkMuted,
                            )
                            state.totalsByCurrency.forEach { (currency, total) ->
                                Text(
                                    text = MoneyFormat.display(total, currency, locale),
                                    style = MaterialTheme.typography.headlineSmall.tabular(),
                                    color = OsTheme.colors.ink,
                                )
                            }
                        }
                    }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                    ) {
                        LedgerTile(
                            icon = OsIcons.Pages,
                            label = stringResource(R.string.os_feature_money_impl_action_report),
                            onClick = onReport,
                            modifier = Modifier.weight(1f),
                        )
                        LedgerTile(
                            icon = OsIcons.Page,
                            label = stringResource(R.string.os_feature_money_impl_action_invoice_short),
                            onClick = { pickInvoice.launch(INVOICE_TYPES) },
                            modifier = Modifier.weight(1f),
                        )
                        LedgerTile(
                            icon = OsIcons.Shield,
                            label = stringResource(R.string.os_feature_money_impl_action_warranties),
                            onClick = onWarranties,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (state.loaded && state.entries.isEmpty()) {
                    item {
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_money_impl_empty_title),
                            message = stringResource(R.string.os_feature_money_impl_empty_message),
                            // Secondary: Read a receipt below is the screen's one saffron action (critique 2026-10-26).
                            action = {
                                OsSecondaryButton(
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
            }
        }
        if (pickingCategory) {
            CategorySheet(
                categories = state.categories,
                selected = state.categoryFilter,
                onPick = { id ->
                    viewModel.pickCategory(id)
                    pickingCategory = false
                },
                onDismiss = { pickingCategory = false },
            )
        }
        OsSnackbarHost(hostState, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
    }
}

/** The one 48 dp control that narrows the list to a category: its name, and a chevron that opens the category sheet. */
@Composable
private fun CategoryRow(selectedName: String, onOpen: () -> Unit) {
    OsListRow(
        title = selectedName,
        subtitle = stringResource(R.string.os_feature_money_impl_category_row),
        onClick = onOpen,
        trailing = { OsIcon(icon = OsIcons.ChevronDown, contentDescription = null, tint = OsTheme.colors.inkMuted) },
        modifier = Modifier.padding(horizontal = OsSpacing.md),
    )
}

/** The categories to narrow the ledger to, with "All categories" first. The choice closes the sheet. */
@Composable
private fun CategorySheet(
    categories: List<ExpenseCategory>,
    selected: ExpenseCategoryId?,
    onPick: (ExpenseCategoryId?) -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_money_impl_category_pick_title),
    ) {
        OsListRow(
            title = stringResource(R.string.os_feature_money_impl_category_all_long),
            onClick = { onPick(null) },
            trailing = checkMark(selected == null),
        )
        categories.forEach { category ->
            OsListRow(
                title = categoryLabel(category),
                onClick = { onPick(category.id) },
                trailing = checkMark(selected == category.id),
            )
        }
    }
}

/** A check for the chosen row of a sheet, or nothing for the rows not chosen. */
private fun checkMark(chosen: Boolean): (@Composable () -> Unit)? = if (chosen) {
    { OsIcon(icon = OsIcons.Check, contentDescription = null, tint = OsTheme.colors.accent) }
} else {
    null
}

/** One of the three tiles under the totals: an icon above its name, as one button of at least 48 dp. */
@Composable
private fun LedgerTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .defaultMinSize(minHeight = 88.dp)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(OsTheme.colors.card)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(OsSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
    ) {
        OsIcon(icon = icon, contentDescription = null, tint = OsTheme.colors.ink)
        // One line that steps down to fit a narrow tile (360 dp, 200 % text), so a word such as "Warranties" is not broken across
        // lines. Past the smallest step it ends with an ellipsis instead.
        BasicText(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(color = OsTheme.colors.ink),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(
                minFontSize = TILE_MIN_SIZE,
                maxFontSize = MaterialTheme.typography.labelLarge.fontSize,
                stepSize = 1.sp,
            ),
        )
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
    // The date reads as the person's locale writes it, the same as the date field of the form (A12b-D02).
    val subtitle = listOfNotNull(MoneyFormat.dateText(entry.occurredOn, locale), categoryName).joinToString(" · ")
    OsListRow(
        title = entry.vendor.ifBlank { entry.note },
        subtitle = subtitle,
        onClick = onOpen,
        modifier = Modifier.padding(horizontal = OsSpacing.md),
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = MoneyFormat.display(entry.amountMinor, entry.currency, locale),
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = OsTheme.colors.ink,
                )
                Spacer(Modifier.width(OsSpacing.xxs))
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_money_impl_delete),
                    onClick = onDelete,
                )
            }
        },
    )
}

private val INVOICE_TYPES: Array<String> = arrayOf("application/pdf", "text/xml", "application/xml")

private val PDF_SIGNATURE: ByteArray = "%PDF".toByteArray(Charsets.US_ASCII)

/** Whether the stream opens with the PDF signature. The stream is put back where it was, so the file is still staged whole. */
private fun BufferedInputStream.startsWithPdfSignature(): Boolean {
    mark(PDF_SIGNATURE.size)
    val head = ByteArray(PDF_SIGNATURE.size)
    val count = read(head)
    reset()
    return count == PDF_SIGNATURE.size && head.contentEquals(PDF_SIGNATURE)
}

/** The smallest a tile's name steps down to before the tile's words are cut; below this the name would be hard to read. */
private val TILE_MIN_SIZE = 11.sp
