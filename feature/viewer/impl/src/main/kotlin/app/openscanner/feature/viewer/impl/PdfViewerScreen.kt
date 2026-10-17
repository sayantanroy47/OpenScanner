// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.core.ui.viewer.ViewerPageOverlay
import app.openscanner.core.ui.viewer.ViewerPageSize
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * One PDF document, read in the viewer (M3 3.1, FR-VWR-001 to FR-VWR-004).
 *
 * The ViewModel holds what the viewer is doing; this composes it. [PdfViewerContent] is the same screen given its state, so a
 * screenshot can show any state without a document.
 */
@Composable
fun PdfViewerScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    overlays: List<ViewerPageOverlay> = emptyList(),
) {
    val viewModel = osAssistedViewModel<PdfViewerViewModel>(
        extras = extrasOf(documentId),
        key = "pdf-viewer-${documentId.value}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val images by viewModel.images.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    PdfViewerContent(
        state = state,
        images = images,
        onAction = viewModel::onAction,
        onBack = onBack,
        onOpenExternal = { uri -> uriHandler.openUri(uri) },
        modifier = modifier,
        documentId = documentId,
        overlays = overlays,
    )
}

private fun extrasOf(documentId: DocumentId): CreationExtras = MutableCreationExtras().apply {
    set(PdfViewerViewModel.DOCUMENT_ID, documentId)
}

/**
 * The viewer's screen given its state: the pages, the glass chrome, the panels and the questions it may ask.
 *
 * [overlays] are layers drawn over the pages for [documentId] (M3 3.4 placed signatures). They sit above the pages and below the
 * chrome, so a screenshot without any overlays is the plain viewer.
 */
@Composable
fun PdfViewerContent(
    state: PdfViewerState,
    images: Map<TileKey, Bitmap>,
    onAction: (PdfViewerAction) -> Unit,
    onBack: () -> Unit,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
    documentId: DocumentId? = null,
    overlays: List<ViewerPageOverlay> = emptyList(),
) {
    val glass = rememberGlassState()
    Box(modifier = modifier.fillMaxSize().background(OsTheme.colors.background)) {
        val failure = state.failure
        if (failure != null) {
            FailureMessage(failure = failure, onBack = onBack)
        } else if (!state.loading) {
            PagesCanvas(
                state = state,
                images = images,
                onAction = onAction,
                glass = glass,
                modifier = Modifier.fillMaxSize(),
            )
            if (documentId != null && overlays.isNotEmpty()) {
                PageOverlays(documentId = documentId, state = state, overlays = overlays, glass = glass)
            }
            ChromeTop(
                state = state,
                onBack = onBack,
                onAction = onAction,
                glass = glass,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            ChromeBottom(
                state = state,
                onAction = onAction,
                glass = glass,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
            PanelHost(state = state, images = images, onAction = onAction, glass = glass)
        }
        ExternalLinkQuestion(
            uri = state.externalLink,
            glass = glass,
            onOpen = { uri ->
                onOpenExternal(uri)
                onAction(PdfViewerAction.ExternalLinkClosed)
            },
            onCancel = { onAction(PdfViewerAction.ExternalLinkClosed) },
        )
    }
}

/**
 * The pages, drawn from the tiles the ViewModel holds, with the gestures that move and zoom them.
 *
 * Each gesture is handed to the ViewModel as it happens, so the drawing is always of the latest state. A fling carries on after
 * the finger lifts, decelerating, and a new touch stops it.
 */
@Composable
private fun PagesCanvas(
    state: PdfViewerState,
    images: Map<TileKey, Bitmap>,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val latest by rememberUpdatedState(state)
    val scope = rememberCoroutineScope()
    val paper = OsTheme.colors.surfaceRaised
    val accent = OsTheme.colors.accent
    val description = stringResource(ViewerR.string.os_feature_viewer_impl_pages_description)
    Canvas(
        modifier = modifier
            .glassSource(glass)
            .onSizeChanged { onAction(PdfViewerAction.Viewport(it.width.toFloat(), it.height.toFloat())) }
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onAction(PdfViewerAction.Tap(it.x, it.y)) },
                    onDoubleTap = { onAction(PdfViewerAction.DoubleTap(it.x, it.y)) },
                )
            }
            .pointerInput(Unit) {
                val fling = FlingState()
                detectViewerGestures(
                    onGestureStart = { fling.stop() },
                    onMove = { centroid, pan, zoom ->
                        if (zoom != 1f) onAction(PdfViewerAction.Zoom(latest.zoom * zoom, centroid.x, centroid.y))
                        // The finger moves the content with it, so the scroll moves the other way.
                        onAction(PdfViewerAction.Moved(dx = -pan.x, dy = -pan.y))
                    },
                    onRelease = { velocity ->
                        fling.start(scope, velocity) { delta ->
                            onAction(PdfViewerAction.Moved(dx = -delta.x, dy = -delta.y))
                        }
                    },
                )
            },
    ) {
        val layout = state.layout ?: return@Canvas
        val scroll = state.scroll
        val viewportWidth = size.width
        val viewportHeight = size.height
        val sizeOf = { page: Int -> state.sizes[page] ?: state.sizes[0] ?: PdfSize(FALLBACK_WIDTH, FALLBACK_HEIGHT) }
        val held = images.keys
        val hits = if (state.search.open) state.search.hits else emptyList()
        val activeHit = state.search.active
        val scale = layout.pixelsPerPoint
        for (frame in layout.framesIn(scroll.x, scroll.y, scroll.x + viewportWidth, scroll.y + viewportHeight)) {
            drawRect(
                color = paper,
                topLeft = Offset(frame.left - scroll.x, frame.top - scroll.y),
                size = Size(frame.width, frame.height),
            )
            for (piece in ViewerPlan.pieces(layout, sizeOf, frame, scroll, viewportWidth, viewportHeight, held)) {
                val bitmap = images[piece.source] ?: continue
                drawImage(
                    image = bitmap.asImageBitmap(),
                    srcOffset = IntOffset(piece.src.left.roundToInt(), piece.src.top.roundToInt()),
                    srcSize = IntSize(
                        (piece.src.right - piece.src.left).roundToInt().coerceAtLeast(1),
                        (piece.src.bottom - piece.src.top).roundToInt().coerceAtLeast(1),
                    ),
                    dstOffset = IntOffset(
                        (piece.dst.left - scroll.x).roundToInt(),
                        (piece.dst.top - scroll.y).roundToInt(),
                    ),
                    dstSize = IntSize(
                        (piece.dst.right - piece.dst.left).roundToInt().coerceAtLeast(1),
                        (piece.dst.bottom - piece.dst.top).roundToInt().coerceAtLeast(1),
                    ),
                )
            }
            for ((index, hit) in hits.withIndex()) {
                if (hit.page != frame.page) continue
                val color = if (index == activeHit) accent.copy(alpha = ACTIVE_HIT_ALPHA) else accent.copy(alpha = HIT_ALPHA)
                for (rect in hit.rects) {
                    drawRect(
                        color = color,
                        topLeft = Offset(
                            frame.left + rect.left * scale - scroll.x,
                            frame.top + rect.top * scale - scroll.y,
                        ),
                        size = Size(rect.width * scale, rect.height * scale),
                    )
                }
            }
        }
    }
}

/**
 * The contributed page layers, given what the viewer shows right now: the zoom, the scroll and where each page is laid out. A
 * layer is recomposed only when that changes, so a drawn signature follows the page as it scrolls and zooms.
 */
@Composable
private fun PageOverlays(
    documentId: DocumentId,
    state: PdfViewerState,
    overlays: List<ViewerPageOverlay>,
    glass: GlassState,
) {
    val layout = state.layout ?: return
    val scroll = state.scroll
    val sizes = state.sizes
    val context = remember(documentId, layout, scroll, sizes, state.pageCount, state.currentPage, glass) {
        ViewerOverlayContext(
            documentId = documentId,
            pageCount = state.pageCount,
            currentPage = state.currentPage,
            pixelsPerPoint = layout.pixelsPerPoint,
            glass = glass,
            origins = { page ->
                layout.frames.getOrNull(page)?.let { Offset(it.left - scroll.x, it.top - scroll.y) }
            },
            sizes = { page -> sizes[page]?.let { ViewerPageSize(it.width, it.height) } },
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        overlays.forEach { overlay -> overlay.Overlay(context = context, modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * Reads one gesture from the first touch to the last finger up: pinches zoom about their centre, drags pan, and the velocity at
 * release is handed on for the fling. Movement is consumed so nothing else takes it.
 */
private suspend fun PointerInputScope.detectViewerGestures(
    onGestureStart: () -> Unit,
    onMove: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onRelease: (velocity: Offset) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        onGestureStart()
        val tracker = VelocityTracker()
        var pressed: Boolean
        do {
            val event = awaitPointerEvent()
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            if (zoom != 1f || pan != Offset.Zero) {
                onMove(event.calculateCentroid(useCurrent = true), pan, zoom)
            }
            event.changes.forEach { change ->
                tracker.addPosition(change.uptimeMillis, change.position)
                if (change.positionChanged()) change.consume()
            }
            pressed = event.changes.any { it.pressed }
        } while (pressed)
        val velocity = tracker.calculateVelocity()
        onRelease(Offset(velocity.x, velocity.y))
    }
}

/** Keeps a fling running after the finger lifts; the next touch stops it. */
private class FlingState {
    private var job: Job? = null

    /** Each axis decays on its own; [onDelta] is told how far each one moved, one axis at a time, in the order they report. */
    fun start(scope: CoroutineScope, velocity: Offset, onDelta: (Offset) -> Unit) {
        job?.cancel()
        if (velocity.getDistance() < MIN_FLING_PX_PER_SECOND) return
        job = scope.launch {
            coroutineScope {
                launch { decay(velocity.x) { onDelta(Offset(it, 0f)) } }
                launch { decay(velocity.y) { onDelta(Offset(0f, it)) } }
            }
        }
    }

    /** Reports how far one axis moves while its velocity decays, as the change since the last report. */
    private suspend fun decay(initialVelocity: Float, onDelta: (Float) -> Unit) {
        if (initialVelocity == 0f) return
        val animation = Animatable(0f)
        var last = 0f
        animation.animateDecay(initialVelocity, exponentialDecay()) {
            val delta = value - last
            last = value
            onDelta(delta)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

@Composable
private fun FailureMessage(failure: ViewerFailure, onBack: () -> Unit) {
    val message = when (failure) {
        ViewerFailure.NOT_FOUND -> stringResource(ViewerR.string.os_feature_viewer_impl_failure_missing)
        ViewerFailure.PASSWORD -> stringResource(ViewerR.string.os_feature_viewer_impl_failure_password)
        ViewerFailure.UNREADABLE -> stringResource(ViewerR.string.os_feature_viewer_impl_failure_unreadable)
        ViewerFailure.NO_PAGES -> stringResource(ViewerR.string.os_feature_viewer_impl_failure_no_pages)
    }
    OsEmptyState(
        title = stringResource(ViewerR.string.os_feature_viewer_impl_failure_title),
        message = message,
        icon = OsIcons.Warning,
        modifier = Modifier.fillMaxSize().padding(horizontal = SCREEN_GUTTER),
        action = {
            OsSecondaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_back),
                onClick = onBack,
            )
        },
    )
}

private val SCREEN_GUTTER = 16.dp
private const val FALLBACK_WIDTH = 612f
private const val FALLBACK_HEIGHT = 792f
private const val HIT_ALPHA = 0.28f
private const val ACTIVE_HIT_ALPHA = 0.6f
private const val MIN_FLING_PX_PER_SECOND = 120f
