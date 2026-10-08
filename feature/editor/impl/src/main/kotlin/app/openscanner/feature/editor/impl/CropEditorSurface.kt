// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Quad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
/**
 * The crop editor (FR-EDT-002, FR-CAP-004).
 *
 * Three layers, which is the whole design: the page, a scrim that dims everything the crop excludes,
 * and the quad itself with its corner handles. Dimming the outside is what makes the crop legible at a
 * glance - a thin outline over a photograph is hard to read, and a user needs to see what they are
 * cutting away.
 *
 * The magnifier loupe is deliberately absent from this pass. It is the right feature for a finger that
 * covers the corner it is dragging, but it needs a second decode and a composable overlay, and a crop
 * editor that is correct without it is worth more than one that is pretty with it. It is recorded as
 * remaining work rather than half-built.
 */
@Composable
fun CropEditorSurface(
    imagePath: String,
    imageWidth: Int,
    imageHeight: Int,
    quad: Quad,
    onQuadChange: (Quad) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val handleRadiusPx = with(density) { HANDLE_TOUCH_TARGET.toPx() }
    val borderWidthPx = with(density) { 2.dp.toPx() }
    val handleRadius = with(density) { HANDLE_RADIUS.toPx() }

    var boxSize by remember { mutableStateOf(Size.Zero) }
    var activeHandle by remember { mutableStateOf(CropHandle.NONE) }
    var dragPosition by remember { mutableStateOf(Offset.Zero) }

    val viewport = remember(boxSize, imageWidth, imageHeight) {
        CropViewport.fit(boxSize, imageWidth, imageHeight)
    }
    val contentDescription = stringResource(R.string.os_feature_editor_impl_crop_hint)
    // Read in composition: a Canvas draw lambda is not a composable scope.
    val scrimColor = OsTheme.colors.scrim
    val accentColor = OsTheme.colors.accent

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .semantics { this.contentDescription = contentDescription }
            .pointerInput(quad, viewport, handleRadiusPx) {
                detectDragGestures(
                    onDragStart = { start ->
                        // The handle is chosen once, at the start of the gesture: re-deciding mid-drag
                        // would let a fast finger hand the crop to a different corner halfway through.
                        dragPosition = start
                        activeHandle = CropEditor.handleAt(quad, start, viewport, handleRadiusPx)
                    },
                    onDragEnd = { activeHandle = CropHandle.NONE },
                    onDragCancel = { activeHandle = CropHandle.NONE },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragPosition = change.position
                        when (activeHandle) {
                            CropHandle.NONE -> {
                                Unit
                            }

                            CropHandle.BODY -> {
                                // Convert the screen delta into image fractions before clamping, so a
                                // drag feels the same at every zoom level.
                                val dx = dragAmount.x / viewport.width
                                val dy = dragAmount.y / viewport.height
                                onQuadChange(CropEditor.moveBody(quad, dx, dy))
                            }

                            else -> {
                                onQuadChange(
                                    CropEditor.moveCorner(
                                        quad,
                                        activeHandle,
                                        viewport.toImage(change.position),
                                    ),
                                )
                            }
                        }
                    },
                )
            },
    ) {
        // Decoding happens off the main thread and only when the path changes: a full-resolution
        // render is a few megabytes and decoding it in composition would drop frames.
        val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, imagePath) {
            value = withContext(Dispatchers.IO) {
                runCatching { app.openscanner.core.common.UprightBitmap.decodeFile(imagePath) }.getOrNull()
            }
        }
        bitmap?.let { decoded ->
            Image(
                bitmap = decoded.asImageBitmap(),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Canvas(Modifier.fillMaxSize()) {
            if (viewport.width <= 1f || viewport.height <= 1f) return@Canvas
            val corners = quad.points.map { viewport.toScreen(it) }

            // Everything outside the quad is dimmed, so what will be kept is obvious.
            val outside = Path().apply {
                addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                val inner = Path().apply {
                    moveTo(corners[0].x, corners[0].y)
                    corners.drop(1).forEach { lineTo(it.x, it.y) }
                    close()
                }
                op(this, inner, androidx.compose.ui.graphics.PathOperation.Difference)
            }
            drawPath(outside, scrimColor.copy(alpha = SCRIM_ALPHA))

            // The quad's outline.
            val outline = Path().apply {
                moveTo(corners[0].x, corners[0].y)
                corners.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            drawPath(outline, Color.White, style = Stroke(width = borderWidthPx))

            // Rule-of-thirds guides, which are how a user judges a hand-held crop.
            drawLine(
                start = Offset(
                    corners[0].x + (corners[2].x - corners[0].x) / 3f,
                    corners[0].y + (corners[2].y - corners[0].y) / 3f,
                ),
                end = Offset(
                    corners[1].x + (corners[3].x - corners[1].x) / 3f,
                    corners[1].y + (corners[3].y - corners[1].y) / 3f,
                ),
                color = Color.White.copy(alpha = GUIDE_ALPHA),
                strokeWidth = borderWidthPx / 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
            )
            drawLine(
                start = Offset(
                    corners[0].x + (corners[2].x - corners[0].x) * 2f / 3f,
                    corners[0].y + (corners[2].y - corners[0].y) * 2f / 3f,
                ),
                end = Offset(
                    corners[1].x + (corners[3].x - corners[1].x) * 2f / 3f,
                    corners[1].y + (corners[3].y - corners[1].y) * 2f / 3f,
                ),
                color = Color.White.copy(alpha = GUIDE_ALPHA),
                strokeWidth = borderWidthPx / 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
            )

            // The handles, drawn last so they sit over everything.
            corners.forEach { corner ->
                drawCircle(Color.White, radius = handleRadius, center = corner)
                drawCircle(
                    color = accentColor,
                    radius = handleRadius,
                    center = corner,
                    style = Stroke(width = borderWidthPx),
                )
            }
        }
    }
}

private val HANDLE_TOUCH_TARGET = 44.dp
private val HANDLE_RADIUS = 9.dp
private const val SCRIM_ALPHA = 0.55f
private const val GUIDE_ALPHA = 0.35f
