// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.openscanner.core.designsystem.R
import kotlinx.coroutines.delay

/**
 * When a loading skeleton may show (the states kit, P1): **not before [showAfterMillis]**, so a fast load never
 * flashes a skeleton for one frame, and **for at least [holdMillis] once shown**, so a load that ends just after the
 * skeleton appeared does not blink it away again.
 *
 * Pure and clock-free: the caller passes the time, so the timing is tested on the JVM with plain numbers.
 * [rememberDelayedLoading] drives it from the frame clock.
 *
 * Each [update] says whether the skeleton shows now and, when the answer can change without a new input, how long
 * to wait before asking again.
 */
class DelayedLoadingGate(
    val showAfterMillis: Long = SHOW_AFTER_MILLIS,
    val holdMillis: Long = HOLD_MILLIS,
) {
    private var loadingSince: Long? = null
    private var shownAt: Long? = null

    /** The answer at [nowMillis] (any monotonic clock) for the current [loading] flag. */
    fun update(loading: Boolean, nowMillis: Long): LoadingFrame {
        if (loading) {
            val since = loadingSince ?: nowMillis.also { loadingSince = it }
            if (shownAt != null) return LoadingFrame(showSkeleton = true, recheckInMillis = null)
            val waited = nowMillis - since
            return if (waited >= showAfterMillis) {
                shownAt = nowMillis
                LoadingFrame(showSkeleton = true, recheckInMillis = null)
            } else {
                LoadingFrame(showSkeleton = false, recheckInMillis = showAfterMillis - waited)
            }
        }
        loadingSince = null
        val shown = shownAt ?: return LoadingFrame(showSkeleton = false, recheckInMillis = null)
        val held = nowMillis - shown
        return if (held >= holdMillis) {
            shownAt = null
            LoadingFrame(showSkeleton = false, recheckInMillis = null)
        } else {
            LoadingFrame(showSkeleton = true, recheckInMillis = holdMillis - held)
        }
    }

    companion object {
        /** The board's rule: a skeleton waits 300 ms before it shows. */
        const val SHOW_AFTER_MILLIS: Long = 300

        /** And stays at least 400 ms once it has. */
        const val HOLD_MILLIS: Long = 400
    }
}

/**
 * One answer from [DelayedLoadingGate.update].
 *
 * @property showSkeleton draw the skeleton now.
 * @property recheckInMillis ask again after this long even if nothing changes; null when only a change of the
 *   loading flag can change the answer.
 */
data class LoadingFrame(val showSkeleton: Boolean, val recheckInMillis: Long?)

/**
 * True while a skeleton should show for [loading], under [DelayedLoadingGate]'s timing (show after 300 ms, hold for
 * 400 ms). Use it with the rule "loading never shows the empty state":
 *
 * ```
 * val skeleton = rememberDelayedLoading(state.loading)
 * when {
 *     skeleton -> LibrarySkeleton()
 *     state.loading -> Unit            // the first 300 ms: the real chrome, and nothing where the list goes
 *     state.items.isEmpty() -> EmptyState()
 *     else -> List(state.items)
 * }
 * ```
 *
 * [OsLoadingGate] is that `when` as a component.
 */
@Composable
fun rememberDelayedLoading(
    loading: Boolean,
    showAfterMillis: Long = DelayedLoadingGate.SHOW_AFTER_MILLIS,
    holdMillis: Long = DelayedLoadingGate.HOLD_MILLIS,
): Boolean {
    val gate = remember(showAfterMillis, holdMillis) { DelayedLoadingGate(showAfterMillis, holdMillis) }
    var show by remember(gate) { mutableStateOf(false) }
    LaunchedEffect(gate, loading) {
        while (true) {
            val frame = gate.update(loading, SystemClock.uptimeMillis())
            show = frame.showSkeleton
            val wait = frame.recheckInMillis ?: break
            delay(wait)
        }
    }
    return show
}

/**
 * The states kit's loading rule as one component: [skeleton] while the load is slow enough to show one, **nothing**
 * during the first 300 ms (never the empty state, and never a flash), then [content].
 *
 * The skeleton is announced: it sits in a polite live region labelled [loadingLabel] ("Loading your library"), so
 * TalkBack says it once when it appears. The content should announce what arrived (its count) the same way; a list
 * screen usually already does, through its heading.
 *
 * The skeleton's own shapes carry no semantics, so the label is the only thing a screen reader finds while loading.
 */
@Composable
fun OsLoadingGate(
    loading: Boolean,
    skeleton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    loadingLabel: String = stringResource(R.string.os_core_designsystem_state_loading),
    content: @Composable () -> Unit,
) {
    val showSkeleton = rememberDelayedLoading(loading)
    Box(modifier) {
        when {
            showSkeleton -> Box(
                Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = loadingLabel
                },
            ) { skeleton() }

            loading -> Unit

            else -> content()
        }
    }
}
