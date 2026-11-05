// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The paper-cut spot icons (idea board 04): large pictures built from layered paper, each layer casting a soft shadow
 * on the one below, with one saffron piece.
 *
 * They are for the places with room to breathe (onboarding, empty states, settings headings). The chrome keeps the
 * Fold line icons; a paper cut at 20dp would be mush.
 *
 * Drawn rather than bundled so they follow the theme: the paper is warm card in dark mode and white stock in light,
 * like the scanned pages beside them.
 */
enum class PaperCutArt {
    CAMERA,
    PAGE,
    PRIVACY,
    SEARCH,
    LIBRARY,
    APPEARANCE,
    TEXT,
    SPEED,
    ABOUT,
}

/**
 * One paper-cut picture, [size] square. With [float] on it drifts a few dp up and down, slowly, the way a cut-out
 * hanging in front of a backdrop would; under reduce motion it sits still.
 */
@Composable
fun PaperCutIcon(
    art: PaperCutArt,
    modifier: Modifier = Modifier,
    size: Dp = 96.dp,
    float: Boolean = false,
) {
    val dark = OsTheme.spec.dark
    val palette = remember(dark) { CutPalette.of(dark) }
    // The drift is read in the layer block, not during composition: an infinite animation read in composition would
    // recompose this icon on every frame, and rebuild its paths with it.
    val drift: State<Float>? = if (float && OsTheme.motion.animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "paperCutFloat")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(FLOAT_MILLIS), RepeatMode.Reverse),
            label = "paperCutDrift",
        )
    } else {
        null
    }
    // The parsed outlines outlive each frame: a floating piece redraws for as long as it floats, and parsing its path strings on
    // every frame was the same allocation the empty scenes had (A13c-017).
    val paths = remember { HashMap<String, Path>() }
    Canvas(
        modifier
            .size(size)
            .graphicsLayer { translationY = -(drift?.value ?: 0f) * FLOAT_DP.dp.toPx() },
    ) {
        val unit = this.size.minDimension / GRID
        scale(unit, unit, pivot = Offset.Zero) {
            CutCanvas(this, palette, paths).draw(art)
        }
    }
}

/** The paper colours: [top] to [bottom] is a sheet lit from above, [recess] a cut-away layer, [saffron] the one accent. */
internal data class CutPalette(
    val top: Color,
    val bottom: Color,
    val recessTop: Color,
    val recessBottom: Color,
    val line: Color,
    val shadow: Color,
    val edge: Color,
) {
    val saffronTop = Color(0xFFF8C766)
    val saffronBottom = Color(0xFFD58C1A)

    companion object {
        fun of(dark: Boolean): CutPalette = if (dark) {
            CutPalette(
                top = Color(0xFFF4F0E8),
                bottom = Color(0xFFD8D1C4),
                recessTop = Color(0xFFBDB4A5),
                recessBottom = Color(0xFFE2DCD1),
                line = Color(0xFFB7B0A4),
                shadow = Color(0xFF000000),
                edge = Color(0x22000000),
            )
        } else {
            CutPalette(
                top = Color(0xFFFFFFFF),
                bottom = Color(0xFFECE6DB),
                recessTop = Color(0xFFD7CEBF),
                recessBottom = Color(0xFFF3EEE6),
                line = Color(0xFFCFC8BC),
                shadow = Color(0xFF46321A),
                edge = Color(0x1A46321A),
            )
        }
    }
}

/** Draws on an 80-unit grid. Every layer is a path with a stacked soft shadow, a lit fill and a hairline edge. */
internal class CutCanvas(
    private val scope: DrawScope,
    private val palette: CutPalette,
    /** Parsed outlines, keyed by fill rule and path data, kept by the caller across frames. */
    private val paths: MutableMap<String, Path> = HashMap(),
) {
    private fun paper(top: Float, bottom: Float) = Brush.verticalGradient(
        0f to palette.top,
        1f to palette.bottom,
        startY = top,
        endY = bottom,
    )

    private fun recess(top: Float, bottom: Float) = Brush.verticalGradient(
        0f to palette.recessTop,
        1f to palette.recessBottom,
        startY = top,
        endY = bottom,
    )

    private fun saffron(top: Float, bottom: Float) = Brush.verticalGradient(
        0f to palette.saffronTop,
        1f to palette.saffronBottom,
        startY = top,
        endY = bottom,
    )

    /** One cut layer. The shadow is three offset copies at falling alpha: a soft drop without a blur pass. */
    fun layer(d: String, brush: Brush, evenOdd: Boolean = false) {
        val path = path(d, evenOdd)
        with(scope) {
            for ((dy, alpha) in SHADOW_STEPS) {
                translate(top = dy) { drawPath(path, palette.shadow.copy(alpha = alpha * shadowStrength)) }
            }
            drawPath(path, brush)
            drawPath(path, palette.edge, style = Stroke(width = 0.5f))
        }
    }

    private val shadowStrength = if (palette.top == Color(0xFFFFFFFF)) 0.7f else 1f

    fun line(x: Float, y: Float, w: Float) {
        scope.drawRoundRect(
            color = palette.line,
            topLeft = Offset(x, y),
            size = androidx.compose.ui.geometry.Size(w, 3f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.5f),
        )
    }

    fun draw(art: PaperCutArt) = when (art) {
        PaperCutArt.CAMERA -> camera()
        PaperCutArt.PAGE -> page()
        PaperCutArt.PRIVACY -> privacy()
        PaperCutArt.SEARCH -> search()
        PaperCutArt.LIBRARY -> library()
        PaperCutArt.APPEARANCE -> appearance()
        PaperCutArt.TEXT -> text()
        PaperCutArt.SPEED -> speed()
        PaperCutArt.ABOUT -> about()
    }

    private fun camera() {
        layer(
            "M12 28a6 6 0 0 1 6-6h9l4.5-7h17l4.5 7h9a6 6 0 0 1 6 6v30a6 6 0 0 1-6 6H18a6 6 0 0 1-6-6z",
            paper(15f, 64f),
        )
        layer(circle(40f, 43f, 15f), recess(28f, 58f))
        layer(circle(40f, 43f, 8.5f), paper(34f, 52f))
        layer(circle(58f, 30.5f, 3.4f), saffron(27f, 34f))
    }

    private fun page() {
        with(scope) {
            rotate(-8f, pivot = Offset(41f, 40f)) { layer(rect(22f, 14f, 38f, 50f), paper(14f, 64f)) }
        }
        layer("M20 12h26l14 14v42a4 4 0 0 1-4 4H20a4 4 0 0 1-4-4V16a4 4 0 0 1 4-4z", paper(12f, 72f))
        layer("M46 12v10a4 4 0 0 0 4 4h10z", recess(12f, 26f))
        line(22f, 32f, 22f)
        line(22f, 39f, 30f)
        line(22f, 46f, 26f)
        line(22f, 53f, 18f)
        layer("M8 18V8a2 2 0 0 1 2-2h10v4h-8v8z", saffron(6f, 18f))
        layer("M72 62v10a2 2 0 0 1-2 2H60v-4h8v-8z", saffron(62f, 74f))
    }

    private fun privacy() {
        layer("M40 8 15 18v19c0 16 10.5 28 25 34 14.5-6 25-18 25-34V18z", paper(8f, 71f))
        layer("M40 19 24 25.5v12.5c0 10.5 6.8 18.6 16 22.8 9.2-4.2 16-12.3 16-22.8V25.5z", saffron(19f, 61f))
        scope.drawPath(
            path("m32.5 40 5.5 5.5 10-10.5"),
            palette.top,
            style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    private fun search() {
        layer("M18 10h26l14 14v44a4 4 0 0 1-4 4H18a4 4 0 0 1-4-4V14a4 4 0 0 1 4-4z", paper(10f, 72f))
        layer("M44 10v10a4 4 0 0 0 4 4h10z", recess(10f, 24f))
        line(21f, 30f, 22f)
        line(21f, 37f, 16f)
        layer(
            "M33 50a14 14 0 1 0 28 0a14 14 0 1 0 -28 0zM38 50a9 9 0 1 1 18 0a9 9 0 1 1 -18 0z",
            saffron(36f, 64f),
            evenOdd = true,
        )
        with(scope) {
            rotate(-45f, pivot = Offset(59.5f, 66f)) {
                layer(rect(56f, 58f, 7f, 16f, radius = 3.5f), saffron(58f, 74f))
            }
        }
    }

    private fun library() {
        with(scope) {
            rotate(9f, pivot = Offset(42f, 38f)) { layer(rect(24f, 12f, 36f, 48f), recess(12f, 60f)) }
            rotate(-6f, pivot = Offset(38f, 40f)) { layer(rect(20f, 16f, 36f, 48f), paper(16f, 64f)) }
        }
        layer("M22 20h22l12 12v36a3 3 0 0 1-3 3H22a3 3 0 0 1-3-3V23a3 3 0 0 1 3-3z", paper(20f, 71f))
        layer("M44 20v9a3 3 0 0 0 3 3h9z", saffron(20f, 32f))
        line(24f, 40f, 20f)
        line(24f, 47f, 26f)
        line(24f, 54f, 16f)
    }

    private fun appearance() {
        layer(circle(31f, 33f, 16f), paper(17f, 49f))
        layer(circle(49f, 33f, 16f), recess(17f, 49f))
        layer(circle(40f, 49f, 16f), saffron(33f, 65f))
    }

    private fun text() {
        layer("M20 10h28l12 12v46a4 4 0 0 1-4 4H20a4 4 0 0 1-4-4V14a4 4 0 0 1 4-4z", paper(10f, 72f))
        layer("M48 10v8a4 4 0 0 0 4 4h8z", recess(10f, 22f))
        layer("M25 30h30v8h-11v24h-8V38H25z", saffron(30f, 62f))
    }

    private fun speed() {
        layer("M46 8 20 44h17l-4 28 27-38H43z", paper(8f, 72f))
        layer("M45 18 29 40h11l-2.5 17L53 37H41.5z", saffron(18f, 57f))
    }

    private fun about() {
        layer(circle(40f, 40f, 28f), paper(12f, 68f))
        layer(circle(40f, 25f, 4.5f), saffron(20f, 30f))
        layer(rect(36f, 34f, 8f, 24f, radius = 4f), saffron(34f, 58f))
    }

    private fun path(d: String, evenOdd: Boolean = false): Path = paths.getOrPut("$evenOdd|$d") {
        PathParser().parsePathString(d).toPath().apply { if (evenOdd) fillType = PathFillType.EvenOdd }
    }

    private fun circle(cx: Float, cy: Float, r: Float) =
        "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun rect(x: Float, y: Float, w: Float, h: Float, radius: Float = 2.5f): String {
        val r = radius
        return "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}" +
            "a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"
    }
}

private const val GRID = 80f
private const val FLOAT_MILLIS = 2400
private const val FLOAT_DP = 4

/** (offset down, alpha): a drop shadow without a blur. */
private val SHADOW_STEPS = listOf(3.4f to 0.07f, 2.3f to 0.09f, 1.2f to 0.12f)
