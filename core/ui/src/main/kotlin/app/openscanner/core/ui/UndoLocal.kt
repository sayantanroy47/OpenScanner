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

/** Convenience: shows an undo affordance (8 seconds, with the countdown ring) when a shell is present. */
@Composable
fun rememberUndoAction(): (String, String, suspend () -> Unit) -> Unit {
    val host = LocalUndoHost.current
    return remember(host) {
        { message, label, onUndo -> host?.showUndo(message, label, onUndo) }
    }
}

/**
 * Offers Undo for a held delete (Milestone R D4): something with no Trash home that is hidden at once and deleted for real
 * when the undo window closes.
 *
 * The owner holds the delete first (in its view model: `PendingDeletes.schedule(id, kind)`, then hide the row), then calls
 * [offer]. Exactly one of the two callbacks runs, once:
 * - `onUndo` when the person taps Undo or presses Ctrl+Z: cancel the held delete (`PendingDeletes.cancel`) and show the
 *   thing again;
 * - `onCommit` when the window closes any other way, including the screen going away first: delete it for real. It is
 *   not a suspend function because it can run as the screen's scope is cancelled, so it hands the work to a scope that
 *   outlives the screen (`PendingDeletes.commitLater`).
 *
 * A process death inside the window runs neither; `PendingDeletes.settle` completes the delete on the next start.
 */
fun interface PendingDeleteOffer {
    fun offer(message: String, undoLabel: String, onCommit: () -> Unit, onUndo: suspend () -> Unit)
}

/**
 * The [PendingDeleteOffer] for this screen: the shell's undo host with its 8-second window and ring.
 *
 * Outside the shell (previews, tests) there is no snackbar to undo from, so the delete is committed at once rather than
 * left held until the next start.
 */
@Composable
fun rememberPendingDelete(): PendingDeleteOffer {
    val host = LocalUndoHost.current
    return remember(host) {
        PendingDeleteOffer { message, undoLabel, onCommit, onUndo ->
            if (host == null) {
                onCommit()
            } else {
                host.offerUndo(message = message, undoLabel = undoLabel, onClosed = onCommit, onUndo = onUndo)
            }
        }
    }
}
