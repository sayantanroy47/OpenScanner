// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The phases a detection edge passes through (FR-CAP-002, `detectionLight`).
 *
 * Modelled as a type rather than as a float because the two phases are genuinely different states, and
 * `detectionLight` draws them differently: [SEARCHING] is moving dashes; [LOCKED] is a solid edge. A caller
 * that passed a `Float` would have to know which side of 1.0 meant "locked".
 *
 * ## The vocabulary this belongs to
 *
 * The camera pieces of M1 task 1.2-04. They are the app's only *live* feedback — the user is holding a phone
 * at a page and the screen has to say what it is doing without being read — which is also why 1.4-14 pairs
 * each one with a TalkBack announcement or a haptic: a purely visual live state excludes the users who most
 * need it.
 *
 * **Under reduce motion each renders its resting end state**, and for most of these that state is *finished*
 * rather than *absent*: a locked edge, a page already in the tray. See `MotionTokens`'s KDoc.
 */
enum class DetectionPhase {
    /** No edge found yet: the light is searching, and the user should keep moving the phone. */
    SEARCHING,

    /** A quad is locked: the light is solid, and auto-capture may fire. */
    LOCKED,

    /** Nothing detected and nothing to say — the light is not drawn at all. */
    IDLE,
}

/**
 * The edge-search light: dashes that travel while the detector is looking, then a solid edge when it locks.
 *
 * **Under reduce motion, [DetectionPhase.SEARCHING] keeps its dashes but they do not travel.** The moving dashes are the
 * purest example of decoration in this app: the dashes at rest still say "searching", the solid edge says "locked", and the
 * guidance text (FR-CAP-003) tells the user to keep moving. The dash cycle is only animated while motion is on.
 *
 * @param phase what the detector currently reports.
 * @param path the edge to emphasise, as a list of points in the overlay's own coordinates. Empty draws
 *   nothing, which is what [DetectionPhase.IDLE] should pass.
 */
@Composable
fun Modifier.detectionLight(
    phase: DetectionPhase,
    path: List<Offset>,
): Modifier {
    val motion = OsTheme.motion
    val accent = OsTheme.colors.accentFill
    if (phase == DetectionPhase.IDLE || path.isEmpty()) return this

    // The dash cycle is animated in pixels, because the dash path effect takes pixels. One full period in pixels is what
    // makes the restart seamless, so the target is converted from the same dp values the pattern is drawn with.
    val periodPx = with(LocalDensity.current) { DASH_PERIOD.dp.toPx() }
    // The dashes only move while searching, and only when motion is allowed.
    // A state, read in the draw below: the dashes travel by redrawing the edge, not by recomposing the screen every frame.
    val dashOffset: State<Float>? = if (phase == DetectionPhase.SEARCHING && motion.animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "detectionLight")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = periodPx,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = DASH_CYCLE_MILLIS, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "detectionDashOffset",
        )
    } else {
        // Locked, or motion is off: dashes at rest. A locked edge is solid, which is drawn below.
        null
    }

    return this.drawWithContent {
        drawContent()
        // Strokes and dashes are dp, so the light is the same thickness on every screen. They were pixels, which made the
        // edge a hairline on a 3x phone.
        val width = (if (phase == DetectionPhase.LOCKED) LOCKED_STROKE else SEARCHING_STROKE).dp.toPx()
        val effect = if (phase == DetectionPhase.SEARCHING) {
            PathEffect.dashPathEffect(floatArrayOf(DASH_LENGTH.dp.toPx(), DASH_GAP.dp.toPx()), dashOffset?.value ?: 0f)
        } else {
            null
        }
        for (index in 0 until path.size - 1) {
            drawLine(
                color = accent,
                start = path[index],
                end = path[index + 1],
                strokeWidth = width,
                pathEffect = effect,
            )
        }
    }
}

/**
 * The white capture flash.
 *
 * **This one is a shutter cue and not decoration, so reduce motion does not remove it.** PRD §12 and 1.4-12
 * treat the flash and the shutter sound as the same kind of thing: confirmation that a photograph was taken.
 * Removing it would leave a user unsure whether the capture happened, which is a worse outcome than a brief
 * white frame. What reduce motion changes is its *duration* — it is held for a single frame rather than faded
 * over 120 ms — because a fade is motion and an instant change is not.
 *
 * The caller owns [visible]; this draws nothing when it is false, which is the resting state.
 */
@Composable
fun CaptureFlash(visible: Boolean, modifier: Modifier = Modifier) {
    val motion = OsTheme.motion
    val alpha = if (!motion.animationsEnabled) {
        // One frame at full, then gone: no fade, because a fade is the animated part.
        if (visible) 1f else 0f
    } else {
        val animated by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(durationMillis = FLASH_MILLIS),
            label = "captureFlash",
        )
        animated
    }

    if (alpha <= 0f) return
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithContent {
                drawContent()
                drawRect(color = Color.White.copy(alpha = alpha * FLASH_MAX_ALPHA))
            },
    )
}

/**
 * The page flying into the tray after an auto-capture (FR-CAP-003).
 *
 * Returns the fraction of the flight, `0f` at the tray and `1f` at the start, so a caller can interpolate a
 * thumbnail's position and scale between the viewfinder and the tray cell. It is a *value* rather than a
 * `Modifier` because the start and end are the caller's layout, not this module's.
 *
 * **Under reduce motion it returns `0f` immediately** — the page is already in the tray. That is the resting
 * end state, and it is also the state that matters: the user needs to know the page was kept, and the tray
 * thumbnail appearing is that answer without a flight.
 *
 * It is written as an [Animatable] read in a `LaunchedEffect` rather than as a `Modifier` so a caller can use
 * it for a position, a scale and an alpha in one pass without three animations disagreeing.
 */
@Composable
fun rememberFlyToTrayProgress(key: Any?): Float {
    val motion = OsTheme.motion
    val progress = remember { Animatable(if (motion.animationsEnabled) 1f else 0f) }

    LaunchedEffect(key) {
        if (!motion.animationsEnabled) {
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        progress.snapTo(1f)
        progress.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = FLY_MILLIS, easing = FLY_EASING),
        )
    }
    return progress.value
}

/**
 * The dash geometry the search light travels along.
 *
 * `DASH_PERIOD` has to equal the sum of the two lengths or the cycle jumps when it restarts — the sort of
 * detail that shows up as an occasional stutter rather than as a wrong-looking dash.
 */
private const val DASH_LENGTH = 14f
private const val DASH_GAP = 10f
private const val DASH_PERIOD = DASH_LENGTH + DASH_GAP
private const val DASH_CYCLE_MILLIS = 700

/** Searching is thin and broken; locked is thick and solid, so the two are distinguishable at arm's length. */
private const val SEARCHING_STROKE = 2.5f
private const val LOCKED_STROKE = 3.5f

/** A single frame's worth at 60 Hz. */
private const val FLASH_MILLIS = 120
private const val FLASH_MAX_ALPHA = 0.85f

/** Long enough to follow with the eye, short enough that the tray feels immediate. */
private const val FLY_MILLIS = 320

/** Decelerating, matching a page landing rather than being thrown. */
private val FLY_EASING = androidx.compose.animation.core.FastOutSlowInEasing
