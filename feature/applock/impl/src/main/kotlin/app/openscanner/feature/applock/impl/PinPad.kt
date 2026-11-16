// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.secrets.PinPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** What a PIN screen says under the dots. The text is chosen where it is shown, so it can be localised and counted. */
sealed interface PinMessage {
    /** A wrong PIN. [freeAttemptsLeft] tries remain before the first wait. */
    data class WrongPin(val freeAttemptsLeft: Int) : PinMessage

    /** A wait is running. [seconds] is what is left, rounded up. */
    data class Waiting(val seconds: Int) : PinMessage

    /** The stored PIN cannot be read on this phone. */
    data object Unavailable : PinMessage

    /** The second entry of a new PIN did not match the first. */
    data object Mismatch : PinMessage

    /** Reset lock was asked for and did not work (the PIN could be read, or the change could not be saved). */
    data object ResetFailed : PinMessage

    /** A PIN change was checked, but the check ran out before the new PIN was saved: the old PIN is asked for again. */
    data object CheckExpired : PinMessage
}

/**
 * Counts a wrong-PIN wait down on the monotonic clock, reporting the message as it goes.
 *
 * The wait is stored as a deadline, not as a count, so leaving the screen and coming back shows the right time, and a
 * restart does not reset it.
 */
internal class WaitCountdown(
    private val scope: CoroutineScope,
    private val clock: LockClock,
    private val report: (PinMessage?) -> Unit,
) {
    private var job: Job? = null

    /**
     * Shows the wait until [untilElapsedMillis] on the monotonic clock, then clears the message. The wait is enforced on
     * that clock, so the countdown reads the same one: a wall-clock change does not move the number the person sees.
     * Replaces any countdown already running.
     */
    fun start(untilElapsedMillis: Long) {
        job?.cancel()
        job = scope.launch {
            while (true) {
                val leftMillis = untilElapsedMillis - clock.elapsedMillis()
                if (leftMillis <= 0) {
                    report(null)
                    return@launch
                }
                report(PinMessage.Waiting(seconds = ceil(leftMillis / 1000.0).toInt()))
                delay(minOf(leftMillis, TICK_MILLIS))
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val TICK_MILLIS = 1_000L
    }
}

/** The dots that count the digits entered; the digits themselves are never shown. */
@Composable
internal fun PinDots(entered: Int, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.os_feature_applock_impl_pin_entered, entered, entered)
    Row(
        modifier.semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(PinPolicy.MAX_LENGTH) { index ->
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(if (index < entered) OsTheme.colors.ink else OsTheme.colors.outline),
            )
        }
    }
}

/**
 * The digit keys and the delete key, in the phone's own order.
 *
 * Each key is 72 dp, well above the 48 dp target floor, and reads its digit to TalkBack as "Digit 4" rather than as a bare
 * numeral.
 *
 * [below] is the button that takes the PIN (Next, Save, Confirm). It is part of what is brought into view with the pad: under the
 * pad as a separate row it sat below the navigation bar, and was found only by scrolling (DT6-A7).
 */
@Composable
internal fun PinPad(
    onDigit: (Char) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    below: (@Composable () -> Unit)? = null,
) {
    // The pad is brought into view when it appears. A PIN panel can open at the foot of a long page (App Lock sits last on Privacy and
    // security), where the pad's last row was under the navigation bar until the page was scrolled by hand (DT5-B7-02).
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) {
        // Two frames: the pad has been laid out, so the scroll knows where it is.
        withFrameNanos { }
        withFrameNanos { }
        requester.bringIntoView()
    }
    Column(
        modifier.bringIntoViewRequester(requester),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        listOf(listOf('1', '2', '3'), listOf('4', '5', '6'), listOf('7', '8', '9')).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                row.forEach { digit ->
                    PinKey(
                        label = digit.toString(),
                        description = stringResource(R.string.os_feature_applock_impl_cd_digit, digit.toString()),
                        enabled = enabled,
                        onClick = { onDigit(digit) },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(72.dp))
            PinKey(
                label = "0",
                description = stringResource(R.string.os_feature_applock_impl_cd_digit, "0"),
                enabled = enabled,
                onClick = { onDigit('0') },
            )
            PinKey(
                label = stringResource(R.string.os_feature_applock_impl_key_delete),
                description = stringResource(R.string.os_feature_applock_impl_key_delete_cd),
                enabled = enabled,
                onClick = onDelete,
                textStyleLabel = true,
            )
        }
        below?.invoke()
    }
}

@Composable
private fun PinKey(
    label: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    textStyleLabel: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(OsTheme.colors.field)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (enabled) OsTheme.colors.ink else OsTheme.colors.inkFaint,
            style = if (textStyleLabel) MaterialTheme.typography.labelLarge else MaterialTheme.typography.headlineSmall,
        )
    }
}

/** The line under the dots: a wrong PIN, a wait, or a problem. Empty when there is nothing to say. */
@Composable
internal fun PinMessageText(message: PinMessage?, modifier: Modifier = Modifier) {
    if (message == null) return
    val text = when (message) {
        is PinMessage.WrongPin -> if (message.freeAttemptsLeft > 0) {
            pluralStringResource(
                R.plurals.os_feature_applock_impl_pin_wrong_free,
                message.freeAttemptsLeft,
                message.freeAttemptsLeft,
            )
        } else {
            stringResource(R.string.os_feature_applock_impl_pin_wrong)
        }

        is PinMessage.Waiting -> pluralStringResource(
            R.plurals.os_feature_applock_impl_pin_waiting,
            message.seconds,
            message.seconds,
        )

        PinMessage.Unavailable -> stringResource(R.string.os_feature_applock_impl_pin_unavailable)

        PinMessage.Mismatch -> stringResource(R.string.os_feature_applock_impl_pin_mismatch)

        PinMessage.ResetFailed -> stringResource(R.string.os_feature_applock_impl_reset_failed)

        PinMessage.CheckExpired -> stringResource(R.string.os_feature_applock_impl_check_expired)
    }
    val announce = message !is PinMessage.Waiting
    Text(
        text = text,
        color = OsTheme.colors.warning,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
        modifier = modifier.semantics {
            if (announce) liveRegion = LiveRegionMode.Polite
        },
    )
}
