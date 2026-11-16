// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsWorkbenchListFrame

/** The words a form problem is shown with. */
internal fun problemRes(problem: FormProblem): Int = when (problem) {
    FormProblem.VENDOR -> R.string.os_feature_money_impl_problem_vendor
    FormProblem.DATE -> R.string.os_feature_money_impl_problem_date
    FormProblem.AMOUNT -> R.string.os_feature_money_impl_problem_amount
    FormProblem.CURRENCY -> R.string.os_feature_money_impl_problem_currency
    FormProblem.TAX -> R.string.os_feature_money_impl_problem_tax
    FormProblem.CATEGORY -> R.string.os_feature_money_impl_problem_category
    FormProblem.NOT_FOUND -> R.string.os_feature_money_impl_problem_not_found
    FormProblem.STORAGE -> R.string.os_feature_money_impl_problem_storage
    FormProblem.RESTORE -> R.string.os_feature_money_impl_problem_restore
    FormProblem.DELETE -> R.string.os_feature_money_impl_problem_delete
}

/**
 * The add and change form of one ledger entry (M2 6.2-03, FR-AI-012).
 *
 * A form opened from a document says it was read from the receipt's text, and nothing is written until Save. A delete is undone from a
 * snackbar here; if the snackbar is left alone, the delete stands and the screen closes.
 */
@Composable
fun ExpenseEditorScreen(
    viewModel: ExpenseEditorViewModel,
    onDone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hostState = remember { SnackbarHostState() }
    val deletedMessage = stringResource(R.string.os_feature_money_impl_deleted)
    val undoLabel = stringResource(R.string.os_feature_money_impl_undo)
    var newCategory by rememberSaveable { mutableStateOf("") }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val discardTitle = stringResource(R.string.os_feature_money_impl_discard_title)
    val discardConsequence = stringResource(R.string.os_feature_money_impl_discard_consequence)
    val discardConfirm = stringResource(R.string.os_feature_money_impl_discard_confirm)

    LaunchedEffect(state.saved) {
        if (state.saved) onDone()
    }
    LaunchedEffect(state.deleted) {
        if (state.deleted != null) {
            val result = hostState.showSnackbar(message = deletedMessage, actionLabel = undoLabel)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete() else onDone()
        }
    }

    Box(Modifier.fillMaxSize()) {
        OsWorkbenchListFrame(
            title = stringResource(
                if (state.isNew) R.string.os_feature_money_impl_form_new_title else R.string.os_feature_money_impl_form_edit_title,
            ),
            // Leaving a form with a change in it asks first, so a typed amount is not lost by a stray Back (A12c-216).
            onBack = { if (state.changed) confirmDiscard = true else onDone() },
            primaryLabel = stringResource(R.string.os_feature_money_impl_save),
            onPrimary = { viewModel.save() },
            primaryEnabled = !state.saving,
        ) { modifier ->
            Column(
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.prefilled) {
                    Text(
                        text = stringResource(R.string.os_feature_money_impl_prefilled),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                EntryField(
                    value = state.vendor,
                    label = R.string.os_feature_money_impl_field_vendor,
                    onChange = { viewModel.onField(ExpenseField.VENDOR, it) },
                    error = state.problem == FormProblem.VENDOR,
                )
                EntryField(
                    value = state.date,
                    label = R.string.os_feature_money_impl_field_date,
                    onChange = { viewModel.onField(ExpenseField.DATE, it) },
                    error = state.problem == FormProblem.DATE,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EntryField(
                        value = state.amount,
                        label = R.string.os_feature_money_impl_field_amount,
                        keyboard = KeyboardType.Decimal,
                        onChange = { viewModel.onField(ExpenseField.AMOUNT, it) },
                        modifier = Modifier.weight(2f),
                        error = state.problem == FormProblem.AMOUNT,
                    )
                    EntryField(
                        value = state.currency,
                        label = R.string.os_feature_money_impl_field_currency,
                        onChange = { viewModel.onField(ExpenseField.CURRENCY, it) },
                        modifier = Modifier.weight(1f),
                        error = state.problem == FormProblem.CURRENCY,
                    )
                }
                if (state.currencyAssumed) {
                    Text(
                        text = stringResource(R.string.os_feature_money_impl_currency_assumed, state.currency),
                        color = OsTheme.colors.accent,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                EntryField(
                    value = state.tax,
                    label = R.string.os_feature_money_impl_field_tax,
                    keyboard = KeyboardType.Decimal,
                    onChange = { viewModel.onField(ExpenseField.TAX, it) },
                    error = state.problem == FormProblem.TAX,
                )

                OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_field_category))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OsChip(
                        text = stringResource(R.string.os_feature_money_impl_category_none),
                        selected = state.categoryId == null,
                        onClick = { viewModel.pickCategory(null) },
                        tone = ChipTone.INK,
                    )
                    state.categories.forEach { category ->
                        OsChip(
                            text = categoryLabel(category),
                            selected = state.categoryId == category.id,
                            onClick = { viewModel.pickCategory(category.id) },
                            tone = ChipTone.INK,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newCategory,
                        onValueChange = { newCategory = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.os_feature_money_impl_category_name_hint)) },
                        modifier = Modifier.weight(1f),
                    )
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_money_impl_category_add),
                        enabled = newCategory.isNotBlank(),
                        onClick = {
                            // The name stays in the field until the category exists, so a refused name is not lost.
                            viewModel.addCategory(newCategory) { newCategory = "" }
                        },
                    )
                }

                EntryField(
                    value = state.note,
                    label = R.string.os_feature_money_impl_field_note,
                    onChange = { viewModel.onField(ExpenseField.NOTE, it) },
                )

                state.problem?.let { problem ->
                    Text(
                        text = stringResource(problemRes(problem)),
                        color = OsTheme.colors.accent,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                if (!state.isNew) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_money_impl_delete),
                        onClick = { viewModel.delete() },
                    )
                }
            }
        }
        OsSnackbarHost(hostState, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
        if (confirmDiscard) {
            ConfirmSheet(
                title = discardTitle,
                consequence = discardConsequence,
                confirmLabel = discardConfirm,
                onConfirm = {
                    confirmDiscard = false
                    onDone()
                },
                onDismiss = { confirmDiscard = false },
            )
        }
    }
}

/** One text field of the form, labelled, with the keyboard the value needs. A field the problem names is marked as in error. */
@Composable
private fun EntryField(
    value: String,
    label: Int,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    error: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        isError = error,
        modifier = modifier.fillMaxWidth(),
    )
}
