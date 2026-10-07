// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import app.openscanner.core.designsystem.component.UndoHost

/**
 * The app's one snackbar queue (FR-UX-005).
 *
 * Undo is the app's answer to a destructive action, and there is exactly one place it can appear, so
 * the shell owns the host and every feature reaches it through this local. A feature never creates
 * its own snackbar host, which is what keeps the app from stacking two of them.
 */
val LocalUndoHost = compositionLocalOf<UndoHost?> { null }

/** The app's one snackbar host state, installed by the shell. */
val LocalSnackbarHostState = compositionLocalOf<SnackbarHostState?> { null }

/** The undo host, or null when the screen is rendered outside the shell (previews, tests). */
val currentUndoHost: UndoHost?

    @Composable get() = LocalUndoHost.current

/** Convenience: shows an undo affordance when a shell is present. */
@Composable
fun rememberUndoAction(): (String, String, suspend () -> Unit) -> Unit {
    val host = LocalUndoHost.current
    return remember(host) {
        { message, label, onUndo -> host?.showUndo(message, label, onUndo) }
    }
}
