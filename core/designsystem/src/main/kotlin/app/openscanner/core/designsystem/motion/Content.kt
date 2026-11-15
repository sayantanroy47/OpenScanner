// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlin.math.roundToInt

/**
 * A shimmer sweeping across a piece that is working (FR-LIB-008's processing badge).
 *
 * Under reduce motion there is **no shimmer**: the piece is drawn once, at rest. A repeating animation is the
 * one category the board is explicit about, because a loop is what a motion-sensitive user cannot look away
 * from — a spring settles and stops, a shimmer never does.
 *
 * It is deliberately not a determinate progress bar: the pipeline's stages do not report fractions, and a
 * fake percentage would be a lie the user could catch.
 *
 * ## The vocabulary this belongs to
 *
 * The content pieces of M1 task 1.2-04: these animate *content* rather than a container — a progress shimmer,
 * the light sweep a render lands with, a number rolling and a search hit being highlighted. Every one consults
 * `animationsEnabled` and, under reduce motion, renders its **resting end state**. See `MotionTokens`'s KDoc.
 *
 * **The page-stack fan is deliberately not here.** It was written first as an overlay of translucent
 * rectangles, and `PageStackThumbnail` then turned out to draw *real* sheets whose geometry is already correct
 * — so an overlay would have been a second, disagreeing fan drawn on top of the first. The fan now lives on
 * that component, driven by the row's own `InteractionSource`, and the overlay version was deleted rather than
 * kept as an unused alternative.
 */
@Composable
fun Modifier.processingShimmer(): Modifier {
    val motion = OsTheme.motion
    if (!motion.animationsEnabled) return this

    val transition = rememberInfiniteTransition(label = "processingShimmer")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SHIMMER_MILLIS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "processingShimmerProgress",
    )

    return this.drawWithContent {
        drawContent()
        val sweep = size.width * SHIMMER_WIDTH_FRACTION
        // Starts fully off the left edge and ends fully off the right, so the highlight enters and leaves
        // rather than appearing mid-piece.
        val x = -sweep + (size.width + sweep * 2) * progress
        clipRect {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, Color.White.copy(alpha = SHIMMER_ALPHA), Color.Transparent),
                    startX = x,
                    endX = x + sweep,
                ),
                topLeft = Offset(x, 0f),
                size = Size(sweep, size.height),
            )
        }
    }
}

/**
 * The light sweep a render lands with (the board's "develop" metaphor for the review screen).
 *
 * One-shot, unlike [processingShimmer]: it plays when [key] changes and stops. [key] is what the caller
 * considers "a new render" — a page id plus a recipe hash — so the sweep marks *this* result rather than
 * running on a timer.
 *
 * Under reduce motion the sweep is drawn complete on the first frame: the resting state of a one-shot light
 * sweep is "finished", and skipping it entirely would be indistinguishable from a render that never landed.
 */
@Composable
fun Modifier.developSweep(key: Any?): Modifier {
    val motion = OsTheme.motion
    val progress = remember { Animatable(0f) }

    LaunchedEffect(key) {
        if (!motion.animationsEnabled) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(1f, animationSpec = tween(durationMillis = DEVELOP_MILLIS, easing = LinearEasing))
        }
    }

    return this.drawWithContent {
        drawContent()
        // Drawn only while it travels. At rest (1) the band sits on the bottom edge, and its lower half was left as a faint
        // wash over the bottom of every piece after the sweep had finished.
        if (progress.value <= 0f || progress.value >= 1f) return@drawWithContent
        val y = size.height * progress.value
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.White.copy(alpha = DEVELOP_ALPHA), Color.Transparent),
                startY = y - size.height * 0.12f,
                endY = y + size.height * 0.12f,
            ),
        )
    }
}

/**
 * A number that rolls to its new value (the share sheet's size estimate).
 *
 * **The displayed value is an `Int`, never a fraction of the old one**, and that matters more than the
 * animation: a "4.2 MB" that rolls through "2.7 MB" is a size the user can read and believe, where a rolling
 * *decimal* would show forty estimates a second. So this interpolates the integer and formats once.
 *
 * Under reduce motion the text is the final value on the first frame — and because the value is an integer
 * either way, the resting frame is exactly what the animation ends on.
 */
@Composable
fun RollingNumber(
    value: Int,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
) {
    val motion = OsTheme.motion
    val animate = motion.animationsEnabled
    var shown by remember { mutableFloatStateOf(value.toFloat()) }
    // With motion off the figure is set at once, and it is still tracked: a roll that starts after motion comes back on must begin
    // from the number on screen. Before, the figure froze while motion was off, and the next roll began from a number that was gone.
    LaunchedEffect(value, animate) {
        if (!animate) {
            shown = value.toFloat()
        } else {
            androidx.compose.animation.core.animate(
                initialValue = shown,
                targetValue = value.toFloat(),
                animationSpec = motion.settle,
            ) { update, _ ->
                shown = update
            }
        }
    }
    // Derived, so the text recomposes only when the rounded figure changes, not on every frame of the roll.
    val text by remember(value, animate) {
        derivedStateOf { if (animate) shown.roundToInt().toString() else value.toString() }
    }
    Text(text = text, modifier = modifier, style = style, color = color)
}

/**
 * A highlighter sweeping across a search hit, then staying (the board's `--mark`).
 *
 * The mark **remains** after the sweep: it is how the user sees *why* a row matched, so a mark that
 * disappeared would take the answer with it. Under reduce motion the mark is simply present — the resting
 * state of this piece is "highlighted", not "unhighlighted".
 */
@Composable
fun Modifier.highlighterSweep(
    key: Any?,
    color: Color,
    progressForIndex: Float = 1f,
): Modifier {
    val motion = OsTheme.motion
    if (!motion.animationsEnabled) return this.highlighted(color) { 1f }

    val sweep = remember { Animatable(0f) }
    LaunchedEffect(key) {
        sweep.snapTo(0f)
        sweep.animateTo(progressForIndex, animationSpec = motion.settle)
    }
    // Read in the draw: a sweep over a row redraws the mark for each frame and recomposes nothing (A13c-003's rule).
    return this.highlighted(color) { sweep.value }
}

/** The mark itself, at [fraction] of the full width, read while it draws. Shared by both branches of [highlighterSweep]. */
private fun Modifier.highlighted(color: Color, fraction: () -> Float): Modifier = drawWithContent {
    val shown = fraction()
    if (shown > 0f) {
        drawRect(
            color = color,
            topLeft = Offset(0f, size.height * MARK_TOP_FRACTION),
            size = Size(size.width * shown.coerceIn(0f, 1f), size.height * MARK_HEIGHT_FRACTION),
        )
    }
    drawContent()
}

/** Long enough to read as a sweep rather than a flicker, short enough not to sit on a badge. */
private const val SHIMMER_MILLIS = 1400

/** The fraction of the piece's width the highlight occupies as it passes. */
private const val SHIMMER_WIDTH_FRACTION = 0.45f

/** Low: the shimmer is over content, and content has to stay readable through it. */
private const val SHIMMER_ALPHA = 0.10f

/** A render landing is the app's most important one-shot; the sweep is allowed to take its time. */
private const val DEVELOP_MILLIS = 620

private const val DEVELOP_ALPHA = 0.12f

/** The mark sits in the lower third of a line, the way a real highlighter does. */
private const val MARK_TOP_FRACTION = 0.62f

private const val MARK_HEIGHT_FRACTION = 0.34f
