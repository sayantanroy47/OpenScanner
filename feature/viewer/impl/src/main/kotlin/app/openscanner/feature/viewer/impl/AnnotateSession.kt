// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.common.OsLog
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.forms.FormScripts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import kotlin.math.max
import kotlin.math.min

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
    /** Keeps a version of the file before the annotations are written into it (FR-LIB-012). False stops the save. */
    private val snapshot: suspend () -> Boolean,
    /** The moment a dynamic stamp is placed at; the viewer passes the clock, a test passes a fixed time. */
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
    /** The height of a page in points, so a new callout's pointer stays on the page; null when it is not known. */
    private val pageHeightOf: (Int) -> Float? = { null },
    /**
     * Keeps every annotation of the document while changes are not saved, so a process killed before the next save does not lose
     * them (A7b-014). Called on the queue once the person has paused after a change; not called when nothing is unsaved.
     */
    private val keepUnsaved: suspend (List<PdfAnnotation>) -> Unit = {},
    /** Forgets the kept copy once the changes are in the file (A7b-014). Called after a write that succeeded, never after a failed one. */
    private val forgetUnsaved: suspend () -> Unit = {},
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

    /** The removals the eraser gesture in progress has made. They are one undoable step, recorded when the gesture ends (see [flushErase]). */
    private val erased = ArrayList<AnnotateEdit>()

    /** The keep waiting for the person to pause; each change starts it again, so it runs once the changes have settled. */
    private var keepJob: Job? = null

    /** The keep as a step on the queue, one instance, so the queue can tell it from a change. */
    private val keepStep: suspend () -> Unit = { keepNow() }

    /**
     * The index of the annotations of each page, as last read. Only the queue touches it. Every write drops the entry of the page it
     * changed (see [afterWrite], which every write, undo, redo, import and restore goes through), so the next read of that page is the
     * document's own. The pages read stay until then, so a keep or an export of the document reads memory, not the file, for them.
     */
    private val pages = HashMap<Int, List<PdfAnnotation>>()

    /**
     * The pages whose links the state lists: the pages in view and one page either side, as the viewer last reported them. Until it
     * reports, the first pages are read. Only the queue touches it.
     */
    private var linkPages: IntRange = 0 until min(pageCount, LINK_PAGES_AT_START)

    /** The characters of each page, read once for text markup. Only the queue touches it; bounded as [pages] is. */
    private val characters = boundedCache<Int, PdfTextQuads>(PAGE_CACHE)

    /**
     * The pictures of the image stamps this session wrote, by object number. A stamp read back from the file has no picture here,
     * so a removal of one is refused: an undo could not put its picture back.
     */
    private val pictures = HashMap<Int, PdfImage>()

    /** The number slot of each annotation in the document now, by its object number. Only the queue touches it. */
    private val numbers = HashMap<Int, LiveNumber>()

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
                    // Any change, from any step, leaves the document with unsaved changes until it is saved; the keep is then due. The keep
                    // itself changes nothing, so it does not start the keep again: that would rewrite the copy every pause until a save.
                    if (step !== keepStep && document.hasUnsavedChanges()) scheduleKeep()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    // A write that failed leaves the document as it was; the person is told, and the next action runs.
                    mutable.update { it.copy(message = AnnotateMessage.WRITE_REFUSED, draft = null, work = null) }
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

            // Palm rejection for a stylus user, once: the person can turn finger drawing back on with the Finger chip (D3-017).
            AnnotateAction.StylusSeen -> mutable.update { if (it.stylusSeen) it else it.copy(stylusSeen = true, fingerDraws = false) }

            AnnotateAction.CancelGesture -> send { cancelGesture() }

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

            is AnnotateAction.SetLineEnds -> send { setLineEnds(action.start, action.end) }

            is AnnotateAction.SetDashed -> send { setDashed(action.on) }

            is AnnotateAction.ChooseStamp -> mutable.update { it.copy(stamp = action.stamp) }

            is AnnotateAction.VoiceRecorded -> send { voiceRecorded(action.audio) }

            AnnotateAction.CancelVoice -> mutable.update { it.copy(voice = null) }

            is AnnotateAction.SetReviewer -> send { setReviewer(action.name) }

            AnnotateAction.ReplyToSelection -> send { replyToSelection() }

            is AnnotateAction.SetStatus -> send { setStatus(action.page, action.id, action.status) }

            is AnnotateAction.SetCommentFilter -> mutable.update {
                it.copy(commentStatuses = action.statuses, commentAuthor = action.author)
            }

            is AnnotateAction.SetCommentSort -> mutable.update { it.copy(commentSort = action.sort) }

            is AnnotateAction.AutoLink -> send { autoLink(action.page) }

            is AnnotateAction.PagesInView -> send { pagesInView(action.first, action.last) }

            AnnotateAction.RemoveAll -> send { removeAll() }

            AnnotateAction.FlattenAll -> send { flattenAll() }

            is AnnotateAction.Import -> send { importAll(action.annotations) }

            is AnnotateAction.RestoreKept -> send { restoreKept(action.annotations) }

            is AnnotateAction.Export -> send { action.onReady(allAnnotations()) }
        }
    }

    /**
     * Writes what is unsaved, for when the viewer closes. It is awaited by the caller, so it runs even after the screen's scope
     * has been cancelled, and the steps still queued are run first, in the order they were sent: the queue itself stops with that
     * scope. Returns false when the changes were not saved; the file is then as it was before the failed write.
     *
     * A failed close keeps the edits in memory, marked unsaved, with [AnnotateMessage.SAVE_FAILED] on the state, so the failure is
     * visible and nothing is lost. Calling [finish] again tries the same write again.
     */
    suspend fun finish(): Boolean {
        drainQueue()
        if (!document.hasUnsavedChanges()) return true
        // The version comes first, as in save(): when it cannot be kept the file is not written (FR-LIB-012).
        if (!snapshot()) return failedClose()
        return try {
            document.save()
            forgetKept()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.e("AnnotateSession", "save on close failed", failed)
            failedClose()
        }
    }

    /**
     * Every annotation of the document as it is now, saved or not, for a recovery copy when the save on close keeps failing (A7-011).
     * It is read after [finish] has failed, so the list is the one the person would have saved.
     */
    suspend fun unsavedAnnotations(): List<PdfAnnotation> = allAnnotations()

    /**
     * Starts the keep again: it runs once no change has come for [KEEP_DELAY_MS], as a step on the queue, so it reads the annotations
     * in the order the changes were made.
     */
    private fun scheduleKeep() {
        keepJob?.cancel()
        keepJob = scope.launch {
            delay(KEEP_DELAY_MS)
            send(keepStep)
        }
    }

    /** Keeps every annotation of the document if the changes are still unsaved. A failed read or keep is logged; the save still runs. */
    private suspend fun keepNow() {
        if (!document.hasUnsavedChanges()) return
        try {
            keepUnsaved(allAnnotations())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.w("AnnotateSession", "the unsaved annotations could not be kept: ${failed.javaClass.simpleName}")
        }
    }

    /** The changes are in the file, so the kept copy is no longer needed: a keep that is still waiting is dropped too. */
    private suspend fun forgetKept() {
        keepJob?.cancel()
        keepJob = null
        forgetUnsaved()
    }

    /** The close could not write the changes: they stay in the document and on the state, marked unsaved, and the person is told. */
    private fun failedClose(): Boolean {
        mutable.update { it.copy(unsaved = true, message = AnnotateMessage.SAVE_FAILED) }
        return false
    }

    /** Runs the steps still in the queue, in order. A step that fails leaves the document as it was, as it does while the queue runs. */
    private suspend fun drainQueue() {
        while (true) {
            val step = queue.tryReceive().getOrNull() ?: break
            try {
                step()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                OsLog.w("AnnotateSession", "a queued step failed on close: ${failed.javaClass.simpleName}")
            }
        }
    }

    private fun send(step: suspend () -> Unit) {
        queue.trySend(step)
    }

    // ---- Mode, tools and style (state only, or queued when a selected annotation changes) ----

    private suspend fun activate(on: Boolean) {
        if (on) {
            mutable.update { it.copy(active = true, message = null) }
            // The links are outlined from the start, so they are read now; the viewer then reports the pages in view (FR-ANN-013).
            publishLinks()
            return
        }
        // A save that failed keeps the person in annotate mode, so the changes are not left unsaved behind the closed toolbar.
        if (!save(quietWhenClean = true)) return
        mutable.update {
            it.copy(
                active = false,
                draft = null,
                settling = null,
                pending = null,
                selection = null,
                listOpen = false,
                listed = emptyList(),
                links = emptyList(),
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
                voice = null,
                // The arrow tool draws its line with an arrow at the finish. Leaving it puts the finish back to none, so the Line tool
                // does not keep that arrow; the other tools keep the ends the person chose.
                lineEnd = when {
                    tool.lineEnding != PdfLineEnding.NONE -> tool.lineEnding
                    it.tool.lineEnding != PdfLineEnding.NONE -> PdfLineEnding.NONE
                    else -> it.lineEnd
                },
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
        if (s.tool.kind == null || s.tool.kind == AnnotationKind.STAMP || s.tool == AnnotateTool.VOICE) return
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
                val at = AnnotateTextSelection.nearestCharacter(text, action.point)
                if (at == null) {
                    // A scanned page with no text layer has nothing to mark: the person is told, not left with a tool that does nothing.
                    mutable.update { it.copy(message = AnnotateMessage.NO_TEXT_TO_MARK) }
                    return
                }
                markupAnchor = at
                val quads = AnnotateTextSelection.quadsBetween(text, at, at)
                mutable.update { it.copy(draft = AnnotateDraft.Markup(action.page, kind, quads)) }
            }

            AnnotateGesture.ERASE -> {
                eraseAt(action.page, action.point)
            }

            AnnotateGesture.SELECT -> {
                pressSelect(action)
            }

            AnnotateGesture.TAP, AnnotateGesture.POLY, AnnotateGesture.PLACE_IMAGE -> {
                Unit
            }

            AnnotateGesture.PLACE_STAMP, AnnotateGesture.PLACE_VOICE -> {
                Unit
            }
        }
    }

    /**
     * Drops the gesture in progress without writing it: a second finger came down, so the touch is a scroll or a zoom (D3-017). A
     * polyline being built a tap at a time keeps its vertices.
     */
    private suspend fun cancelGesture() {
        stroke = null
        gestureStart = null
        // What the eraser already took before the second finger came down was written, so it is one step like any other erase.
        flushErase()
        mutable.update { if (it.draft == null || it.draft is AnnotateDraft.Poly) it else it.copy(draft = null) }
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

            is AnnotateDraft.Shape -> {
                draft.copy(to = action.point)
            }

            is AnnotateDraft.Markup -> {
                val anchor = markupAnchor ?: return
                val text = charactersOf(draft.page)
                val focus = AnnotateTextSelection.nearestCharacter(text, action.point) ?: return
                draft.copy(quads = AnnotateTextSelection.quadsBetween(text, anchor, focus))
            }

            is AnnotateDraft.Moving -> {
                draft.copy(dx = action.point.x - start.x, dy = action.point.y - start.y)
            }

            is AnnotateDraft.Resizing -> {
                draft.copy(rect = AnnotateGeometry.resizedTo(draft.rect, action.point))
            }

            // A polygon grows by taps, not by drags: a drag over it changes nothing.
            is AnnotateDraft.Poly -> {
                draft
            }
        }
        mutable.update { it.copy(draft = next) }
    }

    private suspend fun release(action: AnnotateAction.Release) {
        val s = mutable.value
        when (s.tool.gesture) {
            AnnotateGesture.POLY -> return tapVertex(action)
            AnnotateGesture.PLACE_IMAGE -> return placePicture(action)
            AnnotateGesture.PLACE_STAMP -> return placeStamp(action)
            AnnotateGesture.PLACE_VOICE -> return placeVoice(action)
            AnnotateGesture.ERASE -> return flushErase()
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

    /**
     * A tap with the stamp tool: a standard stamp is placed by its name, and a custom stamp is written as a text box with its tokens
     * filled in from the moment and place it is placed (FR-ANN-011). A stamp name that is not standard places nothing.
     */
    private suspend fun placeStamp(action: AnnotateAction.Release) {
        val s = mutable.value
        val choice = s.stamp ?: return
        if (action.page !in 0 until pageCount) return
        when (choice) {
            is StampChoice.Standard -> {
                if (!StampCatalogue.isStandard(choice.name)) return
                addAnnotation(
                    PdfAnnotation(
                        id = 0,
                        page = action.page,
                        kind = AnnotationKind.STAMP,
                        rect = AnnotateGeometry.boxAt(action.point, STAMP_WIDTH, STAMP_HEIGHT),
                        color = s.color,
                        opacity = s.opacity,
                        stampName = choice.name,
                        author = s.recent.reviewer,
                    ),
                )
            }

            is StampChoice.Text -> {
                val moment = now()
                val text = DynamicStamp.expand(
                    choice.template,
                    StampContext(date = moment.toLocalDate(), time = moment.toLocalTime(), author = s.recent.reviewer, page = action.page),
                ).trim()
                if (text.isEmpty()) return
                // The page font cannot draw every script; a stamp in one is refused here with the reason, as a typed comment is, rather than
                // by the native writer with a generic refusal (A7b-004).
                if (!FormScripts.canDraw(text)) {
                    mutable.update { it.copy(message = AnnotateMessage.COMMENT_SCRIPT_NOT_DRAWABLE) }
                    return
                }
                addAnnotation(
                    PdfAnnotation(
                        id = 0,
                        page = action.page,
                        kind = AnnotationKind.FREE_TEXT,
                        rect = AnnotateGeometry.boxAt(action.point, STAMP_WIDTH, STAMP_HEIGHT),
                        color = s.color,
                        opacity = s.opacity,
                        contents = text,
                        fontSize = fontSizeFor(s.width),
                        author = s.recent.reviewer,
                    ),
                )
            }
        }
        remember(color = s.color, width = null)
    }

    /** A tap with the voice tool: the tap is where the voice comment will be pinned, once it is recorded (FR-ANN-010). */
    private fun placeVoice(action: AnnotateAction.Release) {
        if (action.page !in 0 until pageCount) return
        mutable.update { it.copy(voice = VoicePlacement(action.page, action.point), settling = null) }
    }

    /** The recording for the placement waiting for it: written as a file attachment pinned there (FR-ANN-010). */
    private suspend fun voiceRecorded(audio: ByteArray) {
        val placed = mutable.value.voice ?: return
        mutable.update { it.copy(voice = null) }
        if (audio.isEmpty()) {
            mutable.update { it.copy(message = AnnotateMessage.VOICE_EMPTY) }
            return
        }
        addAnnotation(
            PdfAnnotation(
                id = 0,
                page = placed.page,
                kind = AnnotationKind.FILE_ATTACHMENT,
                rect = AnnotateGeometry.boxAt(placed.point, VOICE_SIZE, VOICE_SIZE),
                color = reviewerColor(mutable.value),
                author = mutable.value.recent.reviewer,
                attachment = PdfAttachment(name = VOICE_FILE_NAME, mimeType = VOICE_MIME_TYPE, bytes = audio),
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
            // The draft's points are a view of the stroke, which is let go here: the annotation keeps its own copy.
            draft.points.toList()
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
     * A stroke across a line of text is a strike-through of the characters under it, as a text selection would mark them.
     */
    private suspend fun convertToShape(
        raw: PdfAnnotation,
        rawEdit: AnnotateEdit,
        points: List<PdfPoint>,
        opacity: Float,
        width: Float,
    ) {
        val text = charactersOf(raw.page)
        val recognised = SmartPen.recognise(points, AnnotateTextSelection.lineBounds(text)) ?: return
        val shape = (
            if (recognised.kind == RecognisedKind.STRIKE_THROUGH) {
                strikeThroughOf(recognised, raw.page, text, raw.color, opacity)
            } else {
                SmartPen.annotationFor(recognised, raw.page, raw.color, opacity, width)
            }
        ) ?: return
        if (rawEdit.liveId == 0 || !document.remove(raw.page, rawEdit.liveId)) {
            refuse()
            return
        }
        setNumber(rawEdit.live, 0)
        val added = try {
            document.add(shape)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: Exception) {
            // The shape was refused, or the write failed in another way: the rough stroke goes back, so the page is as it was. The
            // rough stroke was already removed above, so any failure here must restore it, not only a refusal (A7b-002).
            val restored = try {
                document.add(raw)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (again: Exception) {
                null
            }
            setNumber(rawEdit.live, restored?.id ?: 0)
            refuse()
            return
        }
        history.record(AnnotateEdit(raw.page, before = raw, after = added, live = newSlot(added.id), rawEdit = rawEdit))
        afterWrite(raw.page, selection = null, touchesLinks = false)
    }

    /**
     * The strike-through a horizontal stroke across text makes (FR-ANN-008): the characters from the one nearest the stroke's
     * start to the one nearest its end, one quad per line, as a text markup. Null when no character lies under the stroke.
     */
    private fun strikeThroughOf(
        shape: RecognisedShape,
        page: Int,
        text: PdfTextQuads,
        color: PdfColor,
        opacity: Float,
    ): PdfAnnotation? {
        val start = shape.start ?: return null
        val end = shape.end ?: return null
        val from = AnnotateTextSelection.nearestCharacter(text, start) ?: return null
        val to = AnnotateTextSelection.nearestCharacter(text, end) ?: return null
        val quads = AnnotateTextSelection.quadsBetween(text, from, to)
        if (quads.isEmpty()) return null
        return PdfAnnotation(
            id = 0,
            page = page,
            kind = AnnotationKind.STRIKE_OUT,
            rect = AnnotateGeometry.boundsOfPoints(quads.flatMap { cornersOf(it) }),
            color = color,
            opacity = opacity,
            quads = quads,
        )
    }

    /** Undoes a smart-pen conversion: the clean shape is removed and the rough stroke written back under its new object number. */
    private suspend fun undoConversion(edit: AnnotateEdit, rawEdit: AnnotateEdit): Boolean {
        val before = edit.before ?: return false
        if (edit.liveId != 0) {
            if (!document.remove(edit.page, edit.liveId)) return false
            setNumber(edit.live, 0)
        }
        setNumber(rawEdit.live, document.add(before).id)
        return true
    }

    /** Redoes a smart-pen conversion: the rough stroke is removed again and the clean shape written under a new object number. */
    private suspend fun redoConversion(edit: AnnotateEdit, rawEdit: AnnotateEdit): Boolean {
        val after = edit.after ?: return false
        if (rawEdit.liveId != 0) {
            if (!document.remove(rawEdit.page, rawEdit.liveId)) return false
            setNumber(rawEdit.live, 0)
        }
        setNumber(edit.live, document.add(after).id)
        return true
    }

    /** A gesture that writes nothing (a drag too small to be a shape) takes its drawn-on-release copy off the screen, which it was given. */
    private fun unsettle() = mutable.update { it.copy(settling = null) }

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
                if (length < AnnotateGeometry.MIN_DRAG) return unsettle()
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
                        lineEnding = mutable.value.lineEnd,
                        lineStart = mutable.value.lineStart,
                        dashed = mutable.value.dashed,
                    ),
                )
                remember(color = color, width = width)
            }

            AnnotationKind.RECTANGLE, AnnotationKind.ELLIPSE -> {
                if (tiny) return unsettle()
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
                        dashed = mutable.value.dashed,
                    ),
                )
                remember(color = color, width = width)
            }

            AnnotationKind.LINK -> {
                // A link needs its address before it can be written, so the box is drawn first and the address typed into it.
                if (tiny) return unsettle()
                mutable.update { it.copy(pending = PendingText(draft.page, box, AnnotationKind.LINK, "")) }
            }

            else -> {
                Unit
            }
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
        val written = writeNew(annotation) ?: return null
        history.record(AnnotateEdit(annotation.page, before = null, after = written, live = newSlot(written.id)))
        afterWrite(annotation.page, selection = null, keepSettling = true, touchesLinks = annotation.kind == AnnotationKind.LINK)
        return written
    }

    /** Writes a new annotation without recording it: the caller records it, as one step with others. Null when MuPDF refused it. */
    private suspend fun writeNew(annotation: PdfAnnotation): PdfAnnotation? {
        val written = try {
            document.add(annotation)
        } catch (refused: PdfAnnotationException) {
            refuse()
            return null
        }
        written.image?.let { pictures[written.id] = it }
        return written
    }

    /** The pages a step changed, each once, in the order they were changed. */
    private fun pagesOf(edit: AnnotateEdit): List<Int> =
        if (edit.members.isEmpty()) listOf(edit.page) else edit.members.map { it.page }.distinct()

    /**
     * Whether a step changed a link: the annotation it was before or after it is a link, or a change of its batch is (FR-ANN-013). A
     * step that changes no link does not read the links again, so a pen stroke reads nothing for them.
     */
    private fun linkChanged(edit: AnnotateEdit): Boolean =
        edit.before?.kind == AnnotationKind.LINK || edit.after?.kind == AnnotationKind.LINK || edit.members.any { linkChanged(it) }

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
        history.record(AnnotateEdit(before.page, before = before, after = after, live = slotOf(before)))
        afterWrite(before.page, selection = after, touchesLinks = before.kind == AnnotationKind.LINK || after.kind == AnnotationKind.LINK)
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
        val slot = slotOf(hit)
        if (!document.remove(page, hit.id)) {
            refuse()
            return
        }
        setNumber(slot, 0)
        erased += AnnotateEdit(page, before = hit, after = null, live = slot)
        val selection = mutable.value.selection
        afterWrite(page, selection = if (selection?.id == hit.id) null else selection, touchesLinks = hit.kind == AnnotationKind.LINK)
    }

    /**
     * Records what one eraser gesture removed as one undoable step, so one undo brings back everything the drag took. Recording each
     * annotation on its own made an undo return one annotation per press and used up the undo steps of a single stroke.
     */
    private suspend fun flushErase() {
        if (erased.isEmpty()) return
        val members = erased.toList()
        erased.clear()
        recordBatch(members)
    }

    /** Whether [annotation] may be removed: a picture whose bytes are not in memory could not be put back by an undo. */
    private fun removable(annotation: PdfAnnotation): Boolean {
        if (isRemovable(annotation)) return true
        mutable.update { it.copy(message = AnnotateMessage.STAMP_NOT_REMOVABLE) }
        return false
    }

    /**
     * Whether an undo could put [annotation] back. A picture stamp needs its picture in memory; a standard stamp is put back from its
     * name, which the file keeps, so it needs nothing else.
     */
    private fun isRemovable(annotation: PdfAnnotation): Boolean =
        annotation.kind != AnnotationKind.STAMP || annotation.image != null || annotation.stampName.isNotEmpty()

    private suspend fun deleteSelection() {
        val selected = mutable.value.selection ?: return
        if (!removable(selected)) return
        val slot = slotOf(selected)
        if (!document.remove(selected.page, selected.id)) {
            refuse()
            return
        }
        setNumber(slot, 0)
        history.record(AnnotateEdit(selected.page, before = selected, after = null, live = slot))
        afterWrite(selected.page, selection = null, touchesLinks = selected.kind == AnnotationKind.LINK)
    }

    private suspend fun confirmText() {
        val pending = mutable.value.pending ?: return
        val text = pending.text.trim()
        // A refused address keeps the box open with the text in it, so the person can correct the address rather than retype it.
        if (pending.kind == AnnotationKind.LINK && text.isNotEmpty() && LinkAddress.normalise(text) == null) {
            mutable.update { it.copy(message = AnnotateMessage.LINK_ADDRESS_INVALID) }
            return
        }
        // A comment in a script the page font cannot draw is refused by the native writer, so it is refused here first: the box stays
        // open with the text in it, and the person can change the words (the page font has no glyph for them).
        if (pending.kind == AnnotationKind.FREE_TEXT && text.isNotEmpty() && !FormScripts.canDraw(text)) {
            mutable.update { it.copy(message = AnnotateMessage.COMMENT_SCRIPT_NOT_DRAWABLE) }
            return
        }
        mutable.update { it.copy(pending = null) }
        if (text.isEmpty()) return
        val editing = pending.editing
        if (pending.kind == AnnotationKind.LINK) {
            val address = LinkAddress.normalise(text) ?: return
            if (editing != null) {
                val before = annotationsOf(pending.page).firstOrNull { it.id == editing } ?: return
                replace(before = before, after = before.copy(linkUri = address))
            } else {
                addAnnotation(
                    PdfAnnotation(id = 0, page = pending.page, kind = AnnotationKind.LINK, rect = pending.rect, linkUri = address),
                )
            }
            return
        }
        if (editing != null) {
            val before = annotationsOf(pending.page).firstOrNull { it.id == editing } ?: return
            replace(before = before, after = before.copy(contents = text))
            return
        }
        val s = mutable.value
        val isNote = pending.kind == AnnotationKind.NOTE
        addAnnotation(
            PdfAnnotation(
                id = 0,
                page = pending.page,
                kind = pending.kind,
                rect = pending.rect,
                // A comment takes its reviewer's colour and name, so each reviewer's comments can be told apart (FR-ANN-009).
                color = if (isNote) reviewerColor(s) else s.color,
                contents = text,
                fontSize = fontSizeFor(s.width),
                callout = if (pending.callout) AnnotateGeometry.defaultCallout(pending.rect, pageHeightOf(pending.page)) else emptyList(),
                author = if (isNote) s.recent.reviewer else "",
                inReplyTo = pending.replyTo ?: 0,
            ),
        )
        remember(color = s.color, width = null)
    }

    /** The colour a reviewer's comments are drawn in, or the colour the person chose when no reviewer name is set (FR-ANN-009). */
    private fun reviewerColor(s: AnnotateUi): PdfColor =
        if (s.recent.reviewer.isBlank()) s.color else CommentThreads.colorOf(s.recent.reviewer)

    /** A reply to the selected annotation: a note placed beside it, whose text is written in the text entry (FR-ANN-009). */
    private fun replyToSelection() {
        val selected = mutable.value.selection ?: return
        val rect = AnnotateGeometry.boxAt(
            PdfPoint(selected.rect.right + REPLY_OFFSET, selected.rect.top),
            AnnotateGeometry.NOTE_SIZE,
            AnnotateGeometry.NOTE_SIZE,
        )
        mutable.update {
            it.copy(pending = PendingText(selected.page, rect, AnnotationKind.NOTE, "", replyTo = selected.id))
        }
    }

    /** Sets the review status of the annotation [id] on [page]: it is one change, and it can be undone (FR-ANN-009). */
    private suspend fun setStatus(page: Int, id: Int, status: ReviewStatus) {
        val before = annotationsOf(page).firstOrNull { it.id == id } ?: return
        if (before.status == status) return
        replace(before = before, after = before.copy(status = status))
    }

    /** Sets the reviewer's name, kept with the styles so it is there the next time the viewer opens (FR-ANN-009). */
    private fun setReviewer(name: String) {
        val next = mutable.value.recent.withReviewer(name)
        mutable.update { it.copy(recent = next) }
        onStylesChanged(next)
    }

    private suspend fun setLineEnds(start: PdfLineEnding, end: PdfLineEnding) {
        mutable.update { it.copy(lineStart = start, lineEnd = end) }
        if (mutable.value.selection != null) {
            restyle { if (it.kind == AnnotationKind.LINE) it.copy(lineStart = start, lineEnding = end) else it }
        }
    }

    private suspend fun setDashed(on: Boolean) {
        mutable.update { it.copy(dashed = on) }
        if (mutable.value.selection != null) {
            restyle { if (it.kind in BORDERED_KINDS) it.copy(dashed = on) else it }
        }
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

    /**
     * Brings the list up to date after a change to [page] alone: only that page is read again, so a stroke on a long document does not
     * read every page. The list stays in page order, as [refreshList] leaves it, with each page's annotations in document order.
     */
    private suspend fun refreshPage(page: Int) {
        val fresh = annotationsOf(page)
        mutable.update { s ->
            s.copy(listed = (s.listed.filter { it.page != page } + fresh).sortedBy { it.page })
        }
    }

    /**
     * Links the plain web addresses written on [page] (FR-ANN-013): each one becomes a link over its text, as one undoable step. An
     * address that a link on the page already opens is not linked again.
     */
    private suspend fun autoLink(page: Int) {
        if (page !in 0 until pageCount) return
        val text = charactersOf(page)
        val linked = annotationsOf(page).filter { it.kind == AnnotationKind.LINK }.map { it.linkUri }.toSet()
        val members = ArrayList<AnnotateEdit>()
        for (url in LinkAddress.findUrlsOnPage(text)) {
            if (url.address in linked) continue
            val quads = AnnotateTextSelection.quadsBetween(text, url.first, url.last)
            if (quads.isEmpty()) continue
            val written = writeNew(
                PdfAnnotation(
                    id = 0,
                    page = page,
                    kind = AnnotationKind.LINK,
                    rect = AnnotateGeometry.boundsOfPoints(quads.flatMap { cornersOf(it) }),
                    linkUri = url.address,
                ),
            ) ?: break
            members += AnnotateEdit(page, before = null, after = written, live = newSlot(written.id))
        }
        if (members.isEmpty()) {
            mutable.update { it.copy(message = AnnotateMessage.NO_LINKS_FOUND) }
            return
        }
        recordBatch(members)
    }

    /**
     * Removes every annotation in the document as one undoable step (FR-ANN-012). A picture stamp whose picture is not in memory stays,
     * since an undo could not put it back; the person is told when some were kept.
     */
    private suspend fun removeAll() {
        val members = ArrayList<AnnotateEdit>()
        var kept = false
        var refused = false
        mutable.update { it.copy(work = AnnotateWork(AnnotateWorkKind.REMOVING, done = 0, total = pageCount)) }
        try {
            pages@ for (page in 0 until pageCount) {
                mutable.update { it.copy(work = AnnotateWork(AnnotateWorkKind.REMOVING, done = page + 1, total = pageCount)) }
                for (annotation in annotationsOf(page)) {
                    if (!isRemovable(annotation)) {
                        kept = true
                        continue
                    }
                    val slot = slotOf(annotation)
                    if (!document.remove(page, annotation.id)) {
                        refused = true
                        break@pages
                    }
                    setNumber(slot, 0)
                    members += AnnotateEdit(page, before = annotation, after = null, live = slot)
                }
            }
        } catch (refusedWrite: PdfAnnotationException) {
            refused = true
        }
        recordBatch(members)
        mutable.update {
            it.copy(
                work = null,
                message = when {
                    refused -> AnnotateMessage.WRITE_REFUSED
                    kept -> AnnotateMessage.SOME_KEPT
                    members.isEmpty() -> AnnotateMessage.NOTHING_TO_REMOVE
                    else -> null
                },
            )
        }
    }

    /**
     * Bakes every annotation into its page, so they stop being annotations and are drawn as part of the page (FR-ANN-012). A flatten
     * cannot be undone, so the history is cleared: its steps name annotations that are no longer there.
     */
    private suspend fun flattenAll() {
        var refused = false
        val flattened = try {
            document.flatten()
        } catch (refusedWrite: PdfAnnotationException) {
            // MuPDF may have flattened some pages before it refused, so the pages are read again whatever happened.
            refused = true
            true
        }
        if (!flattened) {
            mutable.update { it.copy(message = AnnotateMessage.NOTHING_TO_FLATTEN) }
            return
        }
        history.clear()
        pages.clear()
        pictures.clear()
        numbers.clear()
        characters.clear()
        for (page in 0 until pageCount) onPageWritten(page)
        mutable.update {
            it.copy(
                selection = null,
                draft = null,
                settling = null,
                pending = null,
                canUndo = false,
                canRedo = false,
                unsaved = true,
                listed = emptyList(),
                message = if (refused) AnnotateMessage.FLATTEN_REFUSED else AnnotateMessage.FLATTENED,
            )
        }
        if (mutable.value.listOpen) refreshList()
        // Flatten leaves the links in the file (they are not baked into the page), so they are read again from the document.
        publishLinks()
    }

    /**
     * Writes the annotations read from an XFDF or FDF file as one undoable step (FR-ANN-012). An annotation on a page the document does
     * not have is skipped, and so is one MuPDF refuses. A reply keeps no link to a comment of the other file, since its number means
     * nothing here, so an imported comment starts a thread of its own.
     */
    private suspend fun importAll(imported: List<PdfAnnotation>) {
        val members = ArrayList<AnnotateEdit>()
        var skipped = 0
        imported.forEachIndexed { index, annotation ->
            mutable.update { it.copy(work = AnnotateWork(AnnotateWorkKind.IMPORTING, done = index + 1, total = imported.size)) }
            if (annotation.page !in 0 until pageCount || !restorable(annotation)) {
                skipped++
                return@forEachIndexed
            }
            val written = writeNew(annotation.copy(id = 0, inReplyTo = 0))
            if (written == null) {
                skipped++
                return@forEachIndexed
            }
            members += AnnotateEdit(written.page, before = null, after = written, live = newSlot(written.id))
        }
        // An annotation that was skipped is said so: an import that quietly wrote fewer annotations than the file holds is a false success.
        if (members.isEmpty()) {
            mutable.update { it.copy(work = null, message = AnnotateMessage.IMPORT_EMPTY) }
            return
        }
        recordBatch(members)
        mutable.update {
            it.copy(work = null, message = if (skipped > 0) AnnotateMessage.IMPORTED_PARTLY else AnnotateMessage.IMPORTED)
        }
    }

    /**
     * Makes the document hold the annotations of [kept], the copy an earlier session kept of the unsaved ones (A7-011), as one undoable
     * step. The copy is the whole state at the time it was kept, and the file is as it was then, so an annotation the file has and the
     * copy does not was deleted and not saved: it is removed again. One the copy changed is put back as the copy has it, and one the copy
     * has and the file does not is added, its reply pointed at the annotation it answers. A picture or recording the copy lost is not
     * written, and the person is told that some were not restored.
     */
    private suspend fun restoreKept(kept: List<PdfAnnotation>) {
        val present = HashMap<Int, PdfAnnotation>()
        for (page in 0 until pageCount) {
            for (annotation in annotationsOf(page)) if (annotation.id > 0) present[annotation.id] = annotation
        }
        val copied = kept.filter { it.id > 0 }.associateBy { it.id }
        val members = ArrayList<AnnotateEdit>()
        val addedAs = HashMap<Int, Int>()
        var skipped = 0
        var refused = false
        for ((id, current) in present) {
            if (copied.containsKey(id)) continue
            if (!isRemovable(current)) {
                skipped++
                continue
            }
            val slot = slotOf(current)
            if (!document.remove(current.page, id)) {
                refused = true
                break
            }
            setNumber(slot, 0)
            members += AnnotateEdit(current.page, before = current, after = null, live = slot)
        }
        for (annotation in kept.sortedBy { it.id }) {
            if (annotation.page !in 0 until pageCount) {
                skipped++
                continue
            }
            val current = present[annotation.id]
            if (current != null) {
                if (current == annotation) continue
                val applied = try {
                    document.update(annotation)
                } catch (refusedWrite: PdfAnnotationException) {
                    false
                }
                if (!applied) {
                    refused = true
                    continue
                }
                members += AnnotateEdit(current.page, before = current, after = annotation, live = slotOf(current))
                continue
            }
            if (!restorable(annotation)) {
                skipped++
                continue
            }
            val parent = when {
                annotation.inReplyTo <= 0 -> 0
                addedAs.containsKey(annotation.inReplyTo) -> addedAs.getValue(annotation.inReplyTo)
                copied.containsKey(annotation.inReplyTo) && present.containsKey(annotation.inReplyTo) -> annotation.inReplyTo
                else -> 0
            }
            val written = writeNew(annotation.copy(id = 0, inReplyTo = parent))
            if (written == null) {
                refused = true
                continue
            }
            if (annotation.id > 0) addedAs[annotation.id] = written.id
            members += AnnotateEdit(written.page, before = null, after = written, live = newSlot(written.id))
        }
        recordBatch(members)
        mutable.update {
            it.copy(
                work = null,
                message = when {
                    refused -> AnnotateMessage.WRITE_REFUSED
                    skipped > 0 -> AnnotateMessage.IMPORTED_PARTLY
                    members.isEmpty() -> null
                    else -> AnnotateMessage.IMPORTED
                },
            )
        }
    }

    /** Whether [annotation] can be written with what it carries: a stamp needs its picture or a standard name, a recording its audio. */
    private fun restorable(annotation: PdfAnnotation): Boolean = when (annotation.kind) {
        AnnotationKind.STAMP -> annotation.image != null || annotation.stampName.isNotEmpty()
        AnnotationKind.FILE_ATTACHMENT -> annotation.attachment != null
        else -> true
    }

    /** Every annotation of the document, read on the queue, since only the queue reads the document (FR-ANN-012). */
    private suspend fun allAnnotations(): List<PdfAnnotation> = (0 until pageCount).flatMap { annotationsOf(it) }

    private suspend fun undo() {
        val edit = history.peekUndo() ?: return
        val done = try {
            undoStep(edit)
        } catch (refused: PdfAnnotationException) {
            false
        }
        if (!done) {
            refuse()
            return
        }
        history.undone()
        mutable.update { it.copy(settling = null) }
        for (page in pagesOf(edit)) afterWrite(page, selection = null, touchesLinks = linkChanged(edit))
    }

    private suspend fun redo() {
        val edit = history.peekRedo() ?: return
        val done = try {
            redoStep(edit)
        } catch (refused: PdfAnnotationException) {
            false
        }
        if (!done) {
            refuse()
            return
        }
        history.redone()
        mutable.update { it.copy(settling = null) }
        for (page in pagesOf(edit)) afterWrite(page, selection = null, touchesLinks = linkChanged(edit))
    }

    /** Undoes one step: a batch undoes its changes last first; a single change is written back. False when the document refused one. */
    private suspend fun undoStep(edit: AnnotateEdit): Boolean {
        if (edit.members.isNotEmpty()) {
            for (member in edit.members.asReversed()) {
                if (!undoStep(member)) return false
            }
            return true
        }
        val rawEdit = edit.rawEdit
        return if (rawEdit != null) undoConversion(edit, rawEdit) else write(edit, edit.before)
    }

    /** Redoes one step: a batch redoes its changes in the order they were made. False when the document refused one. */
    private suspend fun redoStep(edit: AnnotateEdit): Boolean {
        if (edit.members.isNotEmpty()) {
            for (member in edit.members) {
                if (!redoStep(member)) return false
            }
            return true
        }
        val rawEdit = edit.rawEdit
        return if (rawEdit != null) redoConversion(edit, rawEdit) else write(edit, edit.after)
    }

    /** Records a batch of changes already made, as one undoable step; nothing is recorded for an empty batch. */
    private suspend fun recordBatch(members: List<AnnotateEdit>) {
        if (members.isEmpty()) return
        history.record(AnnotateEdit(members.first().page, before = null, after = null, live = LiveNumber(0), members = members))
        val linked = members.any { linkChanged(it) }
        for (page in members.map { it.page }.distinct()) afterWrite(page, selection = null, touchesLinks = linked)
    }

    /**
     * Makes the document hold [target] for [edit]: removes the annotation when [target] is null, creates it when it is not
     * there, and otherwise updates it. Keeps [AnnotateEdit.liveId] pointing at what is there now.
     */
    private suspend fun write(edit: AnnotateEdit, target: PdfAnnotation?): Boolean {
        if (target == null) {
            if (edit.liveId == 0) return true
            val removed = document.remove(edit.page, edit.liveId)
            if (removed) setNumber(edit.live, 0)
            return removed
        }
        if (edit.liveId == 0) {
            val written = document.add(target)
            setNumber(edit.live, written.id)
            target.image?.let { pictures[written.id] = it }
            return true
        }
        return document.update(target.withId(edit.liveId))
    }

    /** The slot of [annotation], which every step about it shares. An annotation this session has not seen gets a new one. */
    private fun slotOf(annotation: PdfAnnotation): LiveNumber = numbers[annotation.id] ?: newSlot(annotation.id)

    /** A slot for an annotation just written under [number]. The number is kept in [numbers] while the annotation is in the document. */
    private fun newSlot(number: Int): LiveNumber = LiveNumber(number).also { if (number != 0) numbers[number] = it }

    /** Sets the object number of [slot] and keeps [numbers] in step: 0 once the annotation is no longer in the document. */
    private fun setNumber(slot: LiveNumber, number: Int) {
        if (numbers[slot.number] === slot) numbers.remove(slot.number)
        slot.number = number
        if (number != 0) numbers[number] = slot
    }

    /** Writes the changes to the file. False when they were not saved: the version could not be kept, or the file refused. */
    private suspend fun save(quietWhenClean: Boolean): Boolean {
        if (!document.hasUnsavedChanges()) {
            mutable.update {
                it.copy(unsaved = false, message = if (quietWhenClean) null else AnnotateMessage.NOTHING_TO_SAVE)
            }
            return true
        }
        // The version comes first: if it cannot be kept, the file is not written (FR-LIB-012).
        if (!snapshot()) {
            mutable.update { it.copy(message = AnnotateMessage.SAVE_FAILED) }
            return false
        }
        return try {
            document.save()
            mutable.update {
                it.copy(unsaved = false, message = if (quietWhenClean) null else AnnotateMessage.SAVED)
            }
            forgetKept()
            true
        } catch (refused: PdfAnnotationException) {
            mutable.update { it.copy(message = AnnotateMessage.SAVE_FAILED) }
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            // A write that fails for another reason (the disk, a closed file) is a save that failed: the changes stay unsaved and
            // the person is told so, not "a write was refused" with the unsaved mark left on.
            OsLog.e("AnnotateSession", "save failed", failed)
            mutable.update { it.copy(message = AnnotateMessage.SAVE_FAILED) }
            false
        }
    }

    /**
     * After a write to [page]: the page is read again, and the undo state and the unsaved flag follow the change. [touchesLinks] says
     * whether the write changed a link, so the links are listed again; a write that changed none reads none of them.
     */
    private suspend fun afterWrite(page: Int, selection: PdfAnnotation?, keepSettling: Boolean = false, touchesLinks: Boolean) {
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
        if (mutable.value.listOpen) refreshPage(page)
        if (touchesLinks) publishLinks()
    }

    /**
     * Puts the links of the pages in [linkPages] into the state (FR-ANN-013). The pages come from the page cache, so only a page a change
     * dropped from it is read again; a page not changed is taken from memory.
     */
    private suspend fun publishLinks() {
        val areas = ArrayList<LinkArea>()
        for (page in linkPages) {
            for (annotation in annotationsOf(page)) {
                if (annotation.kind == AnnotationKind.LINK) areas += LinkArea(page, annotation.id, annotation.rect)
            }
        }
        mutable.update { it.copy(links = areas) }
    }

    /**
     * The viewer reports the pages it lays out, from [first] to [last]: their links are listed, with one page either side, so an outline
     * is there when a page scrolls in (FR-ANN-013). The links are read now when annotate mode is on.
     */
    private suspend fun pagesInView(first: Int, last: Int) {
        if (first > last) return
        linkPages = max(0, first - LINK_MARGIN_PAGES)..min(pageCount - 1, last + LINK_MARGIN_PAGES)
        if (mutable.value.active) publishLinks()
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

        /** The size of a stamp placed with a tap, in points: a standard stamp's icon box, or a custom stamp's text box. */
        private const val STAMP_WIDTH = 150f
        private const val STAMP_HEIGHT = 50f

        /** The size of the icon a voice comment is pinned with, in points. */
        private const val VOICE_SIZE = 24f

        /** How far to the right of the comment it answers a reply's note sits, in points. */
        private const val REPLY_OFFSET = 6f

        /** The name and media type a voice comment's recording is written with. */
        private const val VOICE_FILE_NAME = "voice-comment.m4a"
        private const val VOICE_MIME_TYPE = "audio/mp4"

        /** The offset that turns a tap with the pen into a two-point dot. */
        private const val DOT_OFFSET = 0.5f

        /** How many pages' annotations and text are kept for the page being worked on and the ones next to it. */
        private const val PAGE_CACHE = 64

        /** How many pages from the start have their links read until the viewer reports the pages in view (FR-ANN-013). */
        private const val LINK_PAGES_AT_START = 8

        /** How many pages either side of the pages in view have their links read, so an outline is there as a page scrolls in. */
        private const val LINK_MARGIN_PAGES = 1

        /** How long the person must pause after a change before the unsaved annotations are kept (A7b-014). */
        private const val KEEP_DELAY_MS = 1_500L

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
