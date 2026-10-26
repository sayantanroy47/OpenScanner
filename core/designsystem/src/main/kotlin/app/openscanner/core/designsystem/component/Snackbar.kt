// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

/**
 * The undo-first snackbar host (FR-UX-005, Milestone R Y1).
 *
 * The app prefers an undo snackbar over a confirmation dialog: destructive actions apply immediately and offer a way
 * back. Only irreversible steps ("Empty Trash", "Delete forever") ask first, with a `ConfirmSheet`.
 *
 * An undo offer ([OsSnackbarVisuals.countdownMillis] set) stays for its whole window, 8 seconds, with a small ring
 * beside Undo that empties as the window runs out. The host closes it itself when the window ends, because the window
 * is longer than Material's "short" and shorter than its "long": the visuals ask for `Indefinite`, and the countdown
 * here is the one timer. Every other snackbar keeps Material's own timing.
 */
@Composable
fun OsSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    val container = OsTheme.colors.surfaceRaised
    val content = OsTheme.colors.ink
    val action = OsTheme.colors.accent

    // The one timer for an undo window. It starts when the offer reaches the screen, not when it was queued, so an
    // offer that waited behind another still gets its whole window.
    val current = hostState.currentSnackbarData
    val countdown = (current?.visuals as? OsSnackbarVisuals)?.countdownMillis
    LaunchedEffect(current) {
        if (current != null && countdown != null) {
            delay(countdown)
            current.dismiss()
        }
    }

    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        val window = (data.visuals as? OsSnackbarVisuals)?.countdownMillis
        val label = data.visuals.actionLabel
        if (window != null && label != null) {
            UndoSnackbar(
                data = data,
                actionLabel = label,
                windowMillis = window,
                container = container,
                content = content,
                action = action,
            )
        } else {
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
}

/** An undo offer: the message, the countdown ring and the Undo button, in the app's snackbar shape. */
@Composable
private fun UndoSnackbar(
    data: SnackbarData,
    actionLabel: String,
    windowMillis: Long,
    container: Color,
    content: Color,
    action: Color,
) {
    Snackbar(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                UndoCountdownRing(windowMillis = windowMillis, key = data)
                OsTextButton(text = actionLabel, onClick = { data.performAction() }, color = action)
            }
        },
        shape = RoundedCornerShape(OsTheme.shape.chip),
        containerColor = container,
        contentColor = content,
        actionContentColor = action,
        dismissActionContentColor = content,
    ) {
        Text(text = data.visuals.message)
    }
}

/**
 * The countdown beside Undo (Y1): a 24 dp ring in the accent that empties over [windowMillis], with the seconds left in
 * its middle, as the board draws it. Under reduce motion the ring stays full and only the number changes, so nothing
 * sweeps. It is decorative for TalkBack: the snackbar's message and its Undo button are what is read, and a number
 * announced every second would drown them.
 *
 * [key] restarts the countdown for a new offer, so two offers in a row each get their own window.
 */
@Composable
fun UndoCountdownRing(windowMillis: Long, key: Any?, modifier: Modifier = Modifier) {
    val animate = OsTheme.motion.animationsEnabled
    val accent = OsTheme.colors.accent
    val track = OsTheme.colors.inkFaint
    val ink = OsTheme.colors.ink
    val left = remember(key) { Animatable(1f) }
    var millisLeft by remember(key) { mutableLongStateOf(windowMillis) }
    LaunchedEffect(key, animate) {
        if (animate) {
            left.animateTo(0f, tween(durationMillis = windowMillis.toInt(), easing = LinearEasing))
        } else {
            // A full ring, and the number steps down once a second: text changing, not motion.
            left.snapTo(1f)
            while (millisLeft > 0) {
                val step = minOf(TICK_MILLIS, millisLeft)
                delay(step)
                millisLeft -= step
            }
        }
    }
    // Animated, the number follows the ring itself, so the two can never disagree.
    val shownMillis = if (animate) (left.value * windowMillis).toLong() else millisLeft
    val seconds = ceil(shownMillis / MILLIS_PER_SECOND).toInt().coerceAtLeast(0)
    Box(
        modifier = modifier
            .size(RING_SIZE)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = RING_STROKE.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = track,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke),
            )
            drawArc(
                color = accent,
                startAngle = -90f,
                sweepAngle = 360f * left.value,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            text = seconds.toString(),
            color = ink,
            style = MaterialTheme.typography.labelSmall.tabular(),
        )
    }
}

private val RING_SIZE = 24.dp
private val RING_STROKE = 2.5.dp
private const val TICK_MILLIS = 1_000L
private const val MILLIS_PER_SECOND = 1000.0

/**
 * Snackbar visuals with the app's own flags (colour comes from the theme, not from the caller).
 *
 * [countdownMillis] makes it an undo offer: the host keeps it for that long, draws the ring, then closes it. Null is an
 * ordinary snackbar with Material's [duration].
 */
@Immutable
data class OsSnackbarVisuals(
    override val message: String,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Short,
    val countdownMillis: Long? = null,
) : SnackbarVisuals

/**
 * The undo-first host: `showUndo("Page deleted", "Undo") { restore() }` offers Undo for 8 seconds with the ring.
 *
 * @param timeoutFor stretches a window for the person's accessibility timeout (the system's "time to take action"), so
 *   someone who needs longer gets it. [rememberUndoHost] passes the platform's answer; the default keeps a window as is.
 */
class UndoHost(
    private val hostState: SnackbarHostState,
    private val scope: CoroutineScope,
    private val timeoutFor: (Long) -> Long = { it },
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

    /**
     * How long an undo window lasts on this device: [base], stretched for the accessibility timeout, never shortened, and
     * at most [MAX_WINDOW_MILLIS]. The platform answers "forever" for a screen reader on older Android; a held delete still
     * has to happen, so the window ends after two minutes.
     */
    fun windowMillis(base: Long = UNDO_WINDOW_MILLIS): Long = timeoutFor(base).coerceIn(base, maxOf(base, MAX_WINDOW_MILLIS))

    /** Shows [message] with an Undo action for 8 seconds and runs [onUndo] only when the user taps it or presses Ctrl+Z. */
    fun showUndo(message: String, undoLabel: String, onUndo: suspend () -> Unit) {
        offerUndo(message = message, undoLabel = undoLabel, onUndo = onUndo)
    }

    /**
     * Offers Undo for [windowMillis] (8 seconds by default, stretched by [windowMillis]'s rule), with the countdown ring.
     *
     * Exactly one of two things happens, once: [onUndo] runs (the button or Ctrl+Z), or [onClosed] runs (the window ran
     * out, the person swiped it away, or the screen that offered it went away first). [onClosed] is what a held delete
     * commits on. It is not a suspend function on purpose: it may run while this host's scope is being cancelled, so a
     * caller with work to do there hands it to a scope that outlives the screen (`PendingDeletes.commitLater`).
     */
    fun offerUndo(
        message: String,
        undoLabel: String,
        windowMillis: Long = UNDO_WINDOW_MILLIS,
        onClosed: (() -> Unit)? = null,
        onUndo: suspend () -> Unit,
    ) {
        val offer = UndoOffer(onUndo)
        newest = offer
        val window = windowMillis(windowMillis)
        val job = scope.launch {
            try {
                val result = hostState.showSnackbar(
                    OsSnackbarVisuals(
                        message = message,
                        actionLabel = undoLabel,
                        duration = SnackbarDuration.Indefinite,
                        countdownMillis = window,
                    ),
                )
                if (result == SnackbarResult.ActionPerformed && claim(offer)) {
                    offer.onUndo()
                } else if (newest === offer) {
                    newest = null
                }
            } catch (cancelled: CancellationException) {
                if (newest === offer) newest = null
                throw cancelled
            }
        }
        // On completion rather than in a `finally`: a scope cancelled before the offer even started never runs the body,
        // and that offer has closed too.
        job.invokeOnCompletion {
            if (newest === offer) newest = null
            if (!offer.taken && !offer.closed) {
                offer.closed = true
                onClosed?.invoke()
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
        // Claimed before the snackbar is dismissed, so the dismissal is never read as "closed without an undo".
        if (!claim(offer)) return false
        hostState.currentSnackbarData?.takeIf { it.visuals.actionLabel != null }?.dismiss()
        scope.launch { offer.onUndo() }
        return true
    }

    /** Claims [offer]'s undo once: a second request, from a queued Undo button or from Ctrl+Z, gets false. */
    private fun claim(offer: UndoOffer): Boolean {
        if (offer.taken || offer.closed) return false
        offer.taken = true
        if (newest === offer) newest = null
        return true
    }

    companion object {
        /** The undo window (Milestone R D4): 8 seconds, every undoable action alike. */
        const val UNDO_WINDOW_MILLIS: Long = 8_000L

        /** The longest an accessibility timeout can stretch a window to. */
        const val MAX_WINDOW_MILLIS: Long = 120_000L
    }
}

/** One undo on offer, and whether it has run already (by its Undo button or by Ctrl+Z) or closed without one. */
private class UndoOffer(val onUndo: suspend () -> Unit) {
    var taken: Boolean = false
    var closed: Boolean = false
}

/** Remembers an [UndoHost] bound to [hostState], with windows stretched for the person's accessibility timeout. */
@Composable
fun rememberUndoHost(hostState: SnackbarHostState): UndoHost {
    val scope = rememberCoroutineScope()
    val accessibility = LocalAccessibilityManager.current
    return remember(hostState, scope, accessibility) {
        UndoHost(hostState, scope) { millis ->
            accessibility?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = millis,
                containsIcons = true,
                containsText = true,
                containsControls = true,
            ) ?: millis
        }
    }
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
