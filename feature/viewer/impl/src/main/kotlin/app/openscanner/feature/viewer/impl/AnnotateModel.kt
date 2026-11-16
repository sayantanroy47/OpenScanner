// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.viewer.PdfRect

/** What annotate mode shows (M3 3.3): the tool and style, the annotation selected, and any gesture or text in progress. */
data class AnnotateUi(
    /** True while annotate mode is on. Off, the viewer reads as it always did. */
    val active: Boolean = false,
    val tool: AnnotateTool = AnnotateTool.HIGHLIGHT,
    val color: PdfColor = RecentStyles.DEFAULT_COLORS.first(),
    val width: Float = RecentStyles.DEFAULT_WIDTHS[1],
    /** The opacity new annotations are written with, from 0.1 to 1. A tool starts at its own opacity when it is chosen. */
    val opacity: Float = 1f,
    /** The fill of new closed shapes, or null for none. */
    val fill: PdfColor? = null,
    val recent: RecentStyles = RecentStyles(),
    /** A picture chosen for the image tool, waiting for a tap on the page to be placed. */
    val picture: PdfImage? = null,
    /** The gesture that has just been released and is waiting for the page to be drawn again from the file. */
    val settling: AnnotateDraft? = null,
    /**
     * Whether a finger draws as well as the stylus. On by default, as in Acrobat and Xodo on a phone: one finger draws with the chosen
     * tool and two fingers scroll and zoom (D3-017). Off, one finger scrolls too. The first stylus touch turns it off, so a palm resting
     * on the screen while the pen writes leaves no mark; the Finger chip turns it back on.
     */
    val fingerDraws: Boolean = true,
    /** True once a stylus has touched the page in this session: finger drawing was turned off for palm rejection then, once. */
    val stylusSeen: Boolean = false,
    /** The selected annotation as it is stored, or null. */
    val selection: PdfAnnotation? = null,
    /** The gesture in progress, drawn on top of the page until it is released. */
    val draft: AnnotateDraft? = null,
    /** Text being written for a sticky note or a text box, until it is confirmed or dismissed. */
    val pending: PendingText? = null,
    val listOpen: Boolean = false,
    /** Every annotation in the document, while the list is open. */
    val listed: List<PdfAnnotation> = emptyList(),
    /**
     * The link annotations on the pages in view and one page either side, outlined while annotate mode is on, so a link can be seen and
     * found again (FR-ANN-013). Reading mode draws none: a link is tapped there.
     */
    val links: List<LinkArea> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** True when there are changes the file does not have yet. */
    val unsaved: Boolean = false,
    /** The ends the next or the selected line is drawn with: its start, and its finish (FR-ANN-007). */
    val lineStart: PdfLineEnding = PdfLineEnding.NONE,
    val lineEnd: PdfLineEnding = PdfLineEnding.NONE,
    /** True when the next or the selected border is dashed (FR-ANN-007). */
    val dashed: Boolean = false,
    /** The stamp the stamp tool places: a standard stamp or a custom text stamp (FR-ANN-011). */
    val stamp: StampChoice? = null,
    /** Where a voice comment is being recorded: the page and point it will be pinned to (FR-ANN-010). */
    val voice: VoicePlacement? = null,
    /** The review statuses the comments list shows; empty for all of them (FR-ANN-009). */
    val commentStatuses: Set<ReviewStatus> = emptySet(),
    /** The reviewer whose comments the list shows, or null for all of them (FR-ANN-009). */
    val commentAuthor: String? = null,
    /** The order of the comments list (FR-ANN-009). */
    val commentSort: ThreadSort = ThreadSort.PAGE,
    val message: AnnotateMessage? = null,
    /** A change over the whole document while it runs (Remove all, an import), with how far it has got; null when none runs (R.14d2). */
    val work: AnnotateWork? = null,
)

/** What a change over the whole document is doing (R.14d2). */
enum class AnnotateWorkKind {
    /** Remove all: page by page. */
    REMOVING,

    /** An XFDF or FDF import: annotation by annotation. */
    IMPORTING,
}

/**
 * A change over the whole document while it runs: [done] of [total] pages (removing) or annotations (importing). The screen shows it as
 * real progress ("Page 3 of 12"), never as a bare "working" line.
 */
data class AnnotateWork(val kind: AnnotateWorkKind, val done: Int, val total: Int) {
    /** How far it has got, from 0 to 1. Zero while there is nothing to count. */
    val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
}

/** Where a voice comment will be pinned: the page and the point the person tapped (FR-ANN-010). */
data class VoicePlacement(val page: Int, val point: PdfPoint)

/** A link annotation as the annotate layer outlines it: its object number [id], on [page], with its box in page points (FR-ANN-013). */
data class LinkArea(val page: Int, val id: Int, val rect: PdfRect)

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

    /** A polyline or polygon being built, one vertex a tap. */
    data class Poly(override val page: Int, val kind: AnnotationKind, val vertices: List<PdfPoint>) : AnnotateDraft
}

/** Text being written: a new sticky note or text box at [rect], or the contents of an annotation being edited ([editing]). */
data class PendingText(
    val page: Int,
    val rect: PdfRect,
    val kind: AnnotationKind,
    val text: String,
    val editing: Int? = null,
    /** True when the text box is a callout: it is written with a leader line from its corner (FR-ANN-007). */
    val callout: Boolean = false,
    /** The object number of the comment this note answers, or null for a comment of its own (FR-ANN-009). */
    val replyTo: Int? = null,
)

/** What annotate mode can be told to do. Every control becomes one of these. */
sealed interface AnnotateAction {
    data class Activate(val on: Boolean) : AnnotateAction
    data class SelectTool(val tool: AnnotateTool) : AnnotateAction
    data class SetColor(val color: PdfColor) : AnnotateAction
    data class SetWidth(val width: Float) : AnnotateAction
    data class SetOpacity(val opacity: Float) : AnnotateAction
    data class SetFill(val color: PdfColor?) : AnnotateAction
    data object ToggleFingerDraws : AnnotateAction

    /** A stylus touched the page: the first time, finger drawing is turned off so a resting palm draws nothing (D3-017). */
    data object StylusSeen : AnnotateAction

    /** The gesture in progress became a two-finger scroll or zoom: what it drew so far is dropped, and nothing is written. */
    data object CancelGesture : AnnotateAction
    data object FinishShape : AnnotateAction
    data object SaveFavourite : AnnotateAction
    data class UseFavourite(val index: Int) : AnnotateAction
    data class RemoveFavourite(val index: Int) : AnnotateAction
    data class PictureChosen(val picture: PdfImage?) : AnnotateAction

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

    /** The ends of a line: its start and its finish (FR-ANN-007). Applied to the selected line too. */
    data class SetLineEnds(val start: PdfLineEnding, val end: PdfLineEnding) : AnnotateAction

    /** Whether borders are dashed (FR-ANN-007). Applied to the selected annotation too. */
    data class SetDashed(val on: Boolean) : AnnotateAction

    /** The stamp the stamp tool places next, or null for none (FR-ANN-011). */
    data class ChooseStamp(val stamp: StampChoice?) : AnnotateAction

    /** The voice comment recorded for the placement waiting for it (FR-ANN-010). An empty recording places nothing. */
    class VoiceRecorded(val audio: ByteArray) : AnnotateAction

    /** The recording was cancelled: the placement waiting for it is dropped (FR-ANN-010). */
    data object CancelVoice : AnnotateAction

    /** The reviewer's name, the author of the comments and stamps made from now on (FR-ANN-009). */
    data class SetReviewer(val name: String) : AnnotateAction

    /** A reply to the selected annotation, written in the text entry (FR-ANN-009). */
    data object ReplyToSelection : AnnotateAction

    /** The review status of the annotation with [id] on [page] (FR-ANN-009). */
    data class SetStatus(val page: Int, val id: Int, val status: ReviewStatus) : AnnotateAction

    /** Which comments the list shows: the statuses (empty for all) and the reviewer (null for all) (FR-ANN-009). */
    data class SetCommentFilter(val statuses: Set<ReviewStatus>, val author: String?) : AnnotateAction

    data class SetCommentSort(val sort: ThreadSort) : AnnotateAction

    /** Links the plain web addresses written on [page] (FR-ANN-013). */
    data class AutoLink(val page: Int) : AnnotateAction

    /**
     * The pages the viewer lays out now, from [first] to [last]. The session reads the links of these pages and of one page either side,
     * so the annotate layer can outline them without reading every page of a long document (FR-ANN-013).
     */
    data class PagesInView(val first: Int, val last: Int) : AnnotateAction

    /** Removes every annotation in the document, as one undoable step (FR-ANN-012). Stamps whose picture is not in memory stay. */
    data object RemoveAll : AnnotateAction

    /** Bakes every annotation into its page, so they stop being annotations (FR-ANN-012). Cannot be undone. */
    data object FlattenAll : AnnotateAction

    /** Writes the annotations read from an XFDF or FDF file, as one undoable step (FR-ANN-012). Empty when none were read. */
    data class Import(val annotations: List<PdfAnnotation>) : AnnotateAction

    /**
     * Makes the document hold exactly [annotations], the copy an earlier session kept of the unsaved annotations (A7-011): what the file
     * has and the copy does not is removed, what differs is put back as the copy has it, and what is missing is added. One undoable step.
     */
    data class RestoreKept(val annotations: List<PdfAnnotation>) : AnnotateAction

    /** Hands every annotation of the document, read now, to [onReady] (FR-ANN-012): the exchange files are written from it. */
    class Export(val onReady: (List<PdfAnnotation>) -> Unit) : AnnotateAction
}

/** The messages annotate mode can show. The screen says each one in words. */
enum class AnnotateMessage {
    SAVED,
    SAVE_FAILED,
    WRITE_REFUSED,
    NOTHING_TO_SAVE,

    /** A picture from an earlier session cannot be removed: its picture is not in memory to put back if the removal is undone. */
    STAMP_NOT_REMOVABLE,
    PICTURE_UNREADABLE,

    /** The address typed for a link is not a web address the app can open (FR-ANN-013). */
    LINK_ADDRESS_INVALID,

    /** A comment has a letter the page font cannot draw, so it would be refused on save: the box stays open with the text (CROSS-E4). */
    COMMENT_SCRIPT_NOT_DRAWABLE,

    /** The page has no plain web address to link (FR-ANN-013). */
    NO_LINKS_FOUND,

    /** There is nothing to remove (FR-ANN-012). */
    NOTHING_TO_REMOVE,

    /** Some annotations were kept: a stamp whose picture is not in memory cannot be put back by an undo (FR-ANN-012). */
    SOME_KEPT,

    /** The file held no annotations that could be read (FR-ANN-012). */
    IMPORT_EMPTY,

    /** Some annotations of an import or a restore were not written: a picture or a recording is missing, or the page is not there. */
    IMPORTED_PARTLY,

    /** The annotations were read from the file and written to the document (FR-ANN-012). */
    IMPORTED,

    /** Every annotation was baked into its page (FR-ANN-012). */
    FLATTENED,

    /** The document refused to flatten its annotations (FR-ANN-012). */
    FLATTEN_REFUSED,

    /** The voice comment recording was empty, so nothing was pinned (FR-ANN-010). */
    VOICE_EMPTY,

    /** A text markup tool was used on a page with no text to mark, such as a scan without a text layer (FR-ANN-001). */
    NO_TEXT_TO_MARK,

    /** Flatten was asked with no annotations in the document, so there was nothing to bake (FR-ANN-012). */
    NOTHING_TO_FLATTEN,
}
