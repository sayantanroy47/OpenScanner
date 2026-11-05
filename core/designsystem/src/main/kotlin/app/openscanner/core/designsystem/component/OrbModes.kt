// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.theme.HapticCue
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.rememberOsHaptics
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** One capture mode on the orb's fan: what it opens and how it is drawn. */
data class OrbMode(val id: String, val label: String, val icon: ImageVector)

/**
 * Press and hold the orb, and the capture modes fan out above it as glass beads (idea board 10). Slide onto one and
 * let go to open the camera in that mode; let go anywhere else to close the fan. A plain tap is left to the orb's own
 * click, so the default scan stays one tap.
 *
 * Reports the drag as an offset from where the finger went down, which is the orb's centre for a finger on the orb.
 */
fun Modifier.orbHold(
    enabled: Boolean,
    onHold: () -> Unit,
    onDrag: (Offset) -> Unit,
    onRelease: () -> Unit,
): Modifier = if (!enabled) {
    this
} else {
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Wait out the long-press timeout; a lift or a slide before it is the orb's ordinary tap.
            val heldStill = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                    if (!change.pressed) return@withTimeoutOrNull false
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        return@withTimeoutOrNull false
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                false
            }
            if (heldStill != null) return@awaitEachGesture
            onHold()
            // From here the gesture is ours: consuming it is what stops the orb's click from firing on release.
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                change.consume()
                if (!change.pressed) break
                onDrag(change.position - down.position)
            }
            onRelease()
        }
    }
}

/**
 * The fan itself: [modes] on an arc above the orb, [progress] 0 (closed, inside the orb) to 1 (open). [hovered] is the
 * bead under the finger, lit with its saffron detail. Place it centred on the orb; it draws outside its own bounds.
 */
@Composable
fun OrbModeFan(
    modes: List<OrbMode>,
    progress: Float,
    hovered: Int,
    glassState: GlassState,
    modifier: Modifier = Modifier,
) {
    if (progress <= 0.001f) return
    val density = LocalDensity.current
    Box(modifier.size(0.dp), contentAlignment = Alignment.Center) {
        modes.forEachIndexed { index, mode ->
            val at = beadOffset(index, modes.size)
            // Each bead leaves a beat after the one before, so the fan opens rather than appears.
            val own = ((progress - index * BEAD_STAGGER) / (1f - (modes.size - 1) * BEAD_STAGGER)).coerceIn(0f, 1f)
            val lit = index == hovered
            Box(
                Modifier
                    .offset {
                        with(density) {
                            IntOffset((at.x.dp.toPx() * own).roundToInt(), (at.y.dp.toPx() * own).roundToInt())
                        }
                    }
                    .requiredSize(BEAD.dp)
                    .graphicsLayer {
                        val s = lerp(0.35f, if (lit) 1.12f else 1f, own)
                        scaleX = s
                        scaleY = s
                        alpha = own
                    },
                contentAlignment = Alignment.Center,
            ) {
                GlassSurface(
                    state = glassState,
                    modifier = Modifier
                        .size(BEAD.dp)
                        .then(
                            if (lit) {
                                Modifier
                                    .shadow(
                                        16.dp,
                                        CircleShape,
                                        ambientColor = OsTheme.colors.accent,
                                        spotColor = OsTheme.colors.accent,
                                    )
                                    .border(2.dp, OsTheme.colors.accent, CircleShape)
                            } else {
                                Modifier
                            },
                        ),
                    shape = CircleShape,
                ) {
                    Box(Modifier.size(BEAD.dp), contentAlignment = Alignment.Center) {
                        OsIcon(
                            icon = mode.icon,
                            contentDescription = null,
                            tint = if (lit) OsTheme.colors.accent else OsTheme.colors.ink,
                            active = lit,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Text(
                    text = mode.label,
                    color = if (lit) OsTheme.colors.ink else OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .wrapContentSize(unbounded = true)
                        .offset(y = (BEAD / 2 + 12).dp)
                        .clip(CircleShape)
                        .background(OsTheme.colors.paper.copy(alpha = 0.72f))
                        .graphicsLayer { alpha = own },
                )
            }
        }
    }
}

/** Where bead [index] of [count] sits, in dp from the orb's centre: an arc from lower left over the top to lower right. */
fun beadOffset(index: Int, count: Int): Offset {
    val first = ARC_START
    val last = ARC_END
    val angle = if (count <= 1) 90f else first + (last - first) * index / (count - 1)
    val radians = angle * PI.toFloat() / 180f
    return Offset(cos(radians) * ARC_RADIUS, -sin(radians) * ARC_RADIUS)
}

/** The bead under a finger [drag] dp from the orb's centre, or -1 for none. */
fun beadAt(drag: Offset, count: Int): Int {
    var best = -1
    var bestDistance = HIT_RADIUS
    for (index in 0 until count) {
        val at = beadOffset(index, count)
        val distance = hypot(drag.x - at.x, drag.y - at.y)
        if (distance < bestDistance) {
            best = index
            bestDistance = distance
        }
    }
    return best
}

/**
 * The state a host keeps for the fan: whether it is open, which bead is lit, and the opening progress. Haptics tick as
 * the finger crosses onto a bead.
 */
class OrbFanState internal constructor(internal val progress: Animatable<Float, *>) {
    var open by androidx.compose.runtime.mutableStateOf(false)
        internal set
    var hovered by mutableIntStateOf(-1)
        internal set

    val openFraction: Float get() = progress.value
}

@Composable
fun rememberOrbFanState(): OrbFanState {
    val state = remember { OrbFanState(Animatable(0f)) }
    val motion = OsTheme.motion
    LaunchedEffect(state.open) {
        if (!motion.animationsEnabled) {
            state.progress.snapTo(if (state.open) 1f else 0f)
        } else if (state.open) {
            state.progress.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 380f))
        } else {
            state.progress.animateTo(0f, tween(motion.orbCloseMillis))
        }
    }
    return state
}

/**
 * Wires [orbHold] to an [OrbFanState]: holding opens the fan, sliding lights the bead under the finger, letting go
 * opens that mode through [onPick] or closes the fan.
 */
@Composable
fun Modifier.orbFan(state: OrbFanState, modes: List<OrbMode>, onPick: (OrbMode) -> Unit): Modifier {
    val haptics = rememberOsHaptics()
    val density = LocalDensity.current
    val pick by rememberUpdatedState(onPick)
    val currentModes by rememberUpdatedState(modes)
    return orbHold(
        enabled = modes.isNotEmpty(),
        onHold = {
            haptics.perform(HapticCue.SNAP)
            state.hovered = -1
            state.open = true
        },
        onDrag = { drag ->
            val dp = with(density) { Offset(drag.x.toDp().value, drag.y.toDp().value) }
            val now = beadAt(dp, currentModes.size)
            if (now != state.hovered) {
                if (now >= 0) haptics.perform(HapticCue.SNAP)
                state.hovered = now
            }
        },
        onRelease = {
            val chosen = state.hovered
            state.open = false
            state.hovered = -1
            if (chosen in currentModes.indices) {
                haptics.perform(HapticCue.CAPTURE)
                pick(currentModes[chosen])
            }
        },
    )
}

private const val BEAD = 52
private const val ARC_RADIUS = 118f
private const val ARC_START = 158f
private const val ARC_END = 22f
private const val HIT_RADIUS = 40f
private const val BEAD_STAGGER = 0.06f
