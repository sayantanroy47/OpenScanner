// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.HapticCue
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.rememberOsHaptics
import app.openscanner.core.model.Quad
import kotlin.math.hypot

/**
 * The outline of the page the camera found, drawn over the viewfinder (FR-CAP-002, M1 1.3-03), as a light-trace edge
 * (idea board 17).
 *
 * - While the camera is still settling on the page, a short run of saffron light travels round its edge over a faint
 *   outline: the camera is looking at *this* page.
 * - When the page locks (the picture is steady and ready to take), the light closes round the whole edge with a brief
 *   glow, the corners become white brackets, and the phone ticks.
 *
 * The detector's quad is a fraction of the viewfinder's picture, and the preview is cropped by the same view port as
 * the analysis frames, so a fraction of the preview view is a fraction of the picture: the mapping is a scale and
 * nothing else. That is the property the shared `ViewPort` exists to give.
 *
 * Under reduce motion nothing travels or pulses: the edge is drawn whole, with brackets once it locks.
 */
@Composable
fun QuadOverlay(
    quad: Quad?,
    modifier: Modifier = Modifier,
    /** The other pages in the picture, outlined beside [quad] when the camera is taking several documents at once. */
    others: List<Quad> = emptyList(),
    /** Kept for callers; nothing is drawn without a page, since the guidance words already say the camera is looking. */
    @Suppress("UNUSED_PARAMETER") searching: Boolean = true,
    /** True when the page is steady and ready to take: the edge closes and the corners bracket. */
    locked: Boolean = false,
) {
    val accent = OsTheme.colors.accentFill
    val fill = OsTheme.colors.onGlass.copy(alpha = FILL_ALPHA)
    val ink = OsTheme.colors.onGlass
    val motion = OsTheme.motion.animationsEnabled
    val haptics = rememberOsHaptics()

    // The glow that runs over the edge for a moment as it closes.
    val pulse = remember { Animatable(0f) }
    // When the phone last ticked for a lock (A1b-021): a readiness that flickers at the edge of the gates locked and unlocked
    // several times a second, and the phone buzzed with each. One tick per lock that follows a pause is the signal.
    val lastSnap = remember { longArrayOf(Long.MIN_VALUE / 2) }
    LaunchedEffect(locked, quad != null) {
        if (locked && quad != null) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastSnap[0] >= SNAP_GAP_MILLIS) haptics.perform(HapticCue.SNAP)
            lastSnap[0] = now
            if (motion) {
                pulse.snapTo(1f)
                pulse.animateTo(0f, tween(PULSE_MILLIS))
            }
        } else {
            pulse.snapTo(0f)
        }
    }
    // The phase is a State read only inside the Canvas, so the travelling light redraws the overlay each frame without
    // recomposing it.
    val phase: State<Float>? = if (quad != null && !locked && motion) {
        val transition = rememberInfiniteTransition(label = "lightTrace")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(TRACE_MILLIS, easing = LinearEasing), RepeatMode.Restart),
            label = "lightTracePhase",
        )
    } else {
        null
    }
    // Reused from frame to frame: the outline, the measure that walks it and the light's run along it.
    val scratch = remember { TraceScratch() }

    Box(modifier.fillMaxSize()) {
        if (quad == null) return@Box
        Canvas(Modifier.fillMaxSize()) {
            val path = scratch.outline
            for (index in -1 until others.size) {
                val page = if (index < 0) quad else others[index]
                val corners = page.toPixels(size.width, size.height)
                path.reset()
                path.moveTo(corners[0].x, corners[0].y)
                for (i in 1..3) path.lineTo(corners[i].x, corners[i].y)
                path.close()
                drawPath(path, fill)
                if (locked || !motion) {
                    closedEdge(path, accent, glow = pulse.value)
                } else {
                    tracedEdge(path, accent, phase?.value ?: 0f, scratch)
                }
                if (locked) {
                    brackets(corners, ink, scratch)
                } else {
                    corners.forEach { drawCircle(ink, radius = HANDLE_DP.dp.toPx(), center = it) }
                }
            }
        }
    }
}

/** The whole edge in saffron with a soft glow, brighter for a moment as it closes ([glow] 1 → 0). */
private fun DrawScope.closedEdge(path: Path, accent: Color, glow: Float) {
    val width = EDGE_DP.dp.toPx()
    drawPath(
        path,
        accent.copy(alpha = 0.16f + 0.3f * glow),
        style = Stroke(width = width * (4f + 3f * glow), join = StrokeJoin.Round),
    )
    drawPath(path, accent.copy(alpha = 0.3f + 0.3f * glow), style = Stroke(width = width * 2f, join = StrokeJoin.Round))
    drawPath(path, accent, style = Stroke(width = width * (1f + 0.6f * glow), join = StrokeJoin.Round))
}

/** The paths and the measure the overlay draws with, kept across frames so the travelling light allocates none. */
private class TraceScratch {
    val outline = Path()
    val segment = Path()
    val measure = PathMeasure()

    /** One corner's bracket, drawn and reset in turn. */
    val bracket = Path()
}

/** A faint outline with a short run of light travelling round it, [phase] of the way along. */
private fun DrawScope.tracedEdge(path: Path, accent: Color, phase: Float, scratch: TraceScratch) {
    val width = EDGE_DP.dp.toPx()
    drawPath(path, accent.copy(alpha = 0.35f), style = Stroke(width = width * 0.6f, join = StrokeJoin.Round))
    val measure = scratch.measure.apply { setPath(path, forceClosed = true) }
    val length = measure.length
    if (length <= 0f) return
    val run = length * TRACE_FRACTION
    val start = phase * length
    val segment = scratch.segment.apply { reset() }
    measure.getSegment(start, minOf(start + run, length), segment, startWithMoveTo = true)
    if (start + run > length) measure.getSegment(0f, start + run - length, segment, startWithMoveTo = true)
    val round = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawPath(segment, accent.copy(alpha = 0.28f), style = Stroke(width = width * 4f, cap = StrokeCap.Round))
    drawPath(segment, accent, style = round)
}

/** White corner brackets: two short strokes along the edges from each corner. */
private fun DrawScope.brackets(corners: List<Offset>, ink: Color, scratch: TraceScratch) {
    val arm = BRACKET_DP.dp.toPx()
    val stroke = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    for (i in corners.indices) {
        val here = corners[i]
        val next = corners[(i + 1) % corners.size]
        val previous = corners[(i + corners.size - 1) % corners.size]
        val bracket = scratch.bracket.apply {
            reset()
            val a = toward(here, previous, arm)
            val b = toward(here, next, arm)
            moveTo(a.x, a.y)
            lineTo(here.x, here.y)
            lineTo(b.x, b.y)
        }
        drawPath(bracket, Color.Black.copy(alpha = 0.25f), style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round))
        drawPath(bracket, ink, style = stroke)
    }
}

/** The point [distance] from [from] toward [to], or [to] itself when they are closer than that. */
private fun toward(from: Offset, to: Offset, distance: Float): Offset {
    val dx = to.x - from.x
    val dy = to.y - from.y
    val length = hypot(dx, dy)
    if (length <= distance || length == 0f) return to
    return Offset(from.x + dx / length * distance, from.y + dy / length * distance)
}

/** The four corners in pixels of a `width x height` view. */
internal fun Quad.toPixels(width: Float, height: Float): List<Offset> =
    points.map { Offset(it.x * width, it.y * height) }

private const val FILL_ALPHA = 0.14f
private const val HANDLE_DP = 3.5f
private const val EDGE_DP = 2.5f
private const val BRACKET_DP = 20f

/** One lap of the light round the page. */
private const val TRACE_MILLIS = 1100

/** How much of the edge the travelling light covers. */
private const val TRACE_FRACTION = 0.16f

/** The shortest time between two lock ticks: a lock that flickers back within it is not ticked again. */
private const val SNAP_GAP_MILLIS = 1_500L

/** How long the closing glow takes to fade. */
private const val PULSE_MILLIS = 650
