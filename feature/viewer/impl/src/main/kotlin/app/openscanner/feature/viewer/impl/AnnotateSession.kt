// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfColor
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

    fun onAction(action: AnnotateAction) {
        when (action) {
            is AnnotateAction.Activate -> send { activate(action.on) }
            is AnnotateAction.SelectTool -> selectTool(action.tool)
            is AnnotateAction.SetColor -> setColor(action.color)
            is AnnotateAction.SetWidth -> setWidth(action.width)
            AnnotateAction.ToggleFingerDraws -> mutable.update { it.copy(fingerDraws = !it.fingerDraws) }
            is AnnotateAction.Press -> send { press(action) }
            is AnnotateAction.Drag -> send { drag(action) }
            is AnnotateAction.Release -> send { release(action) }
            is AnnotateAction.Select -> send { select(action.page, action.id) }
            is AnnotateAction.ShowList -> send { showList(action.show) }
            AnnotateAction.DeleteSelection -> send { deleteSelection() }
            AnnotateAction.EditSelection -> editSelection()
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
                draft = null,
                pending = null,
                selection = if (tool == AnnotateTool.SELECT) it.selection else null,
            )
        }
        stroke = null
        gestureStart = null
        markupAnchor = null
    }

    private fun setColor(color: PdfColor) {
        remember(color = color, width = null)
        mutable.update { it.copy(color = color) }
        if (mutable.value.selection != null) send { restyle { it.copy(color = color) } }
    }

    private fun setWidth(width: Float) {
        remember(color = null, width = width)
        mutable.update { it.copy(width = width) }
        if (mutable.value.selection != null) {
            send { restyle { if (it.kind in BORDERED_KINDS) it.copy(borderWidth = width) else it } }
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
        when (tool.gesture) {
            AnnotateGesture.FREEHAND -> {
                val ink = InkStroke()
                ink.add(action.point, action.pressure)
                stroke = ink
                strokeStylus = action.stylus
                mutable.update {
                    it.copy(draft = AnnotateDraft.Ink(action.page, ink.points(), it.width, tool.opacity))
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
            AnnotateGesture.TAP -> Unit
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
        }
        mutable.update { it.copy(draft = next) }
    }

    private suspend fun release(action: AnnotateAction.Release) {
        val s = mutable.value
        val draft = s.draft
        val ink = stroke
        val stylus = strokeStylus
        stroke = null
        gestureStart = null
        markupAnchor = null
        mutable.update { it.copy(draft = null) }
        when (draft) {
            is AnnotateDraft.Ink -> commitInk(draft, ink?.meanPressure() ?: 1f, stylus)
            is AnnotateDraft.Shape -> commitShape(draft.copy(to = action.point))
            is AnnotateDraft.Markup -> commitMarkup(draft)
            is AnnotateDraft.Moving -> commitMove(draft)
            is AnnotateDraft.Resizing -> commitResize(draft)
            null -> if (s.tool.gesture == AnnotateGesture.TAP) placeNote(action.page, action.point)
        }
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
        addAnnotation(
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
                mutable.update { it.copy(pending = PendingText(draft.page, rect, AnnotationKind.FREE_TEXT, "")) }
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
                        borderWidth = width,
                    ),
                )
                remember(color = color, width = width)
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
                opacity = mutable.value.tool.opacity,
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
        history.record(AnnotateEdit(annotation.page, before = null, after = written, liveId = written.id))
        afterWrite(annotation.page, selection = null)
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
        if (!document.remove(page, hit.id)) {
            refuse()
            return
        }
        history.record(AnnotateEdit(page, before = hit, after = null, liveId = 0))
        val selection = mutable.value.selection
        afterWrite(page, selection = if (selection?.id == hit.id) null else selection)
    }

    private suspend fun deleteSelection() {
        val selected = mutable.value.selection ?: return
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
            ),
        )
        remember(color = s.color, width = null)
    }

    private fun editSelection() {
        val selected = mutable.value.selection ?: return
        if (selected.kind != AnnotationKind.NOTE && selected.kind != AnnotationKind.FREE_TEXT) return
        mutable.update {
            it.copy(pending = PendingText(selected.page, selected.rect, selected.kind, selected.contents, editing = selected.id))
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
            write(edit, edit.before)
        } catch (refused: PdfAnnotationException) {
            false
        }
        if (!done) {
            refuse()
            return
        }
        history.undone()
        afterWrite(edit.page, selection = null)
    }

    private suspend fun redo() {
        val edit = history.peekRedo() ?: return
        val done = try {
            write(edit, edit.after)
        } catch (refused: PdfAnnotationException) {
            false
        }
        if (!done) {
            refuse()
            return
        }
        history.redone()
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
    private suspend fun afterWrite(page: Int, selection: PdfAnnotation?) {
        pages.remove(page)
        onPageWritten(page)
        mutable.update {
            it.copy(
                selection = selection,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                unsaved = true,
                message = null,
            )
        }
        if (mutable.value.listOpen) refreshList()
    }

    private fun refuse() {
        mutable.update { it.copy(message = AnnotateMessage.WRITE_REFUSED) }
    }

    // ---- Reads, cached per page ----

    private suspend fun annotationsOf(page: Int): List<PdfAnnotation> {
        pages[page]?.let { return it }
        val read = document.annotations(page)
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
