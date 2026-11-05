// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * A labelled single field on the field surface, the same paper-and-ink input the search bar uses (phase 2.4).
 *
 * The label is visible text above the field, not a floating placeholder: a person who has entered a value still reads what it
 * is for, and TalkBack reads the label as the field's name. The field is at least 48 dp tall, so it is a usable touch target.
 *
 * @param value the text shown; the caller owns it, so every keystroke is a change the caller decides about.
 */
@Composable
fun OsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    /** Shows dots in place of the characters: a token, a key or a password (M7). */
    secret: Boolean = false,
    /**
     * The value is not accepted: the outline turns to the error colour and [supportingText] says why. The field also carries the
     * message as its error, so TalkBack reads it with the field (A13b-043).
     */
    isError: Boolean = false,
    /** A line under the field: a hint, or with [isError] the reason the value is wrong (A13b-043). */
    supportingText: String? = null,
) {
    // Counts this field into the shell's focus counter while it has focus (A13b-041): the shell's Ctrl+Z, Delete and Escape then
    // stay with the text. The hold remembers whether it counted, so leaving the composition while focused never leaves a count behind.
    val focus = LocalTextFieldFocus.current
    val hold = remember(focus) { TextFieldFocusHold(focus) }
    DisposableEffect(hold) {
        onDispose { hold.set(false) }
    }
    Column(modifier.fillMaxWidth()) {
        // The label is drawn for sighted people only: the field carries it as its name below, so TalkBack reads it once,
        // on the edit box, rather than as a separate line the person has to walk past.
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            // A disabled field reads as disabled in its label and its text, not only by refusing the keyboard.
            color = if (enabled) OsTheme.colors.inkMuted else OsTheme.colors.inkFaint,
            modifier = Modifier.padding(bottom = 6.dp).clearAndSetSemantics { },
        )
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = singleLine,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) OsTheme.colors.ink else OsTheme.colors.inkFaint),
            cursorBrush = SolidColor(OsTheme.colors.accent),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = label
                    if (isError && supportingText != null) error(supportingText)
                }
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(OsTheme.shape.chip))
                .background(OsTheme.colors.field)
                .then(
                    if (isError) {
                        Modifier.border(1.dp, OsTheme.colors.error, RoundedCornerShape(OsTheme.shape.chip))
                    } else {
                        Modifier
                    },
                )
                .onFocusChanged { hold.set(it.isFocused) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        if (supportingText != null) {
            Text(
                text = supportingText,
                color = if (isError) OsTheme.colors.error else OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** Counts one field into [focus] while the field holds focus, and takes it out again when the field lets go (A13b-041). */
private class TextFieldFocusHold(private val focus: TextFieldFocus?) {
    private var held = false

    fun set(hasFocus: Boolean) {
        if (hasFocus == held) return
        held = hasFocus
        if (hasFocus) focus?.enter() else focus?.leave()
    }
}
