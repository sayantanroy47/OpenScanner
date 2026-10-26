// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme

/** One masked passphrase field, in the app's field style (the PDF tools' password field is the same shape). */
@Composable
internal fun PassphraseField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = OsTheme.colors.inkMuted)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { contentDescription = label },
        )
    }
}

/**
 * A new passphrase, typed twice, with a strength hint under it. [onValid] is told the passphrase when both fields agree and it
 * is long enough, and null otherwise, so the action that uses it can be enabled exactly then.
 */
@Composable
internal fun NewPassphrase(
    onValid: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    fun report() {
        onValid(first.takeIf { it == second && PassphraseStrength.of(it) != PassphraseStrength.TOO_SHORT })
    }
    Column(modifier.fillMaxWidth()) {
        PassphraseField(
            value = first,
            onValueChange = {
                first = it
                report()
            },
            label = stringResource(R.string.os_feature_backup_impl_passphrase_field),
        )
        val strength = PassphraseStrength.of(first)
        Text(
            text = stringResource(BackupWords.strength(strength)),
            style = MaterialTheme.typography.bodySmall,
            color = when (strength) {
                // Before anything is typed the rule is a hint, not an error.
                PassphraseStrength.TOO_SHORT, PassphraseStrength.WEAK -> if (first.isEmpty()) OsTheme.colors.inkMuted else OsTheme.colors.error
                PassphraseStrength.FAIR -> OsTheme.colors.inkMuted
                PassphraseStrength.STRONG -> OsTheme.colors.success
            },
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        PassphraseField(
            value = second,
            onValueChange = {
                second = it
                report()
            },
            label = stringResource(R.string.os_feature_backup_impl_passphrase_again),
        )
        if (second.isNotEmpty() && second != first) {
            Text(
                text = stringResource(R.string.os_feature_backup_impl_passphrase_mismatch),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Asks for the scheduled backups' passphrase. [onSave] is told it; the dialog never keeps it. */
@Composable
internal fun PassphraseDialog(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var valid by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.os_feature_backup_impl_passphrase_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.os_feature_backup_impl_passphrase_dialog_text),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                NewPassphrase(onValid = { valid = it })
            }
        },
        confirmButton = {
            OsTextButton(
                text = stringResource(R.string.os_feature_backup_impl_save),
                enabled = valid != null,
                onClick = { valid?.let(onSave) },
            )
        },
        dismissButton = {
            OsTextButton(text = stringResource(R.string.os_feature_backup_impl_cancel), onClick = onDismiss)
        },
    )
}
