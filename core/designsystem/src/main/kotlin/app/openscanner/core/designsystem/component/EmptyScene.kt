// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * The small drawn scenes the empty states open with (idea board 06), in the Fold icons' line hand with one saffron
 * fold: a sheet dropping onto an empty stack, a lens passing over a blank page, a bin with its lid lifting off.
 *
 * Each plays once when it appears and then rests; under reduce motion it is drawn at rest from the first frame.
 */
enum class EmptyScene { LIBRARY, SEARCH, TRASH }

@Composable
fun EmptySceneArt(scene: EmptyScene, modifier: Modifier = Modifier) {
    val colors = OsTheme.colors
    val line = colors.inkFaint
    val fill = colors.surfaceRaised
    val accent = colors.accent
    val animate = OsTheme.motion.animationsEnabled
    // 1 is the resting picture; the entrance runs 0 -> 1.
    val drop = remember { Animatable(if (animate) 0f else 1f) }
    val sweep = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(scene, animate) {
        // Under reduce motion the picture is at rest at once, including when motion was switched off part way through an entrance.
        if (!animate) {
            drop.snapTo(1f)
            sweep.snapTo(1f)
            return@LaunchedEffect
        }
        launch { drop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 180f)) }
        launch { sweep.animateTo(1f, tween(durationMillis = 2600, easing = LinearEasing)) }
    }
    // The parsed paths outlive each frame: the sweep redraws every frame for 2.6 seconds, and parsing ten path strings
    // on every one of those frames was pure allocation.
    val paths = remember { HashMap<String, Path>() }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(150.dp),
    ) {
        val unit = size.height / SCENE_HEIGHT
        val left = (size.width - SCENE_WIDTH * unit) / 2f
        translate(left = left) {
            scale(unit, unit, pivot = Offset.Zero) {
                val ink = SceneInk(this, line, fill, accent, paths)
                when (scene) {
                    EmptyScene.LIBRARY -> ink.library(drop.value)
                    EmptyScene.SEARCH -> ink.search(sweep.value)
                    EmptyScene.TRASH -> ink.trash(drop.value, sweep.value)
                }
            }
        }
    }
}

/** Draws on a 240 x 150 grid. */
private class SceneInk(
    private val scope: DrawScope,
    private val line: Color,
    private val fill: Color,
    private val accent: Color,
    private val paths: MutableMap<String, Path>,
) {
    private val stroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)

    private fun path(d: String): Path = paths.getOrPut(d) { PathParser().parsePathString(d).toPath() }

    private fun sheet(d: String) = with(scope) {
        val p = path(d)
        drawPath(p, fill)
        drawPath(p, line, style = stroke)
    }

    private fun strokeOnly(d: String, color: Color = line, width: Float = 1.6f) =
        scope.drawPath(path(d), color, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))

    private fun desk() = strokeOnly("M16 132h208")

    private fun shadow(cx: Float, width: Float, alpha: Float) = scope.drawOval(
        color = line.copy(alpha = 0.22f * alpha),
        topLeft = Offset(cx - width / 2f, 128f),
        size = Size(width, 7f),
    )

    /** A sheet falls onto two blank ones, settles with a small bounce, and its folded corner is saffron. */
    fun library(t: Float) = with(scope) {
        shadow(120f, 104f * (0.4f + 0.6f * t.coerceIn(0f, 1.2f)), t.coerceIn(0f, 1f))
        desk()
        rotate(-6f, pivot = Offset(120f, 100f)) { sheet("M89 66h62v62H89z") }
        rotate(4f, pivot = Offset(120f, 100f)) { sheet("M90 64h62v64H90z") }
        val fall = (1f - t) * -110f
        rotate(-10f * (1f - t), pivot = Offset(118f, 128f)) {
            translate(top = fall) {
                sheet("M91 58h42l12 12v58H91z")
                drawPath(path("M133 58v12h12z"), accent)
                strokeOnly("M100 78h24M100 88h36M100 98h30M100 108h20", line.copy(alpha = 0.55f), 2f)
            }
        }
    }

    /** A lens passes twice over a blank page and comes to rest beside it: nothing on it matched. */
    fun search(t: Float) = with(scope) {
        desk()
        sheet("M93 20h42l14 14v94H93z")
        drawPath(path("M135 20v14h14z"), accent)
        val phase = t * 2f * PI.toFloat()
        val cx = 132f + 26f * sin(phase) * (1f - t)
        val cy = 76f + 12f * sin(phase * 2f) * (1f - t)
        drawCircle(fill.copy(alpha = 0.6f), radius = 17f, center = Offset(cx, cy))
        drawCircle(line, radius = 17f, center = Offset(cx, cy), style = Stroke(width = 3f))
        drawLine(
            line,
            Offset(cx + 12.5f, cy + 12.5f),
            Offset(cx + 26f, cy + 26f),
            strokeWidth = 4.5f,
            cap = StrokeCap.Round,
        )
    }

    /** The bin's lid lifts and settles; a saffron check above says everything here is gone for good or put back. */
    fun trash(lift: Float, draw: Float) = with(scope) {
        shadow(120f, 70f, 1f)
        desk()
        sheet("M100 74h40l-4 56h-32z")
        strokeOnly("M113 86v32M127 86v32", line.copy(alpha = 0.6f))
        val angle = -16f * sin(lift.coerceIn(0f, 1f) * PI.toFloat())
        rotate(angle, pivot = Offset(94f, 70f)) {
            strokeOnly("M94 70h52", line, 2.4f)
            strokeOnly("M112 70v-5a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v5", line, 2f)
        }
        val check = path("M110 38l7 7 14-14")
        val measure = PathMeasure().apply { setPath(check, false) }
        val partial = Path()
        val shown = FastOutSlowInEasing.transform(((draw - 0.25f) / 0.5f).coerceIn(0f, 1f))
        measure.getSegment(0f, measure.length * shown, partial, true)
        drawPath(partial, accent, style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private const val SCENE_WIDTH = 240f
private const val SCENE_HEIGHT = 150f
