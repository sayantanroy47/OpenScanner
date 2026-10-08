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
 * A page stack fanning open under a press.
 *
 * The board's paper metaphor: a multi-page document is a *stack*, and pressing it fans the pages so the user
 * can see how many there are. [pages] is capped for the drawing, because eleven 1-pixel offsets read as a
 * smear rather than as eleven pages.
 *
 * Under reduce motion the stack is drawn in its settled, fanned state with no animation — the count is
 * information, and hiding it from a user who asked for less movement would be withholding it.
 *
 * ## The vocabulary this belongs to
 *
 * The content pieces of M1 task 1.2-04: these animate *content* rather than a container — a stack opening, a
 * progress shimmer, the light sweep a render lands with, a number rolling, a search hit being highlighted.
 * Every one consults `animationsEnabled` and, under reduce motion, renders its **resting end state**. See
 * `MotionTokens`'s KDoc.
 */
@Composable
fun Modifier.fanOnPress(
    interactionSource: InteractionSource,
    pages: Int,
    maxSpread: Dp = 10.dp,
): Modifier {
    val motion = OsTheme.motion
    val pressed by interactionSource.collectIsPressedAsState()
    val visible = pages.coerceAtMost(MAX_FANNED_PAGES)

    // Reduce motion: the settled end state, which is "open", because the fan is the information.
    if (!motion.animationsEnabled) return this.fanned(visible, maxSpread)

    val open by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = motion.expressive,
        label = "fanOnPress",
    )
    return this.fanned(visible, maxSpread, open = open)
}

/** Draws the fan at [open] (0 = stacked, 1 = fully spread). Shared by both branches above. */
private fun Modifier.fanned(pages: Int, maxSpread: Dp, open: Float = 1f): Modifier = drawWithContent {
    val step = maxSpread.toPx() / MAX_FANNED_PAGES
    // Behind the content, so the fan reads as pages under the top one rather than as a shadow over it.
    for (index in pages - 1 downTo 1) {
        val offset = index * step * open
        drawRect(
            color = Color.White.copy(alpha = 0.06f * open),
            topLeft = Offset(offset, -offset),
            size = Size(size.width, size.height),
        )
    }
    drawContent()
}

/**
 * A shimmer sweeping across a piece that is working (FR-LIB-008's processing badge).
 *
 * Under reduce motion there is **no shimmer**: the piece is drawn once, at rest. A repeating animation is the
 * one category the board is explicit about, because a loop is what a motion-sensitive user cannot look away
 * from — a spring settles and stops, a shimmer never does.
 *
 * It is deliberately not a determinate progress bar: the pipeline's stages do not report fractions, and a
 * fake percentage would be a lie the user could catch.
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
        if (progress.value <= 0f) return@drawWithContent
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
    if (!motion.animationsEnabled) {
        Text(text = value.toString(), modifier = modifier, style = style, color = color)
        return
    }

    var shown by remember { mutableFloatStateOf(value.toFloat()) }
    LaunchedEffect(value) {
        androidx.compose.animation.core.animate(
            initialValue = shown,
            targetValue = value.toFloat(),
            animationSpec = motion.settle,
        ) { update, _ ->
            shown = update
        }
    }
    Text(text = shown.roundToInt().toString(), modifier = modifier, style = style, color = color)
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
    if (!motion.animationsEnabled) return this.highlighted(color, fraction = 1f)

    val sweep = remember { Animatable(0f) }
    LaunchedEffect(key) {
        sweep.snapTo(0f)
        sweep.animateTo(progressForIndex, animationSpec = motion.settle)
    }
    return this.highlighted(color, fraction = sweep.value)
}

/** The mark itself, at [fraction] of the full width. Shared by both branches of [highlighterSweep]. */
private fun Modifier.highlighted(color: Color, fraction: Float): Modifier = drawWithContent {
    if (fraction > 0f) {
        drawRect(
            color = color,
            topLeft = Offset(0f, size.height * MARK_TOP_FRACTION),
            size = Size(size.width * fraction.coerceIn(0f, 1f), size.height * MARK_HEIGHT_FRACTION),
        )
    }
    drawContent()
}

/**
 * How many pages the fan draws.
 *
 * Five, because the sixth page's offset is 2 dp and no longer reads as a separate page — the fan is a count
 * the eye can take in, and past five the number belongs in the row's metadata line instead.
 */
private const val MAX_FANNED_PAGES = 5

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
