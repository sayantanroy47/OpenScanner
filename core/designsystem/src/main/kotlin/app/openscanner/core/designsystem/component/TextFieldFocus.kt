// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * How many text fields hold keyboard focus (A13b-041).
 *
 * A focused field keeps the keys that edit it: Ctrl+Z in a field is not the app's undo of the last delete, and Delete and Escape
 * belong to the text. The shell provides one counter through [LocalTextFieldFocus]. Each [OsTextField] counts itself in while it
 * has focus and out when it loses it or leaves the composition, and the shortcut router reads [active] before it answers Undo,
 * Delete or Escape.
 */
class TextFieldFocus {
    private val held = mutableIntStateOf(0)

    /** True while at least one text field holds focus. */
    val active: Boolean get() = held.intValue > 0

    /** A field gained focus. Called by [OsTextField]. */
    fun enter() {
        held.intValue += 1
    }

    /** A field lost focus or left the composition. Never goes below zero. Called by [OsTextField]. */
    fun leave() {
        if (held.intValue > 0) held.intValue -= 1
    }
}

/** The app's text-field focus counter, provided by the shell. Null outside the shell, where no field is counted. */
val LocalTextFieldFocus = staticCompositionLocalOf<TextFieldFocus?> { null }
