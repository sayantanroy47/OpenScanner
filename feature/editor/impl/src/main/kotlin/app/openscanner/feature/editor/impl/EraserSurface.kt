// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.openscanner.core.domain.ops.BrushPaths
import app.openscanner.core.domain.ops.BrushStroke
import app.openscanner.core.ui.PageThumbnail
import kotlin.math.max
import kotlin.math.min

/**
 * The eraser (M1 1.19-02): the page, and a brush to rub out what should not be there with a finger.
 *
 * The brush strokes are kept as vector paths in thousandths of the picture's width and height ([BrushStroke]), so they are
 * the same on the small view here and on the full-size render the operation is applied to. The page is drawn fitted, with
 * bars at the side or the top when its shape differs from the view's, and a touch outside the picture is not a stroke:
 * [fitted] works out where the picture really is so a touch maps to the pixel under the finger and nowhere else.
 *
 * Strokes are only recorded here; the screen decides what happens to them (apply, undo the last, clear, cancel).
 */
@Composable
internal fun EraserSurface(
    imagePath: String?,
    imageWidth: Int,
    imageHeight: Int,
    strokes: List<BrushStroke>,
    brushRadius: Int,
    onStroke: (BrushStroke) -> Unit,
    modifier: Modifier = Modifier,
    wand: Boolean = false,
    onWand: (Pair<Int, Int>) -> Unit = {},
    /** The colour of the band a stroke paints; the eraser's translucent red when null, so the blur brush can differ. */
    shade: Color? = null,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The stroke in progress, in the view's own pixels, drawn as the finger moves. It grows in place: copying the whole stroke on
    // every point made a long stroke cost time in proportion to its length, squared.
    val live = remember { mutableStateListOf<Offset>() }
    val frame = fitted(size.width.toFloat(), size.height.toFloat(), imageWidth, imageHeight)
    // The saved strokes in the view's pixels, mapped when the strokes or the frame change rather than on every draw.
    val savedPoints = remember(strokes, frame) { strokes.map { stroke -> stroke.points.map { frame.toView(it) } } }

    Box(modifier.padding(16.dp).onSizeChanged { size = it }, contentAlignment = Alignment.Center) {
        PageThumbnail(
            path = imagePath,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(frame, brushRadius, wand) {
                    // With the wand a tap selects the mark under it; there is nothing to rub.
                    if (wand) {
                        detectTapGestures { tap -> frame.toThousandths(tap)?.let(onWand) }
                        return@pointerInput
                    }
                    detectDragGestures(
                        onDragStart = { start ->
                            live.clear()
                            live.add(start)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            live.add(change.position)
                        },
                        onDragEnd = {
                            val points = live.mapNotNull { frame.toThousandths(it) }
                            if (points.isNotEmpty()) onStroke(BrushStroke(brushRadius, points))
                            live.clear()
                        },
                        onDragCancel = { live.clear() },
                    )
                },
        ) {
            val width = frame.width.takeIf { it > 0f } ?: return@Canvas
            // What has been rubbed so far, and what is being rubbed now, as a translucent band of the brush's width.
            val band = shade ?: Color(SHADE)
            for (index in strokes.indices) {
                drawBrush(savedPoints[index], strokes[index].radius * width / BrushPaths.THOUSAND, band)
            }
            drawBrush(live, brushRadius * width / BrushPaths.THOUSAND, band)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBrush(
    points: List<Offset>,
    radius: Float,
    colour: Color,
) {
    if (points.isEmpty()) return
    if (points.size == 1) {
        drawCircle(colour, radius, points.first())
        return
    }
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(points.first().x, points.first().y)
        for (point in points.drop(1)) lineTo(point.x, point.y)
    }
    drawPath(path, colour, style = Stroke(width = radius * 2f, cap = StrokeCap.Round))
}

/** Where the picture sits inside a view that fits it: its left and top, and its width and height, in the view's pixels. */
internal data class Frame(val left: Float, val top: Float, val width: Float, val height: Float) {
    /** A touch as thousandths of the picture, or null when it is on the bars beside it. */
    fun toThousandths(point: Offset): Pair<Int, Int>? {
        if (width <= 0f || height <= 0f) return null
        val x = (point.x - left) / width
        val y = (point.y - top) / height
        if (x < 0f || x > 1f || y < 0f || y > 1f) return null
        return (x * BrushPaths.THOUSAND).toInt() to (y * BrushPaths.THOUSAND).toInt()
    }

    fun toView(point: Pair<Int, Int>): Offset =
        Offset(left + point.first * width / BrushPaths.THOUSAND, top + point.second * height / BrushPaths.THOUSAND)
}

/** The picture fitted into a [viewWidth] by [viewHeight] view, centred, as `ContentScale.Fit` places it. */
internal fun fitted(viewWidth: Float, viewHeight: Float, imageWidth: Int, imageHeight: Int): Frame {
    if (viewWidth <= 0f || viewHeight <= 0f || imageWidth <= 0 || imageHeight <= 0) return Frame(0f, 0f, 0f, 0f)
    val scale = min(viewWidth / imageWidth, viewHeight / imageHeight)
    val w = imageWidth * scale
    val h = imageHeight * scale
    return Frame((viewWidth - w) / 2f, (viewHeight - h) / 2f, max(w, 0f), max(h, 0f))
}

private const val SHADE = 0x66E5484DL
