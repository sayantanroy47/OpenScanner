// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.viewer.PdfRect

/** What annotate mode shows (M3 3.3): the tool and style, the annotation selected, and any gesture or text in progress. */
data class AnnotateUi(
    /** True while annotate mode is on. Off, the viewer reads as it always did. */
    val active: Boolean = false,
    val tool: AnnotateTool = AnnotateTool.HIGHLIGHT,
    val color: PdfColor = RecentStyles.DEFAULT_COLORS.first(),
    val width: Float = RecentStyles.DEFAULT_WIDTHS[1],
    val recent: RecentStyles = RecentStyles(),
    /** Whether a finger draws as well as the stylus. Off, a finger still scrolls and zooms. */
    val fingerDraws: Boolean = false,
    /** The selected annotation as it is stored, or null. */
    val selection: PdfAnnotation? = null,
    /** The gesture in progress, drawn on top of the page until it is released. */
    val draft: AnnotateDraft? = null,
    /** Text being written for a sticky note or a text box, until it is confirmed or dismissed. */
    val pending: PendingText? = null,
    val listOpen: Boolean = false,
    /** Every annotation in the document, while the list is open. */
    val listed: List<PdfAnnotation> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** True when there are changes the file does not have yet. */
    val unsaved: Boolean = false,
    val message: AnnotateMessage? = null,
)

/** A gesture in progress, on [page], in page points. */
sealed interface AnnotateDraft {
    val page: Int

    /** A freehand stroke as it is drawn; [width] is the width it will be stored with. */
    data class Ink(override val page: Int, val points: List<PdfPoint>, val width: Float, val opacity: Float) : AnnotateDraft

    /** A shape or a text box dragged from one corner to the other. */
    data class Shape(override val page: Int, val kind: AnnotationKind, val from: PdfPoint, val to: PdfPoint) : AnnotateDraft

    /** Text the markup covers, as the quads it will be stored with. */
    data class Markup(override val page: Int, val kind: AnnotationKind, val quads: List<PdfQuad>) : AnnotateDraft

    /** The selected annotation being moved by ([dx], [dy]) points. */
    data class Moving(override val page: Int, val annotation: PdfAnnotation, val dx: Float, val dy: Float) : AnnotateDraft

    /** The selected annotation being resized to [rect]. */
    data class Resizing(override val page: Int, val annotation: PdfAnnotation, val rect: PdfRect) : AnnotateDraft
}

/** Text being written: a new sticky note or text box at [rect], or the contents of an annotation being edited ([editing]). */
data class PendingText(
    val page: Int,
    val rect: PdfRect,
    val kind: AnnotationKind,
    val text: String,
    val editing: Int? = null,
)

/** What annotate mode can be told to do. Every control becomes one of these. */
sealed interface AnnotateAction {
    data class Activate(val on: Boolean) : AnnotateAction
    data class SelectTool(val tool: AnnotateTool) : AnnotateAction
    data class SetColor(val color: PdfColor) : AnnotateAction
    data class SetWidth(val width: Float) : AnnotateAction
    data object ToggleFingerDraws : AnnotateAction

    /** A pointer went down on [page] at [point], with its [pressure] and whether it is a stylus. */
    data class Press(val page: Int, val point: PdfPoint, val pressure: Float, val stylus: Boolean) : AnnotateAction
    data class Drag(val page: Int, val point: PdfPoint, val pressure: Float) : AnnotateAction
    data class Release(val page: Int, val point: PdfPoint) : AnnotateAction
    data class Select(val page: Int, val id: Int) : AnnotateAction
    data class ShowList(val show: Boolean) : AnnotateAction
    data object DeleteSelection : AnnotateAction
    data object EditSelection : AnnotateAction
    data class TextChanged(val text: String) : AnnotateAction
    data object ConfirmText : AnnotateAction
    data object DismissText : AnnotateAction
    data object Undo : AnnotateAction
    data object Redo : AnnotateAction
    data object Save : AnnotateAction
    data object DismissMessage : AnnotateAction
}

/** The messages annotate mode can show. The screen says each one in words. */
enum class AnnotateMessage {
    SAVED,
    SAVE_FAILED,
    WRITE_REFUSED,
    NOTHING_TO_SAVE,
}
