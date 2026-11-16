// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.CustomFieldRules
import app.openscanner.core.domain.fields.CustomFieldValue
import app.openscanner.core.domain.fields.FieldKind

/**
 * The document's custom fields, listed under the details and each edited in place (M6 6.1-05, FR-AI-007).
 *
 * Each field takes the input its kind needs: text, a number, a date, an amount with its currency, or one of the field's options. A value
 * is saved in its canonical form by the caller; one that does not fit its kind is refused there, and the screen says so. Nothing is drawn
 * when the document's type defines no fields, so a document without them looks as it did before.
 */
@Composable
internal fun CustomFieldsSection(
    fields: List<CustomFieldDef>,
    values: Map<String, CustomFieldValue>,
    onSave: (fieldId: String, value: String) -> Unit,
    onClear: (fieldId: String) -> Unit,
) {
    if (fields.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_fields_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        fields.forEach { definition ->
            FieldEditor(
                definition = definition,
                current = values[definition.id]?.value,
                onSave = { value -> onSave(definition.id, value) },
                onClear = { onClear(definition.id) },
            )
            OsDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldEditor(
    definition: CustomFieldDef,
    current: String?,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
) {
    // Saved with the editor's draft, so an editor that is open when the process dies is still open, with what was typed.
    var editing by rememberSaveable(definition.id, current) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            text = definition.name,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelLarge,
        )
        Text(
            text = current ?: stringResource(R.string.os_feature_document_impl_fields_not_set),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (!editing) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_document_impl_fields_edit),
                    onClick = { editing = true },
                )
                if (current != null) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_document_impl_fields_clear),
                        onClick = onClear,
                    )
                }
            }
            return@Column
        }
        when (definition.kind) {
            FieldKind.CHOICE -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    definition.choices.forEach { option ->
                        OsChip(
                            text = option,
                            selected = current.equals(option, ignoreCase = true),
                            onClick = {
                                onSave(option)
                                editing = false
                            },
                        )
                    }
                }
            }

            FieldKind.MONEY -> {
                MoneyEditor(
                    current = current,
                    onSave = { value ->
                        onSave(value)
                        editing = false
                    },
                    onCancel = { editing = false },
                )
            }

            else -> {
                PlainEditor(
                    kind = definition.kind,
                    current = current,
                    onSave = { value ->
                        onSave(value)
                        editing = false
                    },
                    onCancel = { editing = false },
                )
            }
        }
    }
}

/** A text, number or date field: one input, with the number keyboard for a number and the accepted forms for a date. */
@Composable
private fun PlainEditor(
    kind: FieldKind,
    current: String?,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var draft by rememberSaveable(current, kind) { mutableStateOf(current.orEmpty()) }
    // A value that does not parse as the field's kind is not saved: the editor stays open with the reason beside the input,
    // so the typed text is not lost.
    var refused by rememberSaveable(current, kind) { mutableStateOf(false) }
    OutlinedTextField(
        value = draft,
        onValueChange = {
            draft = it
            refused = false
        },
        singleLine = true,
        keyboardOptions = if (kind == FieldKind.NUMBER) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        label = { Text(stringResource(R.string.os_feature_document_impl_fields_value)) },
        isError = refused,
        supportingText = if (refused) {
            { Text(stringResource(R.string.os_feature_document_impl_notice_field_refused)) }
        } else if (kind == FieldKind.DATE) {
            { Text(stringResource(R.string.os_feature_document_impl_fields_date_hint)) }
        } else {
            null
        },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    EditorButtons(
        onSave = {
            if (CustomFieldRules.normalise(kind, draft) == null) {
                refused = true
            } else {
                onSave(draft)
            }
        },
        onCancel = onCancel,
    )
}

/** An amount and its currency, in two inputs; the saved value is the amount, then the currency, as one line. */
@Composable
private fun MoneyEditor(
    current: String?,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val (startAmount, startCurrency) = splitMoney(current)
    var amount by rememberSaveable(current) { mutableStateOf(startAmount) }
    var currency by rememberSaveable(current) { mutableStateOf(startCurrency) }
    // As for a plain field: an amount that does not parse is not saved, and the editor stays open with the reason shown.
    var refused by rememberSaveable(current) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        OutlinedTextField(
            value = amount,
            onValueChange = {
                amount = it
                refused = false
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            label = { Text(stringResource(R.string.os_feature_document_impl_fields_amount)) },
            isError = refused,
            supportingText = if (refused) {
                { Text(stringResource(R.string.os_feature_document_impl_notice_field_refused)) }
            } else {
                null
            },
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(
            value = currency,
            onValueChange = {
                currency = it.take(MAX_CURRENCY)
                refused = false
            },
            singleLine = true,
            label = { Text(stringResource(R.string.os_feature_document_impl_fields_currency)) },
            modifier = Modifier.width(112.dp),
        )
    }
    EditorButtons(
        onSave = {
            val value = listOf(amount.trim(), currency.trim()).filter { it.isNotEmpty() }.joinToString(" ")
            if (CustomFieldRules.normalise(FieldKind.MONEY, value) == null) {
                refused = true
            } else {
                onSave(value)
            }
        },
        onCancel = onCancel,
    )
}

@Composable
private fun EditorButtons(onSave: () -> Unit, onCancel: () -> Unit) {
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OsPrimaryButton(text = stringResource(R.string.os_feature_document_impl_fields_save), onClick = onSave)
        OsSecondaryButton(text = stringResource(R.string.os_feature_document_impl_fields_cancel), onClick = onCancel)
    }
}

/** The amount and currency of a stored money value such as `12.50 EUR`; a value with no currency has an empty one. */
internal fun splitMoney(value: String?): Pair<String, String> {
    if (value.isNullOrBlank()) return "" to ""
    val parts = value.trim().split(' ', limit = 2)
    return parts[0] to (parts.getOrNull(1).orEmpty())
}

private const val MAX_CURRENCY = 3
