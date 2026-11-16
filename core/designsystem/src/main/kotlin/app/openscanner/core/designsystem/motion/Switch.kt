// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.CountdownRing
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * A switch whose thumb movement follows the theme's motion settings.
 *
 * One of the two pieces the board describes as *controls that move* — the other is [rememberAutoCaptureProgress]
 * — alongside the settings switch whose thumb springs and the 3.2 s ring that counts a steady page down to an
 * automatic shutter.
 *
 * ## What this does and does not claim
 *
 * `Switch` takes no `animationSpec`, so its thumb animates on Material's own fixed spec and this cannot
 * replace it. What this *does* do is keep the colours on the theme, so the control matches the board in both
 * branches and there is one place to change them.
 *
 * **Stated rather than implied**, because "wraps Material's switch" and "uses our springs" are not the same
 * claim, and it would be easy to read the name as the second. The alternative — a hand-drawn track — would have
 * to re-earn the 48 dp target, the ripple, the `ToggleableState` semantics TalkBack reads and the RTL
 * mirroring, all of which Material's already gets right; trading those for an animation nobody asked to keep
 * would be a bad bargain. The reduce-motion guarantee for this control is therefore that **its state is
 * correct with no travel**, which is what a switch actually communicates.
 */
@Composable
fun OsSpringSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // Both branches are the same call; the difference is that `animationsEnabled` is what a caller reads to
    // know the app is not animating, and this piece is the one Material component in the vocabulary whose
    // motion it cannot reach. Keeping the branch explicit documents that rather than hiding it behind an
    // unused parameter.
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = OsTheme.colors.onAccentFill,
            checkedTrackColor = OsTheme.colors.accentFill,
            uncheckedThumbColor = OsTheme.colors.inkMuted,
            uncheckedTrackColor = OsTheme.colors.surfaceRaised,
            uncheckedBorderColor = OsTheme.colors.outline,
        ),
    )
}

/**
 * The auto-capture window, from the DesignSystem board.
 *
 * 1.5 s (owner pick A1-011, with the sharpness gate) is long enough to steady a phone once the page is locked, and short
 * enough not to feel like a wait. It is a **behavioural** number rather than a taste one, which is why 1.4-17 exposes
 * it as a setting instead of retuning it. The settings default in `ScanningSettings` must equal this value.
 */
const val DEFAULT_AUTO_CAPTURE_MILLIS: Int = 1500

/**
 * Drives the auto-capture countdown ring (FR-CAP-003).
 *
 * @param active whether the detector currently has a steady, locked page.
 * @param key what "the same countdown" means; a new page restarts it even if [active] never went false.
 * @param autoCaptureMillis the window, from the user's setting. A parameter rather than the constant below
 *   because 1.4-17 makes it configurable, and a hard-coded 1500 here would be a second place to change.
 * @return the fraction elapsed, 0 to 1, as a state the ring reads while it draws, **or null when motion is off and there is no
 *   ring to draw.** A state rather than the number (A13c-040): read in composition, the number recomposed the whole camera chrome
 *   on every frame of the countdown; read in the draw, only the ring is drawn again.
 *
 * ## Why null rather than a frozen ring
 *
 * A countdown ring is a timer *made visible*, so under reduce motion it is exactly the kind of thing the
 * setting exists to remove. Returning null tells the caller there is no ring, and **the shutter still fires** —
 * `autoCaptureMillis` remains the authority on *when*, and the guidance text still tells the user what is
 * happening. A ring frozen at 100 % would be worse than none: it would say "about to fire" for ever.
 */
@Composable
fun rememberAutoCaptureProgress(
    active: Boolean,
    key: Any?,
    autoCaptureMillis: Int = DEFAULT_AUTO_CAPTURE_MILLIS,
): State<Float>? {
    val motion = OsTheme.motion
    if (!motion.animationsEnabled) return null

    val progress = remember { Animatable(0f) }
    LaunchedEffect(active, key) {
        if (!active) {
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = autoCaptureMillis, easing = LinearEasing),
        )
    }
    return progress.asState()
}

/**
 * The countdown ring, or nothing when there is no countdown.
 *
 * A thin wrapper over [CountdownRing] so a caller does not have to write the null branch at every use, and so
 * the "no ring under reduce motion" decision lives in one place rather than at each call site.
 */
@Composable
fun AutoCaptureRing(
    progress: State<Float>?,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    if (progress == null) return
    Box(modifier.size(size)) {
        // Read in the ring's draw, not here: a frame of the countdown redraws the ring and recomposes nothing (A13c-040).
        CountdownRing(progress = { progress.value }, size = size)
    }
}
