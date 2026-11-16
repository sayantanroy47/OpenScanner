// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSkeletonText
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadLine
import app.openscanner.core.ui.OsPagePager
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.WorkbenchJob
import java.util.Locale

/** The words a read problem is shown with. */
internal fun readProblemRes(problem: ReadProblem): Int = when (problem) {
    ReadProblem.NO_DOCUMENT -> R.string.os_feature_money_impl_read_problem_no_document
    ReadProblem.NOT_AN_INVOICE -> R.string.os_feature_money_impl_read_problem_not_invoice
    ReadProblem.NO_TOTAL -> R.string.os_feature_money_impl_read_problem_no_total
    ReadProblem.NO_DATE -> R.string.os_feature_money_impl_read_problem_no_date
    ReadProblem.STORAGE -> R.string.os_feature_money_impl_read_problem_storage
    ReadProblem.READ -> R.string.os_feature_money_impl_read_problem_read
    ReadProblem.DELETE -> R.string.os_feature_money_impl_problem_delete
}

/**
 * What was read from a receipt or an e-invoice (M2 6.2-01, 6.2-02, FR-AI-008, FR-AI-009, FR-CNV-015), as a workbench (R.14): the
 * receipt lies on the desk with the values it was read from outlined on it, the total heads the glass sheet, and filing is the one
 * action pinned at its foot. The values, the flags and the other document actions sit in the sheet; the items and the checks are
 * under Advanced.
 *
 * The read is a suggestion; filing it as a ledger entry is the person's act, and the done card offers Undo for it. With no document
 * chosen, the screen asks which one to read; a file's read has no page on the desk, so the desk shows the receipt mark instead.
 */
@Composable
fun FinancialReadScreen(
    viewModel: FinancialReadViewModel,
    onBack: () -> Unit,
    onOpenLedger: () -> Unit,
    onEditFirst: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val locale = remember { Locale.getDefault() }
    val title = stringResource(
        if (state.fromFile) R.string.os_feature_money_impl_invoice_title else R.string.os_feature_money_impl_read_title,
    )

    if (state.choosing) {
        OsWorkbenchListFrame(title = title, onBack = onBack) { modifier ->
            DocumentPicker(
                documents = state.documents,
                onPick = { viewModel.chooseDocument(it) },
                onClose = onBack,
                modifier = modifier,
            )
        }
        return
    }

    val read = state.read
    val currency = read?.currency?.value
    val total = read?.total
    // A receipt that prints no currency is filed under the locale's currency, so its amounts show in that currency.
    val shownCurrency = currency ?: localeCurrency(locale)
    val heading = if (read != null && total != null) {
        MoneyFormat.display(total.minor, shownCurrency, locale)
    } else {
        null
    }
    val page = state.pages.getOrNull(state.pageIndex)
    val pageAspect = page?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() } ?: A4_ASPECT
    val job = readJob(state = state, onFile = { viewModel.file() }, onUndo = { viewModel.undoFiling() }, onOpenLedger = onOpenLedger)
    val itemsName = stringResource(R.string.os_feature_money_impl_read_items)
    val checksName = stringResource(R.string.os_feature_money_impl_read_checks)
    val advancedInside = listOfNotNull(
        itemsName.takeIf { read != null && read.lines.isNotEmpty() },
        checksName.takeIf { read != null && read.checks.isNotEmpty() },
    )

    OsWorkbench(
        title = title,
        onBack = onBack,
        meta = read?.let { stringResource(sourceRes(it.source)) },
        primaryLabel = stringResource(R.string.os_feature_money_impl_file),
        onPrimary = { viewModel.file() },
        primaryEnabled = read != null && state.filed == null && !state.reading && !state.filing,
        job = job,
        sheetHeading = heading,
        sheetHeadingMeta = heading?.let { stringResource(R.string.os_feature_money_impl_read_field_total) },
        page = { ReadDesk(state = state, read = read) },
        pageAspect = pageAspect,
        pageDescription = stringResource(R.string.os_feature_money_impl_read_desk_description),
        belowPage = if (state.pages.size > 1) {
            {
                OsPagePager(
                    page = state.pageIndex + 1,
                    pageCount = state.pages.size,
                    onPageChange = { viewModel.showPage(it - 1) },
                )
            }
        } else {
            null
        },
        options = { ReadOptions(state = state, read = read, locale = locale, viewModel = viewModel, onEditFirst = onEditFirst) },
        advancedInside = advancedInside,
        advanced = if (advancedInside.isEmpty() || read == null) {
            null
        } else {
            { ReadAdvanced(read = read, currency = shownCurrency, locale = locale) }
        },
    )
}

/** The job the workbench shows: the done card once the read is filed, and the failure only for a storage fault. */
@Composable
private fun readJob(
    state: FinancialReadUiState,
    onFile: () -> Unit,
    onUndo: () -> Unit,
    onOpenLedger: () -> Unit,
): WorkbenchJob {
    val filed = state.filed
    return when {
        filed != null -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_money_impl_filed),
            whereItWent = stringResource(R.string.os_feature_money_impl_filed_where),
            nextStep = stringResource(R.string.os_feature_money_impl_open_ledger),
            onNextStep = onOpenLedger,
            onUndo = onUndo,
        )

        state.problem == ReadProblem.STORAGE -> WorkbenchJob.Failed(
            reason = stringResource(R.string.os_feature_money_impl_read_problem_storage),
            onTryAgain = onFile,
        )

        else -> WorkbenchJob.Ready
    }
}

/**
 * The desk: the document's page, or the receipt mark for a file, with a stroke round each value the read took from this page.
 * A page with no picture yet shows the paper alone.
 */
@Composable
private fun BoxScope.ReadDesk(state: FinancialReadUiState, read: FinancialRead?) {
    val page = state.pages.getOrNull(state.pageIndex)
    val path = page?.let { it.renderPath ?: it.thumbPath }
    PageThumbnail(
        path = path,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.matchParentSize(),
    )
    if (read != null) {
        val boxes = readBoxesOn(read, state.pageIndex)
        val accent = OsTheme.colors.accent
        Canvas(Modifier.matchParentSize()) {
            boxes.forEach { box ->
                drawRect(
                    color = accent,
                    topLeft = Offset(box.left * size.width, box.top * size.height),
                    size = Size((box.right - box.left) * size.width, (box.bottom - box.top) * size.height),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
    }
    if (path == null && read == null) {
        OsIcon(
            icon = OsIcons.Receipt,
            contentDescription = null,
            tint = OsTheme.colors.inkMuted,
            modifier = Modifier.align(Alignment.Center).size(56.dp),
        )
    }
}

/**
 * The glass sheet's everyday part: the read's values, what the read flagged, what is still to do, and the other things the person
 * can do with this document. While the read is running, skeleton lines hold the place.
 */
@Composable
private fun ReadOptions(
    state: FinancialReadUiState,
    read: FinancialRead?,
    locale: Locale,
    viewModel: FinancialReadViewModel,
    onEditFirst: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
        if (read == null) {
            if (state.reading) OsSkeletonText(lines = SKELETON_LINES)
            state.problem?.takeIf { it != ReadProblem.STORAGE }?.let { problem ->
                Text(
                    text = stringResource(readProblemRes(problem)),
                    color = OsTheme.colors.accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            ReadBody(read = read, locale = locale)
            if (read.flagged) {
                Text(
                    text = stringResource(R.string.os_feature_money_impl_flagged),
                    color = OsTheme.colors.accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.problem?.takeIf { it != ReadProblem.STORAGE }?.let { problem ->
                Text(
                    text = stringResource(readProblemRes(problem)),
                    color = OsTheme.colors.accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (!state.fromFile && state.documentId != null) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_money_impl_edit_first),
                    onClick = { state.documentId?.let { onEditFirst(it.value) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_money_impl_read_again),
                        onClick = { viewModel.readAgain() },
                    )
                    OsTextButton(
                        text = stringResource(R.string.os_feature_money_impl_choose_another),
                        onClick = { viewModel.chooseAnother() },
                    )
                }
            }
        }
    }
}

/** The values of one read, as label and value rows, with the source and the profile above them. */
@Composable
private fun ReadBody(read: FinancialRead, locale: Locale) {
    read.profile?.let { profile ->
        Text(
            text = stringResource(R.string.os_feature_money_impl_profile, profile),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelLarge,
        )
    }
    if (read.signatureNotChecked) {
        Text(
            text = stringResource(R.string.os_feature_money_impl_signature_not_checked),
            color = OsTheme.colors.accent,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    val currency = read.currency?.value
    // The amounts are shown in the currency they are filed under, which is the locale's when the receipt prints none.
    val shownCurrency = currency ?: localeCurrency(locale)
    FieldRow(R.string.os_feature_money_impl_read_field_number, read.number?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_irn, read.irn?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_seller_tax, read.sellerTaxId?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_buyer_tax, read.buyerTaxId?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_vendor, read.vendor?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_buyer, read.buyer?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_payee, read.payeeAccount?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_date, read.date?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_due, read.dueDate?.value)
    // A receipt that prints no currency says the one it was filed under is assumed (A12c-213).
    FieldRow(
        R.string.os_feature_money_impl_read_field_currency,
        currency ?: stringResource(R.string.os_feature_money_impl_read_currency_assumed, shownCurrency),
    )
    read.subtotal?.let {
        FieldRow(R.string.os_feature_money_impl_read_field_subtotal, MoneyFormat.display(it.minor, shownCurrency, locale))
    }
    read.tax?.let { FieldRow(R.string.os_feature_money_impl_read_field_tax, MoneyFormat.display(it.minor, shownCurrency, locale)) }
    read.total?.let {
        FieldRow(R.string.os_feature_money_impl_read_field_total, MoneyFormat.display(it.minor, shownCurrency, locale))
    }
    if (read.total == null) {
        // A read with no total says so in its rows, rather than leaving the total out as if there were nothing to show.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
            Text(
                text = stringResource(R.string.os_feature_money_impl_read_field_total),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.os_feature_money_impl_check_missing),
                color = OsTheme.colors.accent,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** The items and the checks of one read, which sit under Advanced on the sheet. */
@Composable
private fun ColumnScope.ReadAdvanced(read: FinancialRead, currency: String, locale: Locale) {
    if (read.lines.isNotEmpty()) {
        OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_read_items))
        read.lines.forEach { line -> ItemRow(line, currency, locale) }
    }
    if (read.checks.isNotEmpty()) {
        OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_read_checks))
        read.checks.forEach { check -> CheckRow(check) }
    }
}

/** A label and its value, when there is a value. */
@Composable
private fun FieldRow(label: Int, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
        Text(
            text = stringResource(label),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = value,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** One item of the read: its description, its quantity as written, and its amount. */
@Composable
private fun ItemRow(line: ReadLine, currency: String, locale: Locale) {
    val amount = MoneyFormat.display(line.amountMinor, currency, locale)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
        Text(
            text = listOfNotNull(line.quantityText, line.description).joinToString(" "),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(text = amount, color = OsTheme.colors.ink, style = MaterialTheme.typography.bodyMedium)
    }
}

/** One check and whether it passed. A check that did not pass is shown as such, never corrected. */
@Composable
private fun CheckRow(check: ReadCheck) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
        Text(
            text = checkText(check),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            // A value that was not read is "not found", not "does not add up": that wording is for the sums that disagree.
            text = stringResource(
                when {
                    check.passed -> R.string.os_feature_money_impl_check_passed
                    check.rule == CheckRule.REQUIRED_FIELD -> R.string.os_feature_money_impl_check_missing
                    else -> R.string.os_feature_money_impl_check_failed
                },
            ),
            color = if (check.passed) OsTheme.colors.inkMuted else OsTheme.colors.accent,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

private const val SKELETON_LINES: Int = 4
