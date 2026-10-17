// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * Annotate mode for one open PDF (M3 3.3, FR-ANN-001 to FR-ANN-006).
 *
 * The screen sends [AnnotateAction]s; this turns them into gestures, drafts and document writes, and keeps [state] up to date.
 * Every action that touches the document is queued and run in order, one at a time, so a stroke that is released is written
 * before the next stroke starts, and an undo never overtakes the write it undoes. A draft is only what is drawn on top of the
 * page until the gesture is released; nothing reaches the file until then.
 *
 * Each write that changes a page calls [onPageWritten], so the viewer draws that page again from the document, which is the one
 * place the annotations are drawn from.
 */
internal class AnnotateSession(
    private val document: PdfAnnotationDocument,
    private val scope: CoroutineScope,
    private val pageCount: Int,
    styles: RecentStyles,
    private val onStylesChanged: (RecentStyles) -> Unit,
    private val onPageWritten: (Int) -> Unit,
) {
    private val mutable = MutableStateFlow(
        AnnotateUi(
            color = styles.colors.first(),
            width = styles.widths.getOrElse(DEFAULT_WIDTH_INDEX) { styles.widths.first() },
            recent = styles,
        ),
    )

    /** What annotate mode shows. Updated on the main thread. */
    val state: StateFlow<AnnotateUi> = mutable.asStateFlow()

    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val history = UndoHistory<AnnotateEdit>()

    /** The annotations of each page as last read. Only the queue touches it. */
    private val pages = HashMap<Int, List<PdfAnnotation>>()

    /** The characters of each page, read once for text markup. Only the queue touches it. */
    private val characters = HashMap<Int, PdfTextQuads>()

    /**
     * The pictures of the image stamps this session wrote, by object number. A stamp read back from the file has no picture here,
     * so a removal of one is refused: an undo could not put its picture back.
     */
    private val pictures = HashMap<Int, PdfImage>()

    /** The ink stroke being drawn, and whether its pen is a stylus. Only the queue touches them. */
    private var stroke: InkStroke? = null
    private var strokeStylus = false

    /** Where the gesture in progress started, and the character a text markup starts from. */
    private var gestureStart: PdfPoint? = null
    private var markupAnchor: Int? = null

    init {
        scope.launch {
            for (step in queue) {
                try {
                    step()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    // A write that failed leaves the document as it was; the person is told, and the next action runs.
                    mutable.update { it.copy(message = AnnotateMessage.WRITE_REFUSED, draft = null) }
                }
            }
        }
    }

    /**
     * Every action that reads or changes the drawing goes through the queue, in the order it was sent: a tool chosen after a
     * stroke was released must not change how that release is written. Only what touches nothing else is applied at once.
     */
    fun onAction(action: AnnotateAction) {
        when (action) {
            is AnnotateAction.Activate -> send { activate(action.on) }
            is AnnotateAction.SelectTool -> send { selectTool(action.tool) }
            is AnnotateAction.SetColor -> send { setColor(action.color) }
            is AnnotateAction.SetWidth -> send { setWidth(action.width) }
            is AnnotateAction.SetOpacity -> send { setOpacity(action.opacity) }
            is AnnotateAction.SetFill -> send { setFill(action.color) }
            AnnotateAction.ToggleFingerDraws -> mutable.update { it.copy(fingerDraws = !it.fingerDraws) }
            AnnotateAction.FinishShape -> send { finishPoly() }
            AnnotateAction.SaveFavourite -> send { saveFavourite() }
            is AnnotateAction.UseFavourite -> send { useFavourite(action.index) }
            is AnnotateAction.RemoveFavourite -> send { removeFavourite(action.index) }
            is AnnotateAction.PictureChosen -> send { pictureChosen(action.picture) }
            is AnnotateAction.Press -> send { press(action) }
            is AnnotateAction.Drag -> send { drag(action) }
            is AnnotateAction.Release -> send { release(action) }
            is AnnotateAction.Select -> send { select(action.page, action.id) }
            is AnnotateAction.ShowList -> send { showList(action.show) }
            AnnotateAction.DeleteSelection -> send { deleteSelection() }
            AnnotateAction.EditSelection -> send { editSelection() }
            is AnnotateAction.TextChanged -> mutable.update { s -> s.copy(pending = s.pending?.copy(text = action.text)) }
            AnnotateAction.ConfirmText -> send { confirmText() }
            AnnotateAction.DismissText -> mutable.update { it.copy(pending = null) }
            AnnotateAction.Undo -> send { undo() }
            AnnotateAction.Redo -> send { redo() }
            AnnotateAction.Save -> send { save(quietWhenClean = false) }
            AnnotateAction.DismissMessage -> mutable.update { it.copy(message = null) }
        }
    }

    /**
     * Writes what is unsaved, for when the viewer closes. It is awaited by the caller, so it runs even after the screen's scope
     * has been cancelled; the queue is not used because it stops with that scope.
     */
    suspend fun finish() {
        if (mutable.value.unsaved) runCatching { document.save() }
    }

    private fun send(step: suspend () -> Unit) {
        queue.trySend(step)
    }

    // ---- Mode, tools and style (state only, or queued when a selected annotation changes) ----

    private suspend fun activate(on: Boolean) {
        if (on) {
            mutable.update { it.copy(active = true, message = null) }
            return
        }
        save(quietWhenClean = true)
        mutable.update {
            it.copy(
                active = false,
                draft = null,
                settling = null,
                pending = null,
                selection = null,
                listOpen = false,
                listed = emptyList(),
            )
        }
        stroke = null
        gestureStart = null
        markupAnchor = null
    }

    private fun selectTool(tool: AnnotateTool) {
        mutable.update {
            it.copy(
                tool = tool,
                opacity = tool.opacity,
                draft = null,
                pending = null,
                settling = null,
                selection = if (tool == AnnotateTool.SELECT) it.selection else null,
                picture = if (tool == AnnotateTool.IMAGE) it.picture else null,
            )
        }
        stroke = null
        gestureStart = null
        markupAnchor = null
    }

    private suspend fun setOpacity(opacity: Float) {
        val value = opacity.coerceIn(MIN_OPACITY, 1f)
        mutable.update { it.copy(opacity = value) }
        if (mutable.value.selection != null) restyle { it.copy(opacity = value) }
    }

    private suspend fun setFill(color: PdfColor?) {
        mutable.update { it.copy(fill = color) }
        val selected = mutable.value.selection ?: return
        if (selected.kind in AnnotateTool.CLOSED_KINDS) restyle { it.copy(fill = color) }
    }

    private fun pictureChosen(picture: PdfImage?) {
        mutable.update {
            it.copy(
                picture = picture,
                message = if (picture == null) AnnotateMessage.PICTURE_UNREADABLE else it.message,
            )
        }
    }

    /** Saves the style in use as a favourite, most recently saved first. A tool that writes nothing has no style to save. */
    private fun saveFavourite() {
        val s = mutable.value
        if (s.tool.kind == null || s.tool.kind == AnnotationKind.STAMP) return
        val next = s.recent.withFavourite(PenPreset(s.tool, s.color, s.width, s.opacity, s.fill))
        mutable.update { it.copy(recent = next) }
        onStylesChanged(next)
    }

    /** Chooses a favourite: its tool, colour, width, opacity and fill come back together. */
    private fun useFavourite(index: Int) {
        val preset = mutable.value.recent.favourites.getOrNull(index) ?: return
        selectTool(preset.tool)
        mutable.update { it.copy(color = preset.color, width = preset.width, opacity = preset.opacity, fill = preset.fill) }
        remember(color = preset.color, width = preset.width)
    }

    private fun removeFavourite(index: Int) {
        val next = mutable.value.recent.withoutFavourite(index)
        if (next == mutable.value.recent) return
        mutable.update { it.copy(recent = next) }
        onStylesChanged(next)
    }

    private suspend fun setColor(color: PdfColor) {
        remember(color = color, width = null)
        mutable.update { it.copy(color = color) }
        if (mutable.value.selection != null) restyle { it.copy(color = color) }
    }

    private suspend fun setWidth(width: Float) {
        remember(color = null, width = width)
        mutable.update { it.copy(width = width) }
        if (mutable.value.selection != null) {
            restyle { if (it.kind in BORDERED_KINDS) it.copy(borderWidth = width) else it }
        }
    }

    /** Puts [color] and [width] at the front of the recent styles, and tells the owner so they are kept. */
    private fun remember(color: PdfColor?, width: Float?) {
        val current = mutable.value.recent
        var next = current
        if (color != null) next = next.withColor(color)
        if (width != null) next = next.withWidth(width)
        if (next == current) return
        mutable.update { it.copy(recent = next) }
        onStylesChanged(next)
    }

    // ---- Gestures ----

    private suspend fun press(action: AnnotateAction.Press) {
        val s = mutable.value
        if (!s.active || action.page !in 0 until pageCount) return
        val tool = s.tool
        gestureStart = action.point
        // A new gesture replaces the one that was just written and is still on screen.
        mutable.update { it.copy(settling = null) }
        when (tool.gesture) {
            AnnotateGesture.FREEHAND -> {
                val ink = InkStroke()
                ink.add(action.point, action.pressure)
                stroke = ink
                strokeStylus = action.stylus
                mutable.update {
                    it.copy(draft = AnnotateDraft.Ink(action.page, ink.points(), it.width, it.opacity))
                }
            }
            AnnotateGesture.DRAG_SHAPE, AnnotateGesture.DRAG_OR_TAP -> {
                val kind = tool.kind ?: return
                mutable.update { it.copy(draft = AnnotateDraft.Shape(action.page, kind, action.point, action.point)) }
            }
            AnnotateGesture.TEXT_MARKUP -> {
                val kind = tool.kind ?: return
                val text = charactersOf(action.page)
                val at = AnnotateTextSelection.nearestCharacter(text, action.point) ?: return
                markupAnchor = at
                val quads = AnnotateTextSelection.quadsBetween(text, at, at)
                mutable.update { it.copy(draft = AnnotateDraft.Markup(action.page, kind, quads)) }
            }
            AnnotateGesture.ERASE -> eraseAt(action.page, action.point)
            AnnotateGesture.SELECT -> pressSelect(action)
            AnnotateGesture.TAP, AnnotateGesture.POLY, AnnotateGesture.PLACE_IMAGE -> Unit
        }
    }

    private suspend fun drag(action: AnnotateAction.Drag) {
        val start = gestureStart ?: return
        val s = mutable.value
        if (s.tool.gesture == AnnotateGesture.ERASE) {
            eraseAt(action.page, action.point)
            return
        }
        val draft = s.draft ?: return
        if (draft.page != action.page) return
        val next: AnnotateDraft = when (draft) {
            is AnnotateDraft.Ink -> {
                val ink = stroke ?: return
                ink.add(action.point, action.pressure)
                draft.copy(points = ink.points())
            }
            is AnnotateDraft.Shape -> draft.copy(to = action.point)
            is AnnotateDraft.Markup -> {
                val anchor = markupAnchor ?: return
                val text = charactersOf(draft.page)
                val focus = AnnotateTextSelection.nearestCharacter(text, action.point) ?: return
                draft.copy(quads = AnnotateTextSelection.quadsBetween(text, anchor, focus))
            }
            is AnnotateDraft.Moving -> draft.copy(dx = action.point.x - start.x, dy = action.point.y - start.y)
            is AnnotateDraft.Resizing -> draft.copy(rect = AnnotateGeometry.resizedTo(draft.rect, action.point))
            // A polygon grows by taps, not by drags: a drag over it changes nothing.
            is AnnotateDraft.Poly -> draft
        }
        mutable.update { it.copy(draft = next) }
    }

    private suspend fun release(action: AnnotateAction.Release) {
        val s = mutable.value
        when (s.tool.gesture) {
            AnnotateGesture.POLY -> return tapVertex(action)
            AnnotateGesture.PLACE_IMAGE -> return placePicture(action)
            else -> Unit
        }
        val draft = s.draft
        val ink = stroke
        val stylus = strokeStylus
        stroke = null
        gestureStart = null
        markupAnchor = null
        // A committed stroke or shape stays on screen until the page is drawn again from the file (see [AnnotateUi.settling]).
        val settles = when (draft) {
            is AnnotateDraft.Ink, is AnnotateDraft.Markup -> true
            is AnnotateDraft.Shape -> draft.kind != AnnotationKind.FREE_TEXT
            else -> false
        }
        mutable.update { it.copy(draft = null, settling = if (settles) draft else null) }
        when (draft) {
            is AnnotateDraft.Ink -> commitInk(draft, ink?.meanPressure() ?: 1f, stylus)
            is AnnotateDraft.Shape -> commitShape(draft.copy(to = action.point))
            is AnnotateDraft.Markup -> commitMarkup(draft)
            is AnnotateDraft.Moving -> commitMove(draft)
            is AnnotateDraft.Resizing -> commitResize(draft)
            // A polygon is built by taps (see tapVertex), so its drag never gets this far.
            is AnnotateDraft.Poly -> Unit
            null -> if (s.tool.gesture == AnnotateGesture.TAP) placeNote(action.page, action.point)
        }
    }

    /**
     * A tap with a polyline or polygon tool: it starts the shape, or adds a vertex. A polygon with three or more vertices closes
     * when the tap lands on its first vertex. A tap on another page starts a new shape, since a shape lives on one page.
     */
    private suspend fun tapVertex(action: AnnotateAction.Release) {
        val s = mutable.value
        val kind = s.tool.kind ?: return
        val current = s.draft as? AnnotateDraft.Poly
        if (current == null || current.page != action.page) {
            mutable.update { it.copy(draft = AnnotateDraft.Poly(action.page, kind, listOf(action.point)), settling = null) }
            return
        }
        val first = current.vertices.first()
        if (kind == AnnotationKind.POLYGON && current.vertices.size >= MIN_POLYGON_VERTICES &&
            AnnotateGeometry.distance(action.point, first) <= AnnotateGeometry.TOUCH_SLOP
        ) {
            commitPoly(current)
            return
        }
        mutable.update { it.copy(draft = current.copy(vertices = current.vertices + action.point)) }
    }

    /** Finishes the polyline or polygon being built, if it has enough vertices to be a line or an area. */
    private suspend fun finishPoly() {
        val current = mutable.value.draft as? AnnotateDraft.Poly ?: return
        commitPoly(current)
    }

    private suspend fun commitPoly(draft: AnnotateDraft.Poly) {
        val minimum = if (draft.kind == AnnotationKind.POLYGON) MIN_POLYGON_VERTICES else MIN_POLYLINE_VERTICES
        if (draft.vertices.size < minimum) {
            mutable.update { it.copy(draft = null) }
            return
        }
        val s = mutable.value
        val width = s.width
        val color = s.color
        mutable.update { it.copy(draft = null, settling = draft) }
        addAnnotation(
            PdfAnnotation(
                id = 0,
                page = draft.page,
                kind = draft.kind,
                rect = AnnotateGeometry.padded(AnnotateGeometry.boundsOfPoints(draft.vertices), width / 2f + 4f),
                color = color,
                opacity = s.opacity,
                borderWidth = width,
                fill = if (draft.kind == AnnotationKind.POLYGON) s.fill else null,
                vertices = draft.vertices,
            ),
        )
        remember(color = color, width = width)
    }

    /** A tap with the image tool: the picture chosen from the photo picker is placed with its top-left corner at the tap. */
    private suspend fun placePicture(action: AnnotateAction.Release) {
        val s = mutable.value
        val picture = s.picture ?: return
        val height = AnnotateTool.PICTURE_WIDTH / picture.aspect
        addAnnotation(
            PdfAnnotation(
                id = 0,
                page = action.page,
                kind = AnnotationKind.STAMP,
                rect = AnnotateGeometry.boxAt(action.point, AnnotateTool.PICTURE_WIDTH, height),
                opacity = s.opacity,
                image = picture,
            ),
        )
    }

    /** A press on the page with the select tool: a resize handle of the selection, an annotation to move, or nothing. */
    private suspend fun pressSelect(action: AnnotateAction.Press) {
        val selected = mutable.value.selection
        if (selected != null && selected.page == action.page &&
            selected.kind in AnnotateTool.RESIZABLE_KINDS &&
            AnnotateGeometry.isOnResizeHandle(selected.rect, action.point)
        ) {
            mutable.update { it.copy(draft = AnnotateDraft.Resizing(action.page, selected, selected.rect)) }
            return
        }
        val hit = AnnotateGeometry.topmostAt(annotationsOf(action.page), action.point)
        mutable.update {
            it.copy(
                selection = hit,
                pending = null,
                draft = hit?.let { found -> AnnotateDraft.Moving(action.page, found, 0f, 0f) },
            )
        }
    }

    // ---- Writes ----

    private suspend fun commitInk(draft: AnnotateDraft.Ink, meanPressure: Float, stylus: Boolean) {
        if (draft.points.isEmpty()) return
        // A tap with the pen is a dot: stored as a stroke of two points a half point apart, so it draws.
        val points = if (draft.points.size == 1) {
            listOf(draft.points[0], PdfPoint(draft.points[0].x + DOT_OFFSET, draft.points[0].y + DOT_OFFSET))
        } else {
            draft.points
        }
        val tool = mutable.value.tool
        val chosen = if (tool == AnnotateTool.HIGHLIGHTER) max(draft.width, AnnotateTool.HIGHLIGHTER_MIN_WIDTH) else draft.width
        val width = penWidth(chosen, meanPressure, stylus)
        val color = mutable.value.color
        val written = addAnnotation(
            PdfAnnotation(
                id = 0,
                page = draft.page,
                kind = AnnotationKind.INK,
                rect = AnnotateGeometry.padded(AnnotateGeometry.boundsOfPoints(points), width / 2f + 1f),
                color = color,
                opacity = draft.opacity,
                borderWidth = width,
                strokes = listOf(points),
            ),
        )
        remember(color = color, width = width)
        if (tool == AnnotateTool.SMART_INK && written != null) {
            val rawEdit = history.peekUndo() ?: return
            convertToShape(written, rawEdit, points, draft.opacity, width)
        }
    }

    /**
     * Replaces the rough ink [raw] with the clean shape the smart pen finds in [points] (FR-ANN-008), as one undoable step. A stroke
     * that fits no shape stays as ink. Undoing the step writes the rough stroke back, so an undo returns the ink the person drew.
     */
    private suspend fun convertToShape(
        raw: PdfAnnotation,
        rawEdit: AnnotateEdit,
        points: List<PdfPoint>,
        opacity: Float,
        width: Float,
    ) {
        val recognised = SmartPen.recognise(points) ?: return
        val shape = SmartPen.annotationFor(recognised, raw.page, raw.color, opacity, width) ?: return
        if (rawEdit.liveId == 0 || !document.remove(raw.page, rawEdit.liveId)) {
            refuse()
            return
        }
        rawEdit.liveId = 0
        val added = try {
            document.add(shape)
        } catch (refused: PdfAnnotationException) {
            // The shape was refused: the rough stroke goes back, so the page is as it was.
            val restored = try {
                document.add(raw)
            } catch (again: PdfAnnotationException) {
                null
            }
            rawEdit.liveId = restored?.id ?: 0
            refuse()
            return
        }
        history.record(AnnotateEdit(raw.page, before = raw, after = added, liveId = added.id, rawEdit = rawEdit))
        afterWrite(raw.page, selection = null)
    }

    /** Undoes a smart-pen conversion: the clean shape is removed and the rough stroke written back under its new object number. */
    private suspend fun undoConversion(edit: AnnotateEdit, rawEdit: AnnotateEdit): Boolean {
        val before = edit.before ?: return false
        if (edit.liveId != 0) {
            if (!document.remove(edit.page, edit.liveId)) return false
            edit.liveId = 0
        }
        rawEdit.liveId = document.add(before).id
        return true
    }

    /** Redoes a smart-pen conversion: the rough stroke is removed again and the clean shape written under a new object number. */
    private suspend fun redoConversion(edit: AnnotateEdit, rawEdit: AnnotateEdit): Boolean {
        val after = edit.after ?: return false
        if (rawEdit.liveId != 0) {
            if (!document.remove(rawEdit.page, rawEdit.liveId)) return false
            rawEdit.liveId = 0
        }
        edit.liveId = document.add(after).id
        return true
    }

    private suspend fun commitShape(draft: AnnotateDraft.Shape) {
        val tool = mutable.value.tool
        val box = AnnotateGeometry.normalized(draft.from, draft.to)
        val tiny = box.width < AnnotateGeometry.MIN_DRAG && box.height < AnnotateGeometry.MIN_DRAG
        when (draft.kind) {
            AnnotationKind.FREE_TEXT -> {
                val rect = if (tiny) {
                    AnnotateGeometry.boxAt(draft.from, AnnotateGeometry.DEFAULT_TEXT_WIDTH, AnnotateGeometry.DEFAULT_TEXT_HEIGHT)
                } else {
                    box
                }
                mutable.update {
                    it.copy(pending = PendingText(draft.page, rect, AnnotationKind.FREE_TEXT, "", callout = tool.callout))
                }
            }
            AnnotationKind.LINE -> {
                val length = AnnotateGeometry.distance(draft.from, draft.to)
                if (length < AnnotateGeometry.MIN_DRAG) return
                val color = mutable.value.color
                val width = mutable.value.width
                val ends = listOf(draft.from, draft.to)
                addAnnotation(
                    PdfAnnotation(
                        id = 0,
                        page = draft.page,
                        kind = AnnotationKind.LINE,
                        rect = AnnotateGeometry.padded(AnnotateGeometry.boundsOfPoints(ends), width / 2f + 4f),
                        color = color,
                        opacity = mutable.value.opacity,
                        borderWidth = width,
                        vertices = ends,
                        lineEnding = tool.lineEnding,
                    ),
                )
                remember(color = color, width = width)
            }
            AnnotationKind.RECTANGLE, AnnotationKind.ELLIPSE -> {
                if (tiny) return
                val color = mutable.value.color
                val width = mutable.value.width
                addAnnotation(
                    PdfAnnotation(
                        id = 0,
                        page = draft.page,
                        kind = draft.kind,
                        rect = box,
                        color = color,
                        opacity = mutable.value.opacity,
                        borderWidth = width,
                        fill = mutable.value.fill,
                        cloudy = tool.cloudy,
                    ),
                )
                remember(color = color, width = width)
            }
            AnnotationKind.LINK -> {
                // A link needs its address before it can be written, so the box is drawn first and the address typed into it.
                if (tiny) return
                mutable.update { it.copy(pending = PendingText(draft.page, box, AnnotationKind.LINK, "")) }
            }
            else -> Unit
        }
    }

    private suspend fun commitMarkup(draft: AnnotateDraft.Markup) {
        if (draft.quads.isEmpty()) return
        val color = mutable.value.color
        addAnnotation(
            PdfAnnotation(
                id = 0,
                page = draft.page,
                kind = draft.kind,
                rect = AnnotateGeometry.boundsOfPoints(draft.quads.flatMap { cornersOf(it) }),
                color = color,
                opacity = mutable.value.opacity,
                quads = draft.quads,
            ),
        )
        remember(color = color, width = null)
    }

    private suspend fun commitMove(draft: AnnotateDraft.Moving) {
        if (draft.dx == 0f && draft.dy == 0f) return
        replace(before = draft.annotation, after = draft.annotation.movedBy(draft.dx, draft.dy))
    }

    private suspend fun commitResize(draft: AnnotateDraft.Resizing) {
        if (draft.rect == draft.annotation.rect) return
        replace(before = draft.annotation, after = draft.annotation.copy(rect = draft.rect))
    }

    private fun placeNote(page: Int, point: PdfPoint) {
        val rect = AnnotateGeometry.boxAt(point, AnnotateGeometry.NOTE_SIZE, AnnotateGeometry.NOTE_SIZE)
        mutable.update { it.copy(pending = PendingText(page, rect, AnnotationKind.NOTE, "")) }
    }

    /** Writes a new annotation and records it, so it can be undone. Null when MuPDF refused it. */
    private suspend fun addAnnotation(annotation: PdfAnnotation): PdfAnnotation? {
        val written = try {
            document.add(annotation)
        } catch (refused: PdfAnnotationException) {
            refuse()
            return null
        }
        written.image?.let { pictures[written.id] = it }
        history.record(AnnotateEdit(annotation.page, before = null, after = written, liveId = written.id))
        afterWrite(annotation.page, selection = null, keepSettling = true)
        return written
    }

    /** Replaces the stored state of an annotation, and records the change so it can be undone. */
    private suspend fun replace(before: PdfAnnotation, after: PdfAnnotation) {
        val applied = try {
            document.update(after)
        } catch (refused: PdfAnnotationException) {
            refuse()
            return
        }
        if (!applied) {
            refuse()
            return
        }
        history.record(AnnotateEdit(before.page, before = before, after = after, liveId = before.id))
        afterWrite(before.page, selection = after)
    }

    /** Applies [transform] to the selected annotation, as one recorded change. */
    private suspend fun restyle(transform: (PdfAnnotation) -> PdfAnnotation) {
        val before = mutable.value.selection ?: return
        val after = transform(before)
        if (after == before) return
        replace(before = before, after = after)
    }

    private suspend fun eraseAt(page: Int, point: PdfPoint) {
        val hit = AnnotateGeometry.topmostAt(annotationsOf(page), point) ?: return
        if (!removable(hit)) return
        if (!document.remove(page, hit.id)) {
            refuse()
            return
        }
        history.record(AnnotateEdit(page, before = hit, after = null, liveId = 0))
        val selection = mutable.value.selection
        afterWrite(page, selection = if (selection?.id == hit.id) null else selection)
    }

    /** Whether [annotation] may be removed: a picture whose bytes are not in memory could not be put back by an undo. */
    private fun removable(annotation: PdfAnnotation): Boolean {
        if (annotation.kind != AnnotationKind.STAMP || annotation.image != null) return true
        mutable.update { it.copy(message = AnnotateMessage.STAMP_NOT_REMOVABLE) }
        return false
    }

    private suspend fun deleteSelection() {
        val selected = mutable.value.selection ?: return
        if (!removable(selected)) return
        if (!document.remove(selected.page, selected.id)) {
            refuse()
            return
        }
        history.record(AnnotateEdit(selected.page, before = selected, after = null, liveId = 0))
        afterWrite(selected.page, selection = null)
    }

    private suspend fun confirmText() {
        val pending = mutable.value.pending ?: return
        mutable.update { it.copy(pending = null) }
        val text = pending.text.trim()
        if (text.isEmpty()) return
        val editing = pending.editing
        if (pending.kind == AnnotationKind.LINK) {
            val address = LinkAddress.normalise(text)
            if (address == null) {
                mutable.update { it.copy(message = AnnotateMessage.LINK_ADDRESS_INVALID) }
                return
            }
            if (editing != null) {
                val before = annotationsOf(pending.page).firstOrNull { it.id == editing } ?: return
                replace(before = before, after = before.copy(linkUri = address))
            } else {
                addAnnotation(PdfAnnotation(id = 0, page = pending.page, kind = AnnotationKind.LINK, rect = pending.rect, linkUri = address))
            }
            return
        }
        if (editing != null) {
            val before = annotationsOf(pending.page).firstOrNull { it.id == editing } ?: return
            replace(before = before, after = before.copy(contents = text))
            return
        }
        val s = mutable.value
        addAnnotation(
            PdfAnnotation(
                id = 0,
                page = pending.page,
                kind = pending.kind,
                rect = pending.rect,
                color = s.color,
                contents = text,
                fontSize = fontSizeFor(s.width),
                callout = if (pending.callout) AnnotateGeometry.defaultCallout(pending.rect) else emptyList(),
            ),
        )
        remember(color = s.color, width = null)
    }

    private fun editSelection() {
        val selected = mutable.value.selection ?: return
        if (selected.kind != AnnotationKind.NOTE && selected.kind != AnnotationKind.FREE_TEXT && selected.kind != AnnotationKind.LINK) {
            return
        }
        val text = if (selected.kind == AnnotationKind.LINK) selected.linkUri else selected.contents
        mutable.update {
            it.copy(pending = PendingText(selected.page, selected.rect, selected.kind, text, editing = selected.id))
        }
    }

    private suspend fun select(page: Int, id: Int) {
        if (page !in 0 until pageCount) return
        val found = annotationsOf(page).firstOrNull { it.id == id }
        mutable.update {
            it.copy(
                tool = AnnotateTool.SELECT,
                selection = found,
                draft = null,
                pending = null,
            )
        }
    }

    private suspend fun showList(show: Boolean) {
        mutable.update { it.copy(listOpen = show) }
        if (show) refreshList() else mutable.update { it.copy(listed = emptyList()) }
    }

    private suspend fun refreshList() {
        val all = ArrayList<PdfAnnotation>()
        for (page in 0 until pageCount) all += annotationsOf(page)
        mutable.update { it.copy(listed = all) }
    }

    private suspend fun undo() {
        val edit = history.peekUndo() ?: return
        val done = try {
            val rawEdit = edit.rawEdit
            if (rawEdit != null) undoConversion(edit, rawEdit) else write(edit, edit.before)
        } catch (refused: PdfAnnotationException) {
            false
        }
        if (!done) {
            refuse()
            return
        }
        history.undone()
        mutable.update { it.copy(settling = null) }
        afterWrite(edit.page, selection = null)
    }

    private suspend fun redo() {
        val edit = history.peekRedo() ?: return
        val done = try {
            val rawEdit = edit.rawEdit
            if (rawEdit != null) redoConversion(edit, rawEdit) else write(edit, edit.after)
        } catch (refused: PdfAnnotationException) {
            false
        }
        if (!done) {
            refuse()
            return
        }
        history.redone()
        mutable.update { it.copy(settling = null) }
        afterWrite(edit.page, selection = null)
    }

    /**
     * Makes the document hold [target] for [edit]: removes the annotation when [target] is null, creates it when it is not
     * there, and otherwise updates it. Keeps [AnnotateEdit.liveId] pointing at what is there now.
     */
    private suspend fun write(edit: AnnotateEdit, target: PdfAnnotation?): Boolean {
        if (target == null) {
            if (edit.liveId == 0) return true
            val removed = document.remove(edit.page, edit.liveId)
            if (removed) edit.liveId = 0
            return removed
        }
        if (edit.liveId == 0) {
            val written = document.add(target)
            edit.liveId = written.id
            target.image?.let { pictures[written.id] = it }
            return true
        }
        return document.update(target.withId(edit.liveId))
    }

    private suspend fun save(quietWhenClean: Boolean) {
        if (!document.hasUnsavedChanges()) {
            mutable.update {
                it.copy(unsaved = false, message = if (quietWhenClean) null else AnnotateMessage.NOTHING_TO_SAVE)
            }
            return
        }
        try {
            document.save()
            mutable.update {
                it.copy(unsaved = false, message = if (quietWhenClean) null else AnnotateMessage.SAVED)
            }
        } catch (refused: PdfAnnotationException) {
            mutable.update { it.copy(message = AnnotateMessage.SAVE_FAILED) }
        }
    }

    /** After a write to [page]: the page is read again, and the undo state and the unsaved flag follow the change. */
    private suspend fun afterWrite(page: Int, selection: PdfAnnotation?, keepSettling: Boolean = false) {
        pages.remove(page)
        onPageWritten(page)
        mutable.update {
            it.copy(
                selection = selection,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                unsaved = true,
                message = null,
                // An added annotation stays on screen until the next gesture, so the page is never blank while it is drawn again.
                settling = if (keepSettling) it.settling else null,
            )
        }
        if (mutable.value.listOpen) refreshList()
    }

    private fun refuse() {
        mutable.update { it.copy(message = AnnotateMessage.WRITE_REFUSED, settling = null) }
    }

    // ---- Reads, cached per page ----

    private suspend fun annotationsOf(page: Int): List<PdfAnnotation> {
        pages[page]?.let { return it }
        val read = document.annotations(page).map { annotation ->
            if (annotation.kind == AnnotationKind.STAMP) annotation.copy(image = pictures[annotation.id]) else annotation
        }
        pages[page] = read
        return read
    }

    private suspend fun charactersOf(page: Int): PdfTextQuads {
        characters[page]?.let { return it }
        val read = document.textQuads(page)
        characters[page] = read
        return read
    }

    private fun cornersOf(quad: PdfQuad): List<PdfPoint> = listOf(quad.upperLeft, quad.upperRight, quad.lowerLeft, quad.lowerRight)

    private fun fontSizeFor(width: Float): Float = (width * FONT_SIZE_PER_WIDTH).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    companion object {
        /** The width the viewer starts at: the middle of the three presets. */
        private const val DEFAULT_WIDTH_INDEX = 1

        /** The offset that turns a tap with the pen into a two-point dot. */
        private const val DOT_OFFSET = 0.5f

        /** The least opacity a person can choose: an annotation that is almost invisible is not an annotation anyone can find. */
        private const val MIN_OPACITY = 0.1f

        /** The fewest vertices a polyline is, and a polygon is. */
        private const val MIN_POLYLINE_VERTICES = 2
        private const val MIN_POLYGON_VERTICES = 3

        /** A text box's font follows the chosen width: 4 points of text a point of width, between 8 and 36. */
        private const val FONT_SIZE_PER_WIDTH = 4f
        private const val MIN_FONT_SIZE = 8f
        private const val MAX_FONT_SIZE = 36f

        /** The kinds with a border a width can change. */
        private val BORDERED_KINDS: Set<AnnotationKind> = setOf(
            AnnotationKind.INK,
            AnnotationKind.LINE,
            AnnotationKind.POLYGON,
            AnnotationKind.POLYLINE,
            AnnotationKind.RECTANGLE,
            AnnotationKind.ELLIPSE,
        )
    }
}
