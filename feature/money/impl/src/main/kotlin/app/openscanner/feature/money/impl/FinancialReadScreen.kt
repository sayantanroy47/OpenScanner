// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadLine
import app.openscanner.core.ui.OsScreen
import java.util.Locale

/** The words a read problem is shown with. */
internal fun readProblemRes(problem: ReadProblem): Int = when (problem) {
    ReadProblem.NO_DOCUMENT -> R.string.os_feature_money_impl_read_problem_no_document
    ReadProblem.NOT_AN_INVOICE -> R.string.os_feature_money_impl_read_problem_not_invoice
    ReadProblem.NO_TOTAL -> R.string.os_feature_money_impl_read_problem_no_total
    ReadProblem.STORAGE -> R.string.os_feature_money_impl_read_problem_storage
}

/**
 * What was read from a receipt or an e-invoice (M2 6.2-01, 6.2-02, FR-AI-008, FR-AI-009, FR-CNV-015): the values with their source, the
 * items, and every check the numbers went through. The read is a suggestion; filing it as a ledger entry is the person's act.
 *
 * With no document chosen, the screen asks which one to read. A read that failed a check says so, and is still filed only on the
 * person's tap.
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
    val hostState = remember { SnackbarHostState() }
    val filedMessage = stringResource(R.string.os_feature_money_impl_filed)
    val undoLabel = stringResource(R.string.os_feature_money_impl_undo)

    LaunchedEffect(state.filed) {
        if (state.filed != null) {
            val result = hostState.showSnackbar(message = filedMessage, actionLabel = undoLabel)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoFiling()
        }
    }

    Box(Modifier.fillMaxSize()) {
        OsScreen(
            title = stringResource(
                if (state.fromFile) R.string.os_feature_money_impl_invoice_title else R.string.os_feature_money_impl_read_title,
            ),
        ) { modifier ->
            if (state.choosing) {
                DocumentPicker(
                    documents = state.documents,
                    onPick = { viewModel.chooseDocument(it) },
                    onClose = onBack,
                    modifier = modifier,
                )
            } else {
                Column(
                    modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val read = state.read
                    if (read == null) {
                        if (state.reading) {
                            Text(
                                text = stringResource(R.string.os_feature_money_impl_read_nothing),
                                color = OsTheme.colors.inkMuted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    } else {
                        ReadBody(read = read, locale = locale)
                    }

                    state.problem?.let { problem ->
                        Text(
                            text = stringResource(readProblemRes(problem)),
                            color = OsTheme.colors.accent,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    if (read != null) {
                        if (read.flagged) {
                            Text(
                                text = stringResource(R.string.os_feature_money_impl_flagged),
                                color = OsTheme.colors.accent,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (state.filed == null) {
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_money_impl_file),
                                onClick = { viewModel.file() },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            )
                        } else {
                            Text(
                                text = filedMessage,
                                style = MaterialTheme.typography.labelLarge,
                                color = OsTheme.colors.ink,
                            )
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_money_impl_open_ledger),
                                onClick = onOpenLedger,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (!state.fromFile && state.documentId != null) {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_edit_first),
                            onClick = { state.documentId?.let { onEditFirst(it.value) } },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        OsSnackbarHost(hostState, Modifier.align(Alignment.BottomCenter))
    }
}

/** The values, items and checks of one read. */
@Composable
private fun ReadBody(read: FinancialRead, locale: Locale) {
    read.profile?.let { profile ->
        Text(
            text = stringResource(R.string.os_feature_money_impl_profile, profile),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelLarge,
        )
    }
    Text(
        text = stringResource(sourceRes(read.source)),
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.labelLarge,
    )
    val currency = read.currency?.value
    if (read.signatureNotChecked) {
        Text(
            text = stringResource(R.string.os_feature_money_impl_signature_not_checked),
            color = OsTheme.colors.accent,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    FieldRow(R.string.os_feature_money_impl_read_field_number, read.number?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_irn, read.irn?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_seller_tax, read.sellerTaxId?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_buyer_tax, read.buyerTaxId?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_vendor, read.vendor?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_buyer, read.buyer?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_payee, read.payeeAccount?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_date, read.date?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_due, read.dueDate?.value)
    FieldRow(R.string.os_feature_money_impl_read_field_currency, currency)
    if (currency != null) {
        read.subtotal?.let { FieldRow(R.string.os_feature_money_impl_read_field_subtotal, MoneyFormat.display(it.minor, currency, locale)) }
        read.tax?.let { FieldRow(R.string.os_feature_money_impl_read_field_tax, MoneyFormat.display(it.minor, currency, locale)) }
        read.total?.let { FieldRow(R.string.os_feature_money_impl_read_field_total, MoneyFormat.display(it.minor, currency, locale)) }
    }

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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
private fun ItemRow(line: ReadLine, currency: String?, locale: Locale) {
    val amount = if (currency != null) MoneyFormat.display(line.amountMinor, currency, locale) else line.amountMinor.toString()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
