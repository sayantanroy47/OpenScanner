// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.crop

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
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
import java.util.concurrent.atomic.AtomicReference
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
    // Where the held corner would be without snapping: the finger's own path. Snapping each move from the snapped corner kept a
    // corner that started on a detected corner there for good, since every small move landed inside the snap radius again.
    var unsnapped by remember { mutableStateOf<Point?>(null) }
    // A saffron ring that spreads from a corner the moment it snaps onto the detected edge (idea board 22).
    val snapPulse = remember { Animatable(0f) }
    val pulseMotion = OsTheme.motion.animationsEnabled
    LaunchedEffect(snappedTo) {
        if (snappedTo != null && pulseMotion) {
            snapPulse.snapTo(0.001f)
            snapPulse.animateTo(1f, tween(SNAP_PULSE_MILLIS))
            snapPulse.snapTo(0f)
        }
    }

    // The gesture reads the quad as it is now rather than restarting when it changes. Keying the pointer input on the quad
    // restarted the gesture detector on the first move of every drag, which dropped the finger: a corner moved a few
    // pixels and stopped, and the corners could not be adjusted at all.
    val currentQuad by rememberUpdatedState(quad)
    val currentOnQuadChange by rememberUpdatedState(onQuadChange)
    // The detector's corners arrive after the gesture may have started (its search runs when the crop opens), so they are read
    // through the same state as the quad: keying the gesture on them would restart it mid-drag and drop the finger.
    val currentDetected by rememberUpdatedState(detectedQuad)
    // Decoding happens off the main thread and only when the path or the box changes.
    val longEdge = maxOf(boxSize.width, boxSize.height).roundToInt()
    val bitmap by produceState<Bitmap?>(initialValue = null, imagePath, longEdge) {
        if (longEdge <= 0) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { UprightBitmap.decodeFile(imagePath, maxEdge = longEdge) }.getOrNull()
        }
    }
    // The outline is laid over the picture as it is drawn, so the drawn picture sizes it. A page's stored size is its render's, the
    // shape of the crop and not of the photograph: fitted to that, the outline sat somewhere else on the picture than the crop kept.
    val viewport = remember(boxSize, bitmap) {
        CropViewport.fit(boxSize, bitmap?.width ?: 0, bitmap?.height ?: 0)
    }
    val contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_hint)

    // Corners without a pointer (A2-C04). TalkBack gets a custom action per corner and direction; a keyboard moves the chosen
    // corner with the arrow keys (Shift for a bigger step) and picks one with the numbers 1 to 4. Each move is announced
    // through a live region, the way the camera announces its guidance.
    val cornerNames = listOf(
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_corner_top_left),
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_corner_top_right),
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_corner_bottom_right),
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_corner_bottom_left),
    )
    val directionWords = listOf(
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_up),
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_down),
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_left),
        stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_right),
    )
    val moveActionFormat = stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_move_action)
    val movedFormat = stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_moved)
    val stuckFormat = stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_stuck)
    val selectedFormat = stringResource(app.openscanner.core.ui.R.string.os_core_ui_crop_selected)
    var keyCorner by remember { mutableStateOf(CropHandle.TOP_LEFT) }
    var focused by remember { mutableStateOf(false) }
    var announcement by remember { mutableStateOf<String?>(null) }

    // Moves [corner] by ([dx], [dy]) fractions of the picture, through the same rules a drag uses: a move the rules refuse
    // (a corner past its neighbour, a side too short, the edge of the picture) leaves the quad as it was, and says so.
    fun nudge(corner: CropHandle, dx: Float, dy: Float) {
        val before = currentQuad
        val after = CropEditor.nudgeCorner(before, corner, dx, dy)
        val name = cornerNames[CORNER_ORDER.indexOf(corner)]
        if (after == before) {
            val word = when {
                dy < 0f -> directionWords[0]
                dy > 0f -> directionWords[1]
                dx < 0f -> directionWords[2]
                else -> directionWords[3]
            }
            announcement = stuckFormat.format(name, word)
            return
        }
        currentOnQuadChange(after)
        val moved = focusOf(after, corner)
        announcement = movedFormat.format(
            name,
            (moved.x * 100f).roundToInt(),
            (moved.y * 100f).roundToInt(),
        )
    }
    // The actions read the quad and call the callback through the same state holders as a drag, so they stay valid after a
    // recomposition and need not be rebuilt on each drag event.
    val cornerActions = remember(cornerNames, directionWords, moveActionFormat) {
        CORNER_ORDER.flatMap { corner ->
            val name = cornerNames[CORNER_ORDER.indexOf(corner)]
            listOf(
                CustomAccessibilityAction(moveActionFormat.format(name, directionWords[0])) {
                    nudge(corner, 0f, -NUDGE_STEP)
                    true
                },
                CustomAccessibilityAction(moveActionFormat.format(name, directionWords[1])) {
                    nudge(corner, 0f, NUDGE_STEP)
                    true
                },
                CustomAccessibilityAction(moveActionFormat.format(name, directionWords[2])) {
                    nudge(corner, -NUDGE_STEP, 0f)
                    true
                },
                CustomAccessibilityAction(moveActionFormat.format(name, directionWords[3])) {
                    nudge(corner, NUDGE_STEP, 0f)
                    true
                },
            )
        }
    }
    val keyMoves: (KeyEvent) -> Boolean = { event ->
        if (event.type != KeyEventType.KeyDown) {
            false
        } else {
            val step = if (event.isShiftPressed) NUDGE_BIG_STEP else NUDGE_STEP
            val pick = CORNER_KEYS.indexOf(event.key)
            when {
                event.key == Key.DirectionUp -> {
                    nudge(keyCorner, 0f, -step)
                    true
                }

                event.key == Key.DirectionDown -> {
                    nudge(keyCorner, 0f, step)
                    true
                }

                event.key == Key.DirectionLeft -> {
                    nudge(keyCorner, -step, 0f)
                    true
                }

                event.key == Key.DirectionRight -> {
                    nudge(keyCorner, step, 0f)
                    true
                }

                pick >= 0 -> {
                    keyCorner = CORNER_ORDER[pick]
                    announcement = selectedFormat.format(cornerNames[pick])
                    true
                }

                else -> {
                    false
                }
            }
        }
    }

    // Read in composition: a Canvas draw lambda is not a composable scope.
    val scrimColor = OsTheme.colors.scrim
    val accentColor = OsTheme.colors.accent
    // The outline and the dimmed area around it are rebuilt only when the quad or the box changes. The snap pulse redraws the
    // Canvas every frame for 480 ms, and a boolean path operation on each of those frames is needless work.
    val outline = remember(quad, viewport) {
        Path().apply {
            val corners = quad.points.map { viewport.toScreen(it) }
            moveTo(corners[0].x, corners[0].y)
            corners.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
    }
    val outside = remember(outline, boxSize) {
        Path().apply {
            addRect(Rect(Offset.Zero, boxSize))
            op(this, outline, PathOperation.Difference)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .focusable()
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent(keyMoves)
            .semantics {
                this.contentDescription = contentDescription
                customActions = cornerActions
            }
            .pointerInput(viewport, handleTouchPx) {
                val snapFraction = snapRadiusPx / maxOf(1f, minOf(viewport.width, viewport.height))
                detectDragGestures(
                    onDragStart = { start ->
                        // The handle is chosen once, at the start of the gesture: re-deciding mid-drag would let a
                        // fast finger hand the crop to a different corner halfway through.
                        dragPosition = start
                        activeHandle = CropEditor.handleAt(currentQuad, start, viewport, handleTouchPx)
                        unsnapped = focusOf(currentQuad, activeHandle)
                    },
                    onDragEnd = {
                        activeHandle = CropHandle.NONE
                        snappedTo = null
                        unsnapped = null
                    },
                    onDragCancel = {
                        activeHandle = CropHandle.NONE
                        snappedTo = null
                        unsnapped = null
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
                                currentOnQuadChange(CropEditor.moveBody(currentQuad, dx, dy))
                            }

                            CropHandle.TOP, CropHandle.RIGHT, CropHandle.BOTTOM, CropHandle.LEFT -> {
                                currentOnQuadChange(CropEditor.moveEdge(currentQuad, activeHandle, dx, dy))
                            }

                            else -> {
                                // The corner moves by the finger's movement, as the edges and the body do. Moving it to the finger's
                                // absolute position made a corner grabbed off-centre jump by the grab offset on the first move.
                                val corner = unsnapped ?: focusOf(currentQuad, activeHandle)
                                val wanted = Point((corner.x + dx).coerceIn(0f, 1f), (corner.y + dy).coerceIn(0f, 1f))
                                unsnapped = wanted
                                val snapped = CropEditor.snapped(wanted, currentDetected?.points.orEmpty(), snapFraction)
                                if (snapped != wanted && snapped != snappedTo) haptics.perform(HapticCue.SNAP)
                                snappedTo = snapped.takeIf { it != wanted }
                                currentOnQuadChange(CropEditor.moveCorner(currentQuad, activeHandle, snapped))
                            }
                        }
                    },
                )
            },
    ) {
        bitmap?.let { decoded ->
            // Wrapped once per decoded picture, not on every recomposition, which a drag causes on every event.
            val imageBitmap = remember(decoded) { decoded.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Canvas(Modifier.fillMaxSize()) {
            // Nothing is drawn before the picture: there is no telling yet where its corners are.
            if (bitmap == null || viewport.width <= 1f || viewport.height <= 1f) return@Canvas
            val corners = quad.points.map { viewport.toScreen(it) }

            // Everything outside the quad is dimmed, so what will be kept is obvious.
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

            // The corner handles, drawn last so they sit over everything. The one under the finger fills with saffron.
            val held = heldCorner(activeHandle)
            corners.forEachIndexed { index, corner ->
                drawCircle(if (index == held) accentColor else Color.White, radius = handleRadius, center = corner)
                drawCircle(accentColor, radius = handleRadius, center = corner, style = Stroke(width = borderWidthPx))
            }
            // With the keyboard on the surface, the corner the arrow keys move gets a ring outside its handle.
            if (focused) {
                drawCircle(
                    accentColor,
                    radius = handleRadius * FOCUS_RING_SCALE,
                    center = corners[CORNER_ORDER.indexOf(keyCorner)],
                    style = Stroke(width = borderWidthPx),
                )
            }
            val pulse = snapPulse.value
            snappedTo?.let { point ->
                if (pulse > 0f) {
                    drawCircle(
                        color = accentColor.copy(alpha = 1f - pulse),
                        radius = handleRadius * (1f + 1.8f * pulse),
                        center = viewport.toScreen(point),
                        style = Stroke(width = borderWidthPx * (1.5f - pulse)),
                    )
                }
            }
        }

        // The system's back gesture starts at the side edges of the screen, and a page that fills the photograph puts two corners
        // there: a drag inward from such a corner was taken as Back, which left the crop editor and dropped the crop (R02-001).
        // A box the size of the grab area sits on each corner and keeps the edge's gesture off it (four boxes stay inside the
        // 200 dp an edge may exclude). The boxes take no touches, so the drag still reaches the surface.
        if (bitmap != null) {
            quad.points.forEach { point ->
                val centre = viewport.toScreen(point)
                Box(
                    Modifier
                        .offset { IntOffset((centre.x - handleTouchPx / 2f).roundToInt(), (centre.y - handleTouchPx / 2f).roundToInt()) }
                        .size(HANDLE_TOUCH_TARGET)
                        .systemGestureExclusion(),
                )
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
                snapped = snappedTo != null,
            )
        }

        // The result of the last move, read out by TalkBack: a live region with no size and no look, so a move is spoken.
        Box(
            Modifier
                .size(1.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    announcement?.let { this.contentDescription = it }
                },
        ) {}
    }
}

/** Which corner (0 top left, clockwise) the finger holds, or -1 for an edge, the body or nothing. */
private fun heldCorner(handle: CropHandle): Int = when (handle) {
    CropHandle.TOP_LEFT -> 0
    CropHandle.TOP_RIGHT -> 1
    CropHandle.BOTTOM_RIGHT -> 2
    CropHandle.BOTTOM_LEFT -> 3
    else -> -1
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
 * The magnifier (M1 1.5-07), as a glass lens (idea board 22).
 *
 * It sits opposite the finger: above and to the left, flipping below or to the right when that would leave the box, so
 * it is never under the thumb and never clipped. The picture inside is decoded from the file at full detail around
 * [focus], with a saffron crosshair at its centre where the handle is. It springs open when the drag starts, has a
 * bright rim with a highlight along its top like a real lens, and its crosshair centre fills when the corner has
 * snapped to the page's edge.
 */
@Composable
private fun CropLoupe(
    imagePath: String,
    viewport: CropViewport,
    boxSize: Size,
    focus: Point,
    sizePx: Float,
    fingerPx: Offset,
    snapped: Boolean = false,
) {
    val accent = OsTheme.colors.accent
    val motion = OsTheme.motion.animationsEnabled
    val open = remember { Animatable(if (motion) 0.55f else 1f) }
    LaunchedEffect(Unit) {
        if (motion) open.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 520f))
    }
    val region by produceState<UprightRegion?>(initialValue = null, imagePath) {
        // withContext returns nothing when the loupe leaves before the decoder has opened, so a decoder that did open is kept
        // here and closed in the finally: a native decoder holds a file descriptor and memory until it is recycled.
        val opened = AtomicReference<UprightRegion?>(null)
        try {
            withContext(Dispatchers.IO) { opened.set(UprightRegion.open(imagePath)) }
            value = opened.get()
        } finally {
            if (value !== opened.get()) opened.get()?.close()
        }
    }
    DisposableEffect(region) { onDispose { region?.close() } }

    // The area shown is `sizePx / MAGNIFICATION` of screen pixels, which is this fraction of the displayed picture. Clamped to
    // half the picture: a window wider than the picture would make the bounds below cross, and coerceIn throws on that.
    val halfWidth = ((sizePx / LOUPE_MAGNIFICATION / viewport.width) / 2f).coerceAtMost(0.5f)
    val halfHeight = ((sizePx / LOUPE_MAGNIFICATION / viewport.height) / 2f).coerceAtMost(0.5f)
    // The window is kept inside the picture, so near an edge it is not centred on the handle: the crosshair is drawn where the
    // handle is in the window. Drawn at the lens's centre, it pointed up to half a lens away from a corner on the picture's edge
    // (a page that fills the photograph, Full, Expand), and the person lined the corner up on the wrong spot (R02-002).
    val window = loupeWindow(focus, halfWidth, halfHeight)
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(region, focus) {
        val source = region ?: return@LaunchedEffect
        // Each drag event cancels the one before. A cancelled request that has not started is skipped by the single-slot decoder,
        // so the picture shown is the latest focus, not a queue of stale ones (a region decode cannot be stopped once begun).
        picture = withContext(loupeDecodes) {
            source.decode(
                left = window.left,
                top = window.top,
                right = window.right,
                bottom = window.bottom,
                // The lens's own size: at half of it the decoder sampled the region down by two and the lens enlarged it again,
                // so the corner it exists to show was soft.
                targetPx = sizePx.roundToInt(),
            )
        }
    }

    val gap = sizePx * LOUPE_GAP
    val x = if (fingerPx.x - sizePx - gap >= 0f) fingerPx.x - sizePx - gap / 2 else fingerPx.x + gap / 2
    val y = if (fingerPx.y - sizePx - gap >= 0f) fingerPx.y - sizePx - gap else fingerPx.y + gap
    val label = stringResource(app.openscanner.core.ui.R.string.os_core_ui_cd_loupe)
    Box(
        Modifier
            .offset {
                // A box smaller than the lens (a split screen on its side) gave coerceIn an empty range, which throws: the
                // first drag of a corner ended the app. The lens then sits at the box's start.
                IntOffset(
                    x.coerceIn(0f, (boxSize.width - sizePx).coerceAtLeast(0f)).roundToInt(),
                    y.coerceIn(0f, (boxSize.height - sizePx).coerceAtLeast(0f)).roundToInt(),
                )
            }
            .size(with(LocalDensity.current) { sizePx.toDp() })
            .graphicsLayer {
                scaleX = open.value
                scaleY = open.value
                alpha = ((open.value - 0.55f) / 0.45f).coerceIn(0f, 1f)
                shadowElevation = 18.dp.toPx()
                shape = CircleShape
                clip = true
            }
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
            val radius = size.minDimension / 2f
            val lensCentre = Offset(size.width / 2f, size.height / 2f)
            // The handle's place in the window, which is the lens's centre except near the picture's edges.
            val c = Offset(window.crossX * size.width, window.crossY * size.height)
            // The lens: darker towards its rim, as curved glass is.
            drawCircle(
                Brush.radialGradient(
                    0.62f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.28f),
                    center = lensCentre,
                    radius = radius,
                ),
                radius = radius,
            )
            // The highlight along the top-left of the rim, where the light catches it.
            drawArc(
                brush = Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.75f), Color.White.copy(alpha = 0f)),
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.7f, size.height * 0.7f),
                ),
                startAngle = 190f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(6f, 6f),
                size = Size(size.width - 12f, size.height - 12f),
                style = Stroke(width = 5f, cap = StrokeCap.Round),
            )
            drawCircle(Color.White, radius = radius - 1.5f, style = Stroke(width = 3f))
            // The crosshair: a white keyline under saffron, so it reads on dark and light paper alike.
            val cross = CROSS * 1.4f
            listOf(Offset(cross, 0f), Offset(0f, cross)).forEach { arm ->
                drawLine(Color.White, c - arm, c + arm, strokeWidth = 4.5f, cap = StrokeCap.Round)
                drawLine(accent, c - arm, c + arm, strokeWidth = 2.2f, cap = StrokeCap.Round)
            }
            drawCircle(if (snapped) accent else Color.White, radius = 4.5f, center = c)
            drawCircle(accent, radius = 4.5f, center = c, style = Stroke(width = 1.5f))
        }
    }
}

/**
 * The part of the picture the loupe shows, as fractions of the upright picture ([left] to [bottom]), and where the handle is in it
 * ([crossX], [crossY], 0 to 1 across the lens).
 */
internal data class LoupeWindow(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val crossX: Float,
    val crossY: Float,
)

/**
 * The window of [halfWidth] by [halfHeight] (fractions of the picture, each at most a half) around [focus], kept inside the picture.
 * Near an edge the window stops at it, and the handle is off the window's centre by as much as the window was held back.
 */
internal fun loupeWindow(focus: Point, halfWidth: Float, halfHeight: Float): LoupeWindow {
    val width = (2f * halfWidth).coerceIn(0f, 1f)
    val height = (2f * halfHeight).coerceIn(0f, 1f)
    val left = (focus.x - halfWidth).coerceIn(0f, 1f - width)
    val top = (focus.y - halfHeight).coerceIn(0f, 1f - height)
    return LoupeWindow(
        left = left,
        top = top,
        right = left + width,
        bottom = top + height,
        crossX = if (width > 0f) ((focus.x - left) / width).coerceIn(0f, 1f) else 0.5f,
        crossY = if (height > 0f) ((focus.y - top) / height).coerceIn(0f, 1f) else 0.5f,
    )
}

/** One thread for the loupe's region decodes: a decode that has begun runs to its end, so the next one waits behind it. */
private val loupeDecodes = Dispatchers.IO.limitedParallelism(1)

// The grab area is the app's 48 dp touch floor (FR-UX-009), not the 44 dp it was: a corner is picked up from a finger's width away.
private val HANDLE_TOUCH_TARGET = 48.dp
private val HANDLE_RADIUS = 9.dp
private val LOUPE_SIZE = 112.dp
private val SNAP_RADIUS = 12.dp
private const val LOUPE_MAGNIFICATION = 2.5f
private const val LOUPE_GAP = 0.25f
private const val CROSS = 12f
private const val SNAP_PULSE_MILLIS = 480
private const val EDGE_HANDLE_HALF = 1.6f
private const val HINT_SCALE = 0.5f
private const val HINT_ALPHA = 0.55f
private const val SCRIM_ALPHA = 0.55f
private const val GUIDE_ALPHA = 0.35f
private const val FOCUS_RING_SCALE = 1.9f

/** A corner's place in the quad: top left, top right, bottom right, bottom left (the order [Quad.points] uses). */
private val CORNER_ORDER = listOf(CropHandle.TOP_LEFT, CropHandle.TOP_RIGHT, CropHandle.BOTTOM_RIGHT, CropHandle.BOTTOM_LEFT)

/** The number keys that pick a corner, in [CORNER_ORDER]. */
private val CORNER_KEYS = listOf(Key.One, Key.Two, Key.Three, Key.Four)

/** One arrow-key press moves a corner by 1 % of the picture, and with Shift by 5 %. */
private const val NUDGE_STEP = 0.01f
private const val NUDGE_BIG_STEP = 0.05f
