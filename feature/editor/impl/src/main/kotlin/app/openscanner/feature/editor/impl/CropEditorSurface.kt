// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.common.UprightRegion
import app.openscanner.core.designsystem.theme.HapticCue
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.rememberOsHaptics
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The crop editor (FR-EDT-001, FR-EDT-002).
 *
 * Three layers: the original page, a scrim that dims everything the crop excludes, and the quad with its corner and
 * edge handles. Dimming the outside is what makes a crop legible at a glance - a thin outline over a photograph is hard
 * to read, and the user needs to see what they are cutting away.
 *
 * ## It always draws the original
 *
 * `imagePath` is the original, never a render, so the quad is in the picture's own coordinates and a second crop never
 * compounds a first. The bitmap is decoded at about the size of the screen: the picture is 12 megapixels and the box is
 * one, so decoding the lot would cost memory the screen can never show.
 *
 * ## The loupe
 *
 * A finger covers the corner it is dragging. While a handle is held, a circle above the finger shows the area under it
 * at 2.5 times, decoded from the *file* at full detail by [UprightRegion] rather than enlarged from the screen-sized
 * bitmap, so the corner is as sharp as the camera made it.
 *
 * ## Snapping
 *
 * A dragged corner within [SNAP_RADIUS] of a corner the detector found on this original lands on it, with a tick.
 */
@Composable
fun CropEditorSurface(
    imagePath: String,
    imageWidth: Int,
    imageHeight: Int,
    quad: Quad,
    onQuadChange: (Quad) -> Unit,
    modifier: Modifier = Modifier,
    /** The page as the detector sees it in this picture; its corners are what a dragged corner snaps to. */
    detectedQuad: Quad? = null,
) {
    val density = LocalDensity.current
    val handleTouchPx = with(density) { HANDLE_TOUCH_TARGET.toPx() }
    val borderWidthPx = with(density) { 2.dp.toPx() }
    val handleRadius = with(density) { HANDLE_RADIUS.toPx() }
    val loupeSizePx = with(density) { LOUPE_SIZE.toPx() }
    val snapRadiusPx = with(density) { SNAP_RADIUS.toPx() }
    val haptics = rememberOsHaptics()

    var boxSize by remember { mutableStateOf(Size.Zero) }
    var activeHandle by remember { mutableStateOf(CropHandle.NONE) }
    var dragPosition by remember { mutableStateOf(Offset.Zero) }
    var snappedTo by remember { mutableStateOf<Point?>(null) }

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
            .pointerInput(quad, viewport, handleTouchPx, detectedQuad) {
                val candidates = detectedQuad?.points.orEmpty()
                val snapFraction = snapRadiusPx / maxOf(1f, minOf(viewport.width, viewport.height))
                detectDragGestures(
                    onDragStart = { start ->
                        // The handle is chosen once, at the start of the gesture: re-deciding mid-drag would let a
                        // fast finger hand the crop to a different corner halfway through.
                        dragPosition = start
                        activeHandle = CropEditor.handleAt(quad, start, viewport, handleTouchPx)
                    },
                    onDragEnd = {
                        activeHandle = CropHandle.NONE
                        snappedTo = null
                    },
                    onDragCancel = {
                        activeHandle = CropHandle.NONE
                        snappedTo = null
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragPosition = change.position
                        val dx = dragAmount.x / viewport.width
                        val dy = dragAmount.y / viewport.height
                        when (activeHandle) {
                            CropHandle.NONE -> {
                                Unit
                            }

                            CropHandle.BODY -> {
                                // Convert the screen delta into image fractions before clamping, so a drag feels the
                                // same at every zoom level.
                                onQuadChange(CropEditor.moveBody(quad, dx, dy))
                            }

                            CropHandle.TOP, CropHandle.RIGHT, CropHandle.BOTTOM, CropHandle.LEFT -> {
                                onQuadChange(CropEditor.moveEdge(quad, activeHandle, dx, dy))
                            }

                            else -> {
                                val wanted = viewport.toImage(change.position)
                                val snapped = CropEditor.snapped(wanted, candidates, snapFraction)
                                if (snapped != wanted && snapped != snappedTo) haptics.perform(HapticCue.SNAP)
                                snappedTo = snapped.takeIf { it != wanted }
                                onQuadChange(CropEditor.moveCorner(quad, activeHandle, snapped))
                            }
                        }
                    },
                )
            },
    ) {
        // Decoding happens off the main thread and only when the path or the box changes.
        val longEdge = maxOf(boxSize.width, boxSize.height).roundToInt()
        val bitmap by produceState<Bitmap?>(initialValue = null, imagePath, longEdge) {
            if (longEdge <= 0) return@produceState
            value = withContext(Dispatchers.IO) {
                runCatching { UprightBitmap.decodeFile(imagePath, maxEdge = longEdge) }.getOrNull()
            }
        }
        bitmap?.let { decoded ->
            Image(
                bitmap = decoded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Canvas(Modifier.fillMaxSize()) {
            if (viewport.width <= 1f || viewport.height <= 1f) return@Canvas
            val corners = quad.points.map { viewport.toScreen(it) }

            // Everything outside the quad is dimmed, so what will be kept is obvious.
            val outline = Path().apply {
                moveTo(corners[0].x, corners[0].y)
                corners.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            val outside = Path().apply {
                addRect(Rect(Offset.Zero, size))
                op(this, outline, PathOperation.Difference)
            }
            drawPath(outside, scrimColor.copy(alpha = SCRIM_ALPHA))
            drawPath(outline, Color.White, style = Stroke(width = borderWidthPx))

            // Rule-of-thirds guides, which are how a user judges a hand-held crop.
            listOf(1f / 3f, 2f / 3f).forEach { t ->
                drawLine(
                    start = lerp(corners[0], corners[2], t),
                    end = lerp(corners[1], corners[3], t),
                    color = Color.White.copy(alpha = GUIDE_ALPHA),
                    strokeWidth = borderWidthPx / 2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
                )
            }

            // The detector's corners, faintly, so a snap does not come as a surprise.
            detectedQuad?.points?.forEach { point ->
                drawCircle(
                    color = accentColor.copy(alpha = HINT_ALPHA),
                    radius = handleRadius * HINT_SCALE,
                    center = viewport.toScreen(point),
                )
            }

            // Edge handles: a short bar at the middle of each side.
            listOf(
                lerp(corners[0], corners[1], 0.5f) to true,
                lerp(corners[1], corners[2], 0.5f) to false,
                lerp(corners[2], corners[3], 0.5f) to true,
                lerp(corners[3], corners[0], 0.5f) to false,
            ).forEach { (mid, horizontal) ->
                val half = handleRadius * EDGE_HANDLE_HALF
                val a = if (horizontal) Offset(mid.x - half, mid.y) else Offset(mid.x, mid.y - half)
                val b = if (horizontal) Offset(mid.x + half, mid.y) else Offset(mid.x, mid.y + half)
                drawLine(Color.White, a, b, strokeWidth = borderWidthPx * 2.5f, cap = StrokeCap.Round)
            }

            // The corner handles, drawn last so they sit over everything.
            corners.forEach { corner ->
                drawCircle(Color.White, radius = handleRadius, center = corner)
                drawCircle(accentColor, radius = handleRadius, center = corner, style = Stroke(width = borderWidthPx))
            }
        }

        if (activeHandle != CropHandle.NONE && activeHandle != CropHandle.BODY) {
            CropLoupe(
                imagePath = imagePath,
                viewport = viewport,
                boxSize = boxSize,
                focus = focusOf(quad, activeHandle),
                sizePx = loupeSizePx,
                fingerPx = dragPosition,
            )
        }
    }
}

/** The point of the image the active handle is on: the corner itself, or the middle of the edge. */
private fun focusOf(quad: Quad, handle: CropHandle): Point = when (handle) {
    CropHandle.TOP_LEFT -> quad.topLeft
    CropHandle.TOP_RIGHT -> quad.topRight
    CropHandle.BOTTOM_RIGHT -> quad.bottomRight
    CropHandle.BOTTOM_LEFT -> quad.bottomLeft
    CropHandle.TOP -> mid(quad.topLeft, quad.topRight)
    CropHandle.RIGHT -> mid(quad.topRight, quad.bottomRight)
    CropHandle.BOTTOM -> mid(quad.bottomRight, quad.bottomLeft)
    CropHandle.LEFT -> mid(quad.bottomLeft, quad.topLeft)
    else -> quad.topLeft
}

private fun mid(a: Point, b: Point) = Point((a.x + b.x) / 2f, (a.y + b.y) / 2f)

private fun lerp(a: Offset, b: Offset, t: Float) = Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

/**
 * The magnifier (M1 1.5-07).
 *
 * It sits opposite the finger: above and to the left, flipping below or to the right when that would leave the box, so
 * it is never under the thumb and never clipped. The picture inside is decoded from the file at full detail around
 * [focus], with a crosshair at its centre where the handle is.
 */
@Composable
private fun CropLoupe(
    imagePath: String,
    viewport: CropViewport,
    boxSize: Size,
    focus: Point,
    sizePx: Float,
    fingerPx: Offset,
) {
    val region by produceState<UprightRegion?>(initialValue = null, imagePath) {
        value = withContext(Dispatchers.IO) { UprightRegion.open(imagePath) }
    }
    DisposableEffect(region) { onDispose { region?.close() } }

    // The area shown is `sizePx / MAGNIFICATION` of screen pixels, which is this fraction of the displayed picture.
    val halfWidth = (sizePx / LOUPE_MAGNIFICATION / viewport.width) / 2f
    val halfHeight = (sizePx / LOUPE_MAGNIFICATION / viewport.height) / 2f
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(region, focus) {
        val source = region ?: return@LaunchedEffect
        picture = withContext(Dispatchers.IO) {
            source.decode(
                left = (focus.x - halfWidth).coerceIn(0f, 1f - 2 * halfWidth),
                top = (focus.y - halfHeight).coerceIn(0f, 1f - 2 * halfHeight),
                right = (focus.x + halfWidth).coerceIn(2 * halfWidth, 1f),
                bottom = (focus.y + halfHeight).coerceIn(2 * halfHeight, 1f),
                targetPx = sizePx.roundToInt() / 2,
            )
        }
    }

    val gap = sizePx * LOUPE_GAP
    val x = if (fingerPx.x - sizePx - gap >= 0f) fingerPx.x - sizePx - gap / 2 else fingerPx.x + gap / 2
    val y = if (fingerPx.y - sizePx - gap >= 0f) fingerPx.y - sizePx - gap else fingerPx.y + gap
    val label = stringResource(R.string.os_feature_editor_impl_cd_loupe)
    Box(
        Modifier
            .offset {
                IntOffset(
                    x.coerceIn(0f, boxSize.width - sizePx).roundToInt(),
                    y.coerceIn(
                        0f,
                        boxSize.height - sizePx,
                    ).roundToInt(),
                )
            }
            .size(with(LocalDensity.current) { sizePx.toDp() })
            .clip(CircleShape)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        picture?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(Color.White, radius = size.minDimension / 2f - 1f, style = Stroke(width = 3f))
            drawLine(Color.White, Offset(c.x - CROSS, c.y), Offset(c.x + CROSS, c.y), strokeWidth = 2f)
            drawLine(Color.White, Offset(c.x, c.y - CROSS), Offset(c.x, c.y + CROSS), strokeWidth = 2f)
        }
    }
}

private val HANDLE_TOUCH_TARGET = 44.dp
private val HANDLE_RADIUS = 9.dp
private val LOUPE_SIZE = 112.dp
private val SNAP_RADIUS = 12.dp
private const val LOUPE_MAGNIFICATION = 2.5f
private const val LOUPE_GAP = 0.25f
private const val CROSS = 12f
private const val EDGE_HANDLE_HALF = 1.6f
private const val HINT_SCALE = 0.5f
private const val HINT_ALPHA = 0.55f
private const val SCRIM_ALPHA = 0.55f
private const val GUIDE_ALPHA = 0.35f
