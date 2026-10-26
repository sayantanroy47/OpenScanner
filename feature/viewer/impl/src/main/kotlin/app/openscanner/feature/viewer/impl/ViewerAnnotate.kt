// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.feature.viewer.impl.R as ViewerR
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Maps a pointer to the page it is on and where, in page points. Null when it is not over a page. A trimmed page is laid out from the
 * corner of its content box, so that corner is added back: the point is then in the page's own points, as the annotations are.
 */
private fun pageHit(state: PdfViewerState, x: Float, y: Float): Pair<Int, PdfPoint>? {
    val layout = state.layout ?: return null
    val contentX = x + state.scroll.x
    val contentY = y + state.scroll.y
    val frame = layout.frameAt(contentX, contentY) ?: return null
    val scale = layout.pixelsPerPoint
    val crop = state.cropOf(frame.page)
    return frame.page to PdfPoint(
        (contentX - frame.left) / scale + (crop?.left ?: 0f),
        (contentY - frame.top) / scale + (crop?.top ?: 0f),
    )
}

/**
 * Where a screen point is on [page], in page points, even when it is off the page: a shape can be dragged past its edge. The crop
 * origin is added back for a trimmed page, as [pageHit] does.
 */
private fun pointOn(state: PdfViewerState, page: Int, x: Float, y: Float): PdfPoint? {
    val layout = state.layout ?: return null
    val frame = frameOf(state, page) ?: return null
    val scale = layout.pixelsPerPoint
    val crop = state.cropOf(page)
    return PdfPoint(
        (x + state.scroll.x - frame.left) / scale + (crop?.left ?: 0f),
        (y + state.scroll.y - frame.top) / scale + (crop?.top ?: 0f),
    )
}

/** The on-screen frame of [page] while it is in view, or null when it is not. */
private fun frameOf(state: PdfViewerState, page: Int): PageFrame? {
    val layout = state.layout ?: return null
    val scroll = state.scroll
    return layout.framesIn(scroll.x, scroll.y, scroll.x + state.viewportWidth, scroll.y + state.viewportHeight)
        .firstOrNull { it.page == page }
}

/** A page point on the screen, for the frame [frame]. */
private fun screenOf(state: PdfViewerState, frame: PageFrame, point: PdfPoint): Offset {
    val scale = state.layout?.pixelsPerPoint ?: 1f
    return Offset(frame.left + point.x * scale - state.scroll.x, frame.top + point.y * scale - state.scroll.y)
}

/** Whether a pointer of [type] draws: a stylus always does; a finger only when the person has chosen to draw with it. */
internal fun drawsWith(type: PointerType, fingerDraws: Boolean): Boolean = type != PointerType.Touch || fingerDraws

/**
 * The layer annotate mode draws on and takes its pointer input from (M3 3.3, FR-ANN-002): the gesture in progress, the selection
 * and its handle, and the press, drag and release it sends to the session. A finger scrolls the pages unless the person has
 * chosen to draw with it; a stylus always draws. The annotations already on the pages are drawn by the page itself.
 */
@Composable
internal fun AnnotateOverlay(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latest by rememberUpdatedState(state)
    val ui = state.annotate
    val description = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_area)
    val wet = remember { WetInkLayer() }
    val accent = OsTheme.colors.accent
    Box(modifier = modifier.fillMaxSize()) {
        WetInkSurface(layer = wet, modifier = Modifier.fillMaxSize())
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(ui.active, ui.fingerDraws) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!latest.annotate.active || !drawsWith(down.type, latest.annotate.fingerDraws)) {
                            return@awaitEachGesture
                        }
                        val (page, first) = pageHit(latest, down.position.x, down.position.y) ?: return@awaitEachGesture
                        down.consume()
                        val stylus = down.type != PointerType.Touch
                        onAction(PdfViewerAction.Annotate(AnnotateAction.Press(page, first, down.pressure, stylus)))
                        // A freehand stroke is drawn on the front buffer as the pen moves, when the device has one.
                        val wetStyle = if (wet.active && latest.annotate.tool.gesture == AnnotateGesture.FREEHAND) {
                            wetStyleOf(latest.annotate, latest, stylus)
                        } else {
                            null
                        }
                        var previous = down.position
                        var last = first
                        // The pressures the stroke has had so far, averaged as the stored stroke's are when it is released.
                        var pressureSum = down.pressure
                        var pressureCount = 1
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.positionChanged() || change.historical.isNotEmpty()) {
                                for (past in change.historical) {
                                    pointOn(latest, page, past.position.x, past.position.y)?.let {
                                        pressureSum += change.pressure
                                        pressureCount++
                                        val mean = pressureSum / pressureCount
                                        if (wetStyle != null) wet.draw(wetStyle.segment(previous, past.position, mean))
                                        previous = past.position
                                        onAction(PdfViewerAction.Annotate(AnnotateAction.Drag(page, it, change.pressure)))
                                    }
                                }
                                pointOn(latest, page, change.position.x, change.position.y)?.let {
                                    last = it
                                    pressureSum += change.pressure
                                    pressureCount++
                                    val mean = pressureSum / pressureCount
                                    if (wetStyle != null) wet.draw(wetStyle.segment(previous, change.position, mean))
                                    previous = change.position
                                    onAction(PdfViewerAction.Annotate(AnnotateAction.Drag(page, it, change.pressure)))
                                }
                            }
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (wetStyle != null) wet.clear()
                        onAction(PdfViewerAction.Annotate(AnnotateAction.Release(page, last)))
                    }
                },
        ) {
        val layout = latest.layout ?: return@Canvas
        if (!latest.annotate.active) return@Canvas
        val annotate = latest.annotate
        val scale = layout.pixelsPerPoint
        // The gesture in progress, or the one just released while the page is drawn again from the file.
        val draft = annotate.draft ?: annotate.settling
        val selection = annotate.selection
        val inkOnWet = wet.active && annotate.draft is AnnotateDraft.Ink

        if (draft != null && !inkOnWet) drawDraft(latest, draft, scale)

        if (selection != null && draft !is AnnotateDraft.Moving && draft !is AnnotateDraft.Resizing) {
            val frame = frameOf(latest, selection.page)
            if (frame != null) {
                val box = AnnotateGeometry.boundsOf(selection)
                drawOutline(latest, frame, box, accent)
                if (selection.kind in AnnotateTool.RESIZABLE_KINDS) drawHandle(latest, frame, selection.rect, accent)
            }
        }
        if (draft is AnnotateDraft.Moving) {
            val frame = frameOf(latest, draft.page)
            if (frame != null) {
                val box = AnnotateGeometry.boundsOf(draft.annotation)
                val moved = PdfRect(box.left + draft.dx, box.top + draft.dy, box.right + draft.dx, box.bottom + draft.dy)
                drawOutline(latest, frame, moved, accent)
            }
        }
        if (draft is AnnotateDraft.Resizing) {
            val frame = frameOf(latest, draft.page)
            if (frame != null) {
                drawOutline(latest, frame, draft.rect, accent)
                drawHandle(latest, frame, draft.rect, accent)
            }
        }
        }
    }
}

/**
 * What a wet segment is drawn with: the colour and opacity as ARGB, and the chosen width in screen pixels. The width a
 * segment is drawn at follows the pressure of the stroke so far, as the stored stroke's width does, so the stroke does not
 * change width when it is released.
 */
private class WetStyle(val argb: Int, val chosenPx: Float, val stylus: Boolean) {
    fun segment(from: Offset, to: Offset, meanPressure: Float): WetSegment =
        WetSegment(from.x, from.y, to.x, to.y, argb, penWidth(chosenPx, meanPressure, stylus))
}

/** The wet style of the stroke about to be drawn, or null when the layout is not ready. The highlighter is never thinner than its minimum. */
private fun wetStyleOf(annotate: AnnotateUi, state: PdfViewerState, stylus: Boolean): WetStyle? {
    val scale = state.layout?.pixelsPerPoint ?: return null
    val points = if (annotate.tool == AnnotateTool.HIGHLIGHTER) {
        max(annotate.width, AnnotateTool.HIGHLIGHTER_MIN_WIDTH)
    } else {
        annotate.width
    }
    return WetStyle(argbOf(annotate.color, annotate.opacity), points * scale, stylus)
}

private fun DrawScope.drawDraft(state: PdfViewerState, draft: AnnotateDraft, scale: Float) {
    val frame = frameOf(state, draft.page) ?: return
    when (draft) {
        is AnnotateDraft.Ink -> {
            if (draft.points.size < 2) return
            val path = Path()
            draft.points.forEachIndexed { index, point ->
                val at = screenOf(state, frame, point)
                if (index == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
            }
            drawPath(
                path = path,
                color = state.annotate.color.toColor().copy(alpha = draft.opacity),
                style = Stroke(width = draft.width * scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        is AnnotateDraft.Shape -> drawShape(state, frame, draft, scale)
        is AnnotateDraft.Markup -> {
            val color = state.annotate.color.toColor()
            draft.quads.forEach { quad -> drawMarkup(state, frame, draft.kind, quad, color) }
        }
        is AnnotateDraft.Poly -> drawPoly(state, frame, draft, scale)
        is AnnotateDraft.Moving, is AnnotateDraft.Resizing -> Unit
    }
}

/** A polyline or polygon as it is built: its sides through the vertices, a side back to the first for a polygon, and a dot at each vertex. */
private fun DrawScope.drawPoly(state: PdfViewerState, frame: PageFrame, draft: AnnotateDraft.Poly, scale: Float) {
    val color = state.annotate.color.toColor()
    val width = state.annotate.width * scale
    val points = draft.vertices.map { screenOf(state, frame, it) }
    if (points.size >= 2) {
        val path = Path()
        points.forEachIndexed { index, at -> if (index == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y) }
        if (draft.kind == AnnotationKind.POLYGON && points.size >= 3) path.close()
        drawPath(path = path, color = color, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    points.forEach { drawCircle(color = color, radius = VERTEX_RADIUS_PX, center = it) }
}

private fun DrawScope.drawShape(
    state: PdfViewerState,
    frame: PageFrame,
    draft: AnnotateDraft.Shape,
    scale: Float,
) {
    val color = state.annotate.color.toColor()
    val width = state.annotate.width * scale
    val dash = dashOf(state.annotate, width)
    val from = screenOf(state, frame, draft.from)
    val to = screenOf(state, frame, draft.to)
    when (draft.kind) {
        AnnotationKind.RECTANGLE -> {
            val left = minOf(from.x, to.x)
            val top = minOf(from.y, to.y)
            drawRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(kotlin.math.abs(to.x - from.x), kotlin.math.abs(to.y - from.y)),
                style = Stroke(width = width, pathEffect = dash),
            )
        }
        AnnotationKind.ELLIPSE -> {
            val left = minOf(from.x, to.x)
            val top = minOf(from.y, to.y)
            drawOval(
                color = color,
                topLeft = Offset(left, top),
                size = Size(kotlin.math.abs(to.x - from.x), kotlin.math.abs(to.y - from.y)),
                style = Stroke(width = width, pathEffect = dash),
            )
        }
        AnnotationKind.LINE -> {
            drawLine(color = color, start = from, end = to, strokeWidth = width, cap = StrokeCap.Round, pathEffect = dash)
            // The ends are the ones the line is written with, so the preview shows what is saved: the finish at the tip,
            // the start at the other end.
            if (state.annotate.lineEnd == PdfLineEnding.OPEN_ARROW) drawArrowHead(from, to, color, width)
            if (state.annotate.lineStart == PdfLineEnding.OPEN_ARROW) drawArrowHead(to, from, color, width)
        }
        AnnotationKind.FREE_TEXT -> {
            val left = minOf(from.x, to.x)
            val top = minOf(from.y, to.y)
            drawRect(
                color = color.copy(alpha = TEXT_BOX_ALPHA),
                topLeft = Offset(left, top),
                size = Size(kotlin.math.abs(to.x - from.x), kotlin.math.abs(to.y - from.y)),
                style = Stroke(width = DRAFT_STROKE_PX),
            )
        }
        else -> Unit
    }
}

/** The dash a chosen dashed border is drawn with, in screen pixels, or null for a solid one. It scales with the width. */
private fun dashOf(annotate: AnnotateUi, width: Float): PathEffect? {
    if (!annotate.dashed) return null
    val unit = width.coerceAtLeast(1f) * DASH_PER_WIDTH
    return PathEffect.dashPathEffect(floatArrayOf(unit, unit))
}

/** The two short strokes that make an arrow's head at [to], pointing away from [from]. */
private fun DrawScope.drawArrowHead(from: Offset, to: Offset, color: Color, width: Float) {
    val dx = to.x - from.x
    val dy = to.y - from.y
    val length = sqrt(dx * dx + dy * dy)
    if (length <= 0f) return
    val ux = dx / length
    val uy = dy / length
    for (sign in listOf(1f, -1f)) {
        val angle = ARROW_HEAD_ANGLE * sign
        val rx = ux * cos(angle) - uy * sin(angle)
        val ry = ux * sin(angle) + uy * cos(angle)
        val end = Offset(to.x - rx * ARROW_HEAD_PX, to.y - ry * ARROW_HEAD_PX)
        drawLine(color = color, start = to, end = end, strokeWidth = width, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawMarkup(
    state: PdfViewerState,
    frame: PageFrame,
    kind: AnnotationKind,
    quad: PdfQuad,
    color: Color,
) {
    val ul = screenOf(state, frame, quad.upperLeft)
    val ur = screenOf(state, frame, quad.upperRight)
    val ll = screenOf(state, frame, quad.lowerLeft)
    val lr = screenOf(state, frame, quad.lowerRight)
    val height = ll.y - ul.y
    when (kind) {
        AnnotationKind.HIGHLIGHT -> {
            val path = Path().apply {
                moveTo(ul.x, ul.y)
                lineTo(ur.x, ur.y)
                lineTo(lr.x, lr.y)
                lineTo(ll.x, ll.y)
                close()
            }
            drawPath(path = path, color = color.copy(alpha = HIGHLIGHT_ALPHA))
        }
        AnnotationKind.UNDERLINE -> drawLine(color, ll, lr, strokeWidth = DRAFT_STROKE_PX)
        AnnotationKind.STRIKE_OUT -> {
            val mid = Offset((ll.x + ul.x) / 2f, (ll.y + ul.y) / 2f)
            val midRight = Offset((lr.x + ur.x) / 2f, (lr.y + ur.y) / 2f)
            drawLine(color, mid, midRight, strokeWidth = DRAFT_STROKE_PX)
        }
        AnnotationKind.SQUIGGLY -> {
            val step = (height / 4f).coerceAtLeast(2f)
            val path = Path()
            var x = ll.x
            var up = true
            path.moveTo(ll.x, ll.y)
            while (x < lr.x) {
                x = (x + step).coerceAtMost(lr.x)
                path.lineTo(x, if (up) ll.y - step else ll.y)
                up = !up
            }
            drawPath(path = path, color = color, style = Stroke(width = DRAFT_STROKE_PX))
        }
        else -> Unit
    }
}

private fun DrawScope.drawOutline(
    state: PdfViewerState,
    frame: PageFrame,
    box: PdfRect,
    accent: Color,
) {
    val topLeft = screenOf(state, frame, PdfPoint(box.left, box.top))
    val bottomRight = screenOf(state, frame, PdfPoint(box.right, box.bottom))
    drawRect(
        color = accent,
        topLeft = topLeft,
        size = Size(bottomRight.x - topLeft.x, bottomRight.y - topLeft.y),
        style = Stroke(width = SELECTION_STROKE_PX),
    )
}

private fun DrawScope.drawHandle(
    state: PdfViewerState,
    frame: PageFrame,
    rect: PdfRect,
    accent: Color,
) {
    val corner = screenOf(state, frame, PdfPoint(rect.right, rect.bottom))
    drawCircle(color = accent, radius = HANDLE_RADIUS_PX, center = corner)
}

/** A colour as Compose draws it. */
internal fun PdfColor.toColor(): Color = Color(red = red, green = green, blue = blue)

/** The toolbar of annotate mode, at the foot of the viewer: the tools, the style, and the undo, delete, list and done controls. */
@Composable
internal fun AnnotateToolbar(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
    onPickImage: () -> Unit = {},
) {
    val ui = state.annotate
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            // The rows above the controls scroll within a limited height, so the bar stays usable on a small phone.
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = TOOLBAR_SCROLL_MAX).verticalScroll(rememberScrollState())) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (tool in AnnotateTool.entries) {
                    OsChip(
                        text = stringResource(toolLabel(tool)),
                        selected = ui.tool == tool,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SelectTool(tool))) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_finger),
                    selected = ui.fingerDraws,
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.ToggleFingerDraws)) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ui.recent.colors.forEachIndexed { index, color ->
                    ColourSwatch(
                        color = color,
                        selected = color == ui.color,
                        index = index + 1,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetColor(color))) },
                    )
                }
                ui.recent.widths.forEach { width ->
                    WidthDot(
                        width = width,
                        selected = width == ui.width,
                        label = stringResource(widthLabel(width)),
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetWidth(width))) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OPACITY_STEPS.forEach { value ->
                    OsChip(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_opacity, (value * 100).toInt()),
                        selected = abs(ui.opacity - value) < OPACITY_EPSILON,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetOpacity(value))) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }
            if (showsLineEnds(ui.tool, ui.selection?.kind)) {
                AnnotateLineEndRows(lineStart = ui.lineStart, lineEnd = ui.lineEnd, onAction = onAction)
            }
            if (showsDashed(ui.tool, ui.selection?.kind)) {
                AnnotateDashedChip(dashed = ui.dashed, onAction = onAction)
            }
            if (ui.tool.isClosedShape) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OsChip(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_no_fill),
                        selected = ui.fill == null,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetFill(null))) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    ui.recent.colors.forEachIndexed { index, color ->
                        ColourSwatch(
                            color = color,
                            selected = color == ui.fill,
                            index = index + 1,
                            onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetFill(color))) },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsIconButton(
                    icon = OsIcons.Pin,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_save_favourite),
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SaveFavourite)) },
                )
                ui.recent.favourites.forEachIndexed { index, preset ->
                    OsChip(
                        text = stringResource(toolLabel(preset.tool)),
                        selected = false,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.UseFavourite(index))) },
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    OsIconButton(
                        icon = OsIcons.Remove,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_remove_favourite, index + 1),
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.RemoveFavourite(index))) },
                    )
                }
            }
            if (ui.tool == AnnotateTool.IMAGE) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OsChip(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_choose_picture),
                        selected = ui.picture != null,
                        onClick = onPickImage,
                    )
                }
            }
            if (ui.tool == AnnotateTool.STAMP) {
                AnnotateStampChooser(stamp = ui.stamp, onAction = onAction)
            }
            if (ui.tool == AnnotateTool.VOICE) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_hint),
                    style = AppType.pageCounter,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
            // A voice comment selected on the page can be played back here (FR-ANN-010).
            ui.selection?.takeIf { it.kind == AnnotationKind.FILE_ATTACHMENT }?.attachment?.let { attachment ->
                AnnotateVoicePlayback(attachment = attachment)
            }
            if (ui.draft is AnnotateDraft.Poly) {
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_finish),
                    color = OsTheme.colors.accent,
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.FinishShape)) },
                )
            }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OsIconButton(
                        icon = OsIcons.Undo,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_undo),
                        enabled = ui.canUndo,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.Undo)) },
                    )
                    OsIconButton(
                        icon = OsIcons.Undo,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_redo),
                        enabled = ui.canRedo,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.Redo)) },
                        modifier = Modifier.graphicsMirror(),
                    )
                    OsIconButton(
                        icon = OsIcons.Delete,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_delete),
                        enabled = ui.selection != null,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.DeleteSelection)) },
                    )
                    OsIconButton(
                        icon = OsIcons.ListView,
                        contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_list),
                        selected = ui.listOpen,
                        onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.ShowList(!ui.listOpen))) },
                    )
                }
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_done),
                    color = OsTheme.colors.accent,
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.Activate(false))) },
                )
            }
        }
    }
}

/** The text being written for a sticky note or a text box: a glass panel with the field and the two answers. */
@Composable
internal fun AnnotatePendingPanel(
    pending: PendingText,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            OsTextField(
                value = pending.text,
                onValueChange = { onAction(PdfViewerAction.Annotate(AnnotateAction.TextChanged(it))) },
                label = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_text_hint),
                singleLine = false,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_text_cancel),
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.DismissText)) },
                )
                Box(modifier = Modifier.width(8.dp))
                OsPrimaryButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_text_add),
                    enabled = pending.text.isNotBlank(),
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.ConfirmText)) },
                )
            }
        }
    }
}

/** A message from annotate mode, in a glass bar: a saved note, or a change that was refused. Dismissed by a tap. */
@Composable
internal fun AnnotateMessageBar(
    message: AnnotateMessage,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val text = stringResource(
        when (message) {
            AnnotateMessage.SAVED -> ViewerR.string.os_feature_viewer_impl_annotate_message_saved
            AnnotateMessage.SAVE_FAILED -> ViewerR.string.os_feature_viewer_impl_annotate_message_save_failed
            AnnotateMessage.WRITE_REFUSED -> ViewerR.string.os_feature_viewer_impl_annotate_message_refused
            AnnotateMessage.NOTHING_TO_SAVE -> ViewerR.string.os_feature_viewer_impl_annotate_message_nothing
            AnnotateMessage.STAMP_NOT_REMOVABLE -> ViewerR.string.os_feature_viewer_impl_annotate_message_stamp_kept
            AnnotateMessage.LINK_ADDRESS_INVALID -> ViewerR.string.os_feature_viewer_impl_annotate_link_invalid
            AnnotateMessage.PICTURE_UNREADABLE -> ViewerR.string.os_feature_viewer_impl_annotate_message_picture
            AnnotateMessage.NO_LINKS_FOUND -> ViewerR.string.os_feature_viewer_impl_annotate_message_no_links
            AnnotateMessage.NOTHING_TO_REMOVE ->
                ViewerR.string.os_feature_viewer_impl_annotate_message_nothing_to_remove
            AnnotateMessage.SOME_KEPT -> ViewerR.string.os_feature_viewer_impl_annotate_message_some_kept
            AnnotateMessage.IMPORT_EMPTY -> ViewerR.string.os_feature_viewer_impl_annotate_message_import_empty
            AnnotateMessage.IMPORTED -> ViewerR.string.os_feature_viewer_impl_annotate_message_imported
            AnnotateMessage.FLATTENED -> ViewerR.string.os_feature_viewer_impl_annotate_message_flattened
            AnnotateMessage.FLATTEN_REFUSED -> ViewerR.string.os_feature_viewer_impl_annotate_message_flatten_refused
            AnnotateMessage.VOICE_EMPTY -> ViewerR.string.os_feature_viewer_impl_annotate_message_voice_empty
        },
    )
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET).clickable(role = Role.Button) {
            onAction(PdfViewerAction.Annotate(AnnotateAction.DismissMessage))
        },
        shape = BAR_SHAPE,
    ) {
        Text(
            text = text,
            style = AppType.pageCounter,
            color = OsTheme.colors.ink,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun ColourSwatch(color: PdfColor, selected: Boolean, index: Int, onClick: () -> Unit) {
    val description = if (selected) {
        stringResource(ViewerR.string.os_feature_viewer_impl_annotate_colour_selected, index)
    } else {
        stringResource(ViewerR.string.os_feature_viewer_impl_annotate_colour, index)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(TOUCH_TARGET)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(SWATCH_SIZE)
                .background(color.toColor(), CircleShape)
                .then(if (selected) Modifier.border(2.dp, OsTheme.colors.ink, CircleShape) else Modifier),
        )
    }
}

@Composable
private fun WidthDot(width: Float, selected: Boolean, label: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(TOUCH_TARGET)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(width.coerceIn(2f, 14f).dp)
                .background(if (selected) OsTheme.colors.accent else OsTheme.colors.inkMuted, CircleShape),
        )
    }
}

private fun toolLabel(tool: AnnotateTool): Int = when (tool) {
    AnnotateTool.HIGHLIGHT -> ViewerR.string.os_feature_viewer_impl_annotate_tool_highlight
    AnnotateTool.UNDERLINE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_underline
    AnnotateTool.STRIKE_OUT -> ViewerR.string.os_feature_viewer_impl_annotate_tool_strike
    AnnotateTool.SQUIGGLY -> ViewerR.string.os_feature_viewer_impl_annotate_tool_squiggly
    AnnotateTool.INK -> ViewerR.string.os_feature_viewer_impl_annotate_tool_pen
    AnnotateTool.SMART_INK -> ViewerR.string.os_feature_viewer_impl_annotate_tool_smart
    AnnotateTool.HIGHLIGHTER -> ViewerR.string.os_feature_viewer_impl_annotate_tool_marker
    AnnotateTool.RECTANGLE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_box
    AnnotateTool.CLOUD -> ViewerR.string.os_feature_viewer_impl_annotate_tool_cloud
    AnnotateTool.ELLIPSE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_oval
    AnnotateTool.LINE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_line
    AnnotateTool.ARROW -> ViewerR.string.os_feature_viewer_impl_annotate_tool_arrow
    AnnotateTool.POLYLINE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_polyline
    AnnotateTool.POLYGON -> ViewerR.string.os_feature_viewer_impl_annotate_tool_polygon
    AnnotateTool.NOTE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_note
    AnnotateTool.TEXT -> ViewerR.string.os_feature_viewer_impl_annotate_tool_text
    AnnotateTool.CALLOUT -> ViewerR.string.os_feature_viewer_impl_annotate_tool_callout
    AnnotateTool.LINK -> ViewerR.string.os_feature_viewer_impl_annotate_tool_link
    AnnotateTool.IMAGE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_picture
    AnnotateTool.ERASER -> ViewerR.string.os_feature_viewer_impl_annotate_tool_eraser
    AnnotateTool.SELECT -> ViewerR.string.os_feature_viewer_impl_annotate_tool_select
    AnnotateTool.STAMP -> ViewerR.string.os_feature_viewer_impl_annotate_tool_stamp
    AnnotateTool.VOICE -> ViewerR.string.os_feature_viewer_impl_annotate_tool_voice
}

/** The name of a width by its size: the preset it is nearest to, so a width picked from the recent ones keeps its name. */
private fun widthLabel(width: Float): Int {
    val presets = RecentStyles.DEFAULT_WIDTHS
    return when (presets.indices.minBy { kotlin.math.abs(presets[it] - width) }) {
        0 -> ViewerR.string.os_feature_viewer_impl_annotate_width_fine
        1 -> ViewerR.string.os_feature_viewer_impl_annotate_width_regular
        else -> ViewerR.string.os_feature_viewer_impl_annotate_width_bold
    }
}

@Composable
internal fun kindLabel(annotation: PdfAnnotation): String = stringResource(
    when (annotation.kind) {
        AnnotationKind.NOTE -> ViewerR.string.os_feature_viewer_impl_annotate_kind_note
        AnnotationKind.FREE_TEXT -> ViewerR.string.os_feature_viewer_impl_annotate_kind_text
        AnnotationKind.LINE -> if (annotation.lineEnding == PdfLineEnding.NONE) {
            ViewerR.string.os_feature_viewer_impl_annotate_kind_line
        } else {
            ViewerR.string.os_feature_viewer_impl_annotate_kind_arrow
        }
        AnnotationKind.RECTANGLE -> ViewerR.string.os_feature_viewer_impl_annotate_kind_box
        AnnotationKind.ELLIPSE -> ViewerR.string.os_feature_viewer_impl_annotate_kind_oval
        AnnotationKind.HIGHLIGHT -> ViewerR.string.os_feature_viewer_impl_annotate_kind_highlight
        AnnotationKind.UNDERLINE -> ViewerR.string.os_feature_viewer_impl_annotate_kind_underline
        AnnotationKind.STRIKE_OUT -> ViewerR.string.os_feature_viewer_impl_annotate_kind_strike
        AnnotationKind.SQUIGGLY -> ViewerR.string.os_feature_viewer_impl_annotate_kind_squiggly
        AnnotationKind.INK -> ViewerR.string.os_feature_viewer_impl_annotate_kind_ink
        AnnotationKind.POLYGON -> ViewerR.string.os_feature_viewer_impl_annotate_kind_polygon
        AnnotationKind.POLYLINE -> ViewerR.string.os_feature_viewer_impl_annotate_kind_polyline
        AnnotationKind.STAMP -> ViewerR.string.os_feature_viewer_impl_annotate_kind_picture
        AnnotationKind.LINK -> ViewerR.string.os_feature_viewer_impl_annotate_kind_link
        AnnotationKind.FILE_ATTACHMENT -> ViewerR.string.os_feature_viewer_impl_annotate_kind_voice
    },
)

/** The redo control is the undo glyph mirrored, so the two read as a pair. */
private fun Modifier.graphicsMirror(): Modifier = graphicsLayer(scaleX = -1f)

private val BAR_SHAPE = RoundedCornerShape(28.dp)
private val BAR_INSET = 12.dp
private val TOUCH_TARGET = 48.dp
private val SWATCH_SIZE = 24.dp
private const val HIGHLIGHT_ALPHA = 0.4f
private const val TEXT_BOX_ALPHA = 0.6f
private const val DRAFT_STROKE_PX = 2f
private const val SELECTION_STROKE_PX = 2f
private const val HANDLE_RADIUS_PX = 7f
private const val ARROW_HEAD_PX = 14f
private const val ARROW_HEAD_ANGLE = 0.5f
private const val DASH_PER_WIDTH = 3f
private const val VERTEX_RADIUS_PX = 4f
private val TOOLBAR_SCROLL_MAX = 220.dp
private val OPACITY_STEPS = listOf(0.25f, 0.5f, 0.75f, 1f)
private const val OPACITY_EPSILON = 0.01f
