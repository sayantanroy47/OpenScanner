// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlinx.coroutines.delay

/**
 * Staggered entry: the piece rises into place, [index] items into a sequence.
 *
 * The board's signature entrance — the library's rows and the dock's slots arrive in order rather than all at
 * once, which is what makes a screen feel *assembled* rather than *switched on*.
 *
 * **Under reduce motion this returns the caller's modifier unchanged**, so the piece is at its resting
 * position and opacity on the first frame. It does not animate quickly to that state: a 40 ms rise is still a
 * rise, and `reduceMotionRestFramesEqualRestingScreens` fails on it.
 *
 * ## The vocabulary this belongs to
 *
 * The entry and feedback pieces of M1 task 1.2-04. Every piece in `motion/` reads `OsTheme.motion` and
 * **consults `animationsEnabled` before moving**; under reduce motion each renders its resting end state
 * directly. See `MotionTokens`'s KDoc for why that is a flag rather than "all durations are zero".
 *
 * The pieces are `Modifier` extensions where the effect is a property of a composable (a scale, an alpha) and
 * plain functions where it is a value the caller has to place (a rolling number). That split is not
 * stylistic: a `Modifier` composes with the caller's own chain and a value cannot.
 *
 * @param index the item's position in the sequence; the delay is `index * staggerMillis`, capped so a long
 *   list does not take a second to appear.
 */
@Composable
fun Modifier.riseIn(
    index: Int = 0,
    distance: Dp = 12.dp,
): Modifier {
    val motion = OsTheme.motion
    if (!motion.animationsEnabled) return this

    val delayMillis = riseInDelayMillis(index, motion.staggerMillis)
    val progress = remember { Animatable(0f) }

    LaunchedEffect(index) {
        if (delayMillis > 0) delay(delayMillis.toLong())
        progress.animateTo(targetValue = 1f, animationSpec = motion.settle)
    }

    return this.graphicsLayer {
        translationY = (1f - progress.value) * distance.toPx()
        alpha = progress.value
    }
}

/**
 * How long [riseIn] waits before an item at [index] starts, in milliseconds.
 *
 * Extracted and `internal` so it can be **tested without a composition**, and that is not tidiness: the
 * staggered entry is the one piece whose behaviour is a *number* rather than a rendered property, and the
 * alternative was asserting it through a screenshot — which cannot see a delay at all, because a screenshot
 * is a single instant. A pure function is the only form in which "the third item waits 90 ms and the ninth
 * waits the same as the sixth" is checkable.
 *
 * The cap matters as much as the step: without it a hundred-row list would stagger for four and a half
 * seconds, which reads as a hang rather than as an entrance.
 */
internal fun riseInDelayMillis(index: Int, staggerMillis: Int): Int =
    index.coerceIn(0, MAX_STAGGER_STEPS) * staggerMillis

/**
 * Press feedback: the piece shrinks slightly while held and springs back on release.
 *
 * Reads the caller's [InteractionSource] rather than owning one, because the component that owns the
 * indication is the one that knows when it is pressed — a second source would be a second, disagreeing answer.
 *
 * The scale target under reduce motion is **1**, so nothing moves; the pressed state is still reported to
 * accessibility, which is the part that matters and is not motion.
 */
@Composable
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
): Modifier {
    val motion = OsTheme.motion
    val pressed by interactionSource.collectIsPressedAsState()

    if (!motion.animationsEnabled) return this

    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = motion.press,
        label = "pressScale",
    )
    return this.scale(scale)
}

/**
 * Settle: a panel, sheet or the mode switcher arriving into place.
 *
 * A one-shot animation to `1f`, so a caller cannot accidentally leave it mid-flight — the value is the
 * progress towards rest and there is no "0" state a screen can be stuck in.
 *
 * Under reduce motion the piece is at rest immediately, and [onSettled] still runs: a callback that never
 * fires because motion is off is a bug, not a reduced experience.
 */
@Composable
fun Modifier.settle(
    visible: Boolean = true,
    fromScale: Float = 0.94f,
    fromAlpha: Float = 0f,
    onSettled: (() -> Unit)? = null,
): Modifier {
    val motion = OsTheme.motion
    val progress = remember { Animatable(if (motion.animationsEnabled) 0f else 1f) }

    LaunchedEffect(visible) {
        if (!motion.animationsEnabled) {
            progress.snapTo(if (visible) 1f else 0f)
        } else if (visible) {
            progress.animateTo(targetValue = 1f, animationSpec = motion.settle)
        } else {
            progress.snapTo(0f)
        }
        onSettled?.invoke()
    }

    // Under reduce motion there is no travel, but a hidden piece must still be hidden: this matches fadeIn.
    if (!motion.animationsEnabled) return if (visible) this else this.alpha(0f)

    return this.graphicsLayer {
        // Interpolated from the two ends rather than animated separately, so the scale and the fade can never
        // disagree about how far along the arrival is.
        val p = progress.value
        scaleX = fromScale + (1f - fromScale) * p
        scaleY = fromScale + (1f - fromScale) * p
        alpha = fromAlpha + (1f - fromAlpha) * p
    }
}

/** Alpha-only variant, for a piece that fades without moving (a scrim, a hint chip). */
@Composable
fun Modifier.fadeIn(visible: Boolean = true, from: Float = 0f): Modifier {
    val motion = OsTheme.motion
    if (!motion.animationsEnabled) return if (visible) this else this.alpha(0f)

    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = motion.settle,
        label = "fadeIn",
    )
    return this.alpha(alpha)
}

/**
 * The longest stagger the sequence applies, in items.
 *
 * Six is a judgement rather than a measurement, and it is written down because it is the kind of constant
 * that gets "fixed" to a larger number by someone who has not watched a long list appear: at 45 ms a step,
 * six items is 270 ms, which is a sequence; twelve would be over half a second, which is a wait.
 */
private const val MAX_STAGGER_STEPS = 6
