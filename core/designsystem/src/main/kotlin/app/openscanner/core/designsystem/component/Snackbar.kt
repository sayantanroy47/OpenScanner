// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The undo-first snackbar host (FR-UX-005).
 *
 * The app prefers an undo snackbar over a confirmation dialog: destructive actions apply
 * immediately and offer a way back for a few seconds. Only irreversible steps ("Finalize", "Empty
 * trash") ask first.
 */
@Composable
fun OsSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    val container = OsTheme.colors.surfaceRaised
    val content = OsTheme.colors.ink
    val action = OsTheme.colors.accent
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        Snackbar(
            snackbarData = data,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(OsTheme.shape.chip),
            containerColor = container,
            contentColor = content,
            actionColor = action,
            actionContentColor = action,
            dismissActionContentColor = content,
        )
    }
}

/** Snackbar visuals with the app's own flags (colour comes from the theme, not from the caller). */
@Immutable
data class OsSnackbarVisuals(
    override val message: String,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = if (actionLabel != null) {
        SnackbarDuration.Short
    } else {
        SnackbarDuration.Short
    },
) : SnackbarVisuals

/**
 * The undo-first host: `showUndo("Page deleted") { restore() }` returns true when the user undid.
 */
class UndoHost(
    private val hostState: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    fun show(message: String, actionLabel: String? = null, duration: SnackbarDuration = SnackbarDuration.Short) {
        scope.launch {
            hostState.showSnackbar(OsSnackbarVisuals(message = message, actionLabel = actionLabel, duration = duration))
        }
    }

    suspend fun showSuspend(message: String, actionLabel: String? = null): SnackbarResult =
        hostState.showSnackbar(OsSnackbarVisuals(message = message, actionLabel = actionLabel))

    /** The newest undo still on offer: the one Ctrl+Z runs (FR-UX-008). Cleared when its snackbar goes away. */
    private var newest: UndoOffer? = null

    /** Shows [message] with an Undo action and runs [onUndo] only when the user taps it or presses Ctrl+Z. */
    fun showUndo(message: String, undoLabel: String, onUndo: suspend () -> Unit) {
        scope.launch {
            val offer = UndoOffer(onUndo)
            newest = offer
            val result = hostState.showSnackbar(
                OsSnackbarVisuals(
                    message = message,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short,
                ),
            )
            if (result == SnackbarResult.ActionPerformed) {
                take(offer)
            } else if (newest === offer) {
                newest = null
            }
        }
    }

    /**
     * Runs the newest undo still on offer, as its snackbar's Undo would, and dismisses the snackbar on screen. False
     * when no undo is waiting, so the key goes on to the screen beneath it.
     */
    fun undoLast(): Boolean {
        val offer = newest ?: return false
        newest = null
        hostState.currentSnackbarData?.takeIf { it.visuals.actionLabel != null }?.dismiss()
        scope.launch { take(offer) }
        return true
    }

    /** Runs [offer]'s action once: a second request, from a queued Undo button or from Ctrl+Z, does nothing. */
    private suspend fun take(offer: UndoOffer) {
        if (offer.taken) return
        offer.taken = true
        if (newest === offer) newest = null
        offer.onUndo()
    }
}

/** One undo on offer, and whether it has run already (by its Undo button or by Ctrl+Z, whichever came first). */
private class UndoOffer(val onUndo: suspend () -> Unit) {
    var taken: Boolean = false
}

/** Remembers an [UndoHost] bound to [hostState]. */
@Composable
fun rememberUndoHost(hostState: SnackbarHostState): UndoHost {
    val scope = rememberCoroutineScope()
    return remember(hostState, scope) { UndoHost(hostState, scope) }
}

/**
 * A banner that appears over content: the processing indicator, the resume card and the
 * "Add pages to last document?" prompt all use this shape (FR-CAP-010, FR-LIB-008).
 */
@Composable
fun OsBanner(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = modifier,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(OsTheme.shape.card))
                .background(OsTheme.colors.surfaceRaised),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) { content() }
        }
    }
}
