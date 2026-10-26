// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat

/**
 * Whether haptics play, from the person's own switch in Settings (FR-UX-002). On by default, so a screen rendered outside the app
 * (a preview, a test) plays them as it always did; the app's root provides the setting.
 */
val LocalHapticsEnabled = compositionLocalOf { true }

/**
 * Plays the haptic spec (FR-UX-002, M1 1.4-12).
 *
 * Screens ask for a [HapticCue] by meaning and never for a vibration by name, so the whole app changes its feel in
 * one place. It goes through `ViewCompat.performHapticFeedback`, which uses the crisp semantic effects (confirm,
 * reject, gesture end) where the platform has them and the nearest older effect where it does not, and which
 * honours the user's system touch-feedback setting: a person who has turned haptics off in Android gets none here.
 */
class OsHaptics(private val view: View, private val enabled: Boolean = true) {
    fun perform(cue: HapticCue) {
        // The person switched haptics off in the app: nothing plays, whatever the system's own touch feedback says.
        if (!enabled) return
        ViewCompat.performHapticFeedback(view, constantFor(cue))
    }

    companion object {
        /** The compat constant for [cue]. Success and failure are different effects, and the capture is a confirm. */
        internal fun constantFor(cue: HapticCue): Int = when (cue) {
            HapticCue.CAPTURE -> HapticFeedbackConstantsCompat.CONFIRM
            HapticCue.SNAP -> HapticFeedbackConstantsCompat.CLOCK_TICK
            HapticCue.DROP -> HapticFeedbackConstantsCompat.GESTURE_END
            HapticCue.SUCCESS -> HapticFeedbackConstantsCompat.CONFIRM
            HapticCue.ERROR -> HapticFeedbackConstantsCompat.REJECT
        }
    }
}

/** The haptics for the view this composition is in. */
@Composable
fun rememberOsHaptics(): OsHaptics {
    val view = LocalView.current
    val enabled = LocalHapticsEnabled.current
    return remember(view, enabled) { OsHaptics(view, enabled) }
}
