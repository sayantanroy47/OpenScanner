// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfLayer
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfTextRange
import app.openscanner.engine.pdf.viewer.SearchHit

/** Why a PDF document cannot be shown. The screen says so in words and offers nothing to draw. */
enum class ViewerFailure {
    /** The document's file is not where the library says it is. */
    NOT_FOUND,

    /** The document is locked by a password, which the app cannot yet supply. */
    PASSWORD,

    /** The file is not a PDF the reader can open. */
    UNREADABLE,

    /** The file reads as a PDF and has no pages. */
    NO_PAGES,

    /** The parser stopped on the file, so it could not be opened safely (FR-SEC-013). The app itself is unaffected. */
    UNSAFE,

    /**
     * A file from another app that can no longer be read: the other app's permission lasted only while it was open (or the file has
     * gone). Telling the person the file is not a PDF would be wrong; it is opened again from the app that sent it.
     */
    NO_ACCESS,
}

/** The search panel: what was typed, its two options, the hits found so far, and which one is shown. */
data class SearchUi(
    val open: Boolean = false,
    val query: String = "",
    val caseSensitive: Boolean = false,
    val wholeWord: Boolean = false,
    /** A find that treats `é` as `e` and `ö` as `o`, on both sides (A7a-D03). Off by default: it reads every page as a pattern. */
    val ignoreAccents: Boolean = false,
    /** Every hit found so far, in document order. Grows while [running]. */
    val hits: List<SearchHit> = emptyList(),
    /** The index of the hit being shown, or -1 before the first step. */
    val active: Int = -1,
    val running: Boolean = false,
    /** True when the search ended early because a page could not be read; the hits found before it are kept. */
    val stopped: Boolean = false,
)

/** A Fill & Sign problem with the file the person is told about until they dismiss it (R07b-012, R07b-013). */
enum class FillNotice {
    /** The screen stopped, or was left, with values that could not be written to the file; they are still on screen. */
    NOT_SAVED,

    /** A flatten could not replace the file; the screen was read again from the file, which is unchanged. */
    FLATTEN_REFUSED,
}

/** The panels that slide up over the pages. */
enum class ViewerPanel {
    OUTLINE,
    THUMBNAILS,
    GO_TO,
    READING,
    /** The apps the selected text can be sent to: define, translate and the rest (M3 3.2, FR-VWR-005). */
    TEXT_ACTIONS,
}

/**
 * The text the person selected, on one page (M3 3.2, FR-VWR-005): where it is in the page's text, what it says, and the boxes it
 * covers in points, one per line. The handles sit at the first and last boxes.
 */
data class TextSelectionUi(
    val page: Int,
    val range: PdfTextRange,
    val text: String,
    val rects: List<PdfRect>,
)

/** Which end of a selection a handle moves. */
enum class SelectionHandle {
    START,
    END,
}

/** The question for a protected PDF. [refused] is true when the password just given was not accepted. */
data class PasswordPrompt(val refused: Boolean = false)

/**
 * What the viewer shows (M3 3.1, FR-VWR-001 to FR-VWR-004).
 *
 * The tiles themselves are not in here: bitmaps change many times a second while a page is drawn, and they are published on
 * their own flow so the rest of the screen is not redrawn for each one.
 */
data class PdfViewerState(
    val loading: Boolean = true,
    val title: String = "",
    val failure: ViewerFailure? = null,
    val pageCount: Int = 0,
    val viewMode: PdfViewMode = PdfViewMode.DEFAULT,
    /** In spread, the first page sits alone on the right, as a book's cover does. Off, the pages pair up from the first. */
    val coverAlone: Boolean = false,
    /** The size of each page read so far, in points. Pages not in here are drawn at the first page's size. */
    val sizes: Map<Int, PdfSize> = emptyMap(),
    val layout: ViewerLayout? = null,
    val viewportWidth: Float = 0f,
    val viewportHeight: Float = 0f,
    /** Zoom as a factor of fit-width: 1 is 100 %. */
    val zoom: Float = 1f,
    /** True when the zoom was set to fit a whole page (A7a-D01); any other zoom clears it. */
    val fitPage: Boolean = false,
    val scroll: Scroll = Scroll(0f, 0f),
    /** The page the person is reading: the one nearest the middle of the viewport. */
    val currentPage: Int = 0,
    /** The label the current page carries (`iv`, `A-3`), or its number. */
    val currentLabel: String = "",
    /** The outline (bookmarks), or null while it is being read. */
    val outline: List<PdfOutlineItem>? = null,
    /** The panel on screen, if one is open. Only one is. */
    val panel: ViewerPanel? = null,
    /** True when the last go-to text matched no page; the panel says so until it is typed again. */
    val goToMissing: Boolean = false,
    /** The link the person tapped, while they are asked whether to open it; null otherwise. */
    val externalLink: String? = null,
    /** False while the chrome has slid away to read; a tap brings it back. */
    val chromeVisible: Boolean = true,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val search: SearchUi = SearchUi(),
    /** The optional content groups (layers) of the document, empty when it has none or is not a PDF (FR-VWR-013). */
    val layers: List<PdfLayer> = emptyList(),
    /**
     * Safe mode (FR-VWR-018): links in the pages are not followed, and the app runs no script. The person can turn it on from
     * the active-content banner; it is off by default because most documents are only read.
     */
    val safeMode: Boolean = false,
    /** Trim margins (FR-VWR-012): each page is laid out, and drawn, at its content box, not its whole sheet. */
    val trimMargins: Boolean = false,
    /** The content box of each page, found while trim margins are on. A page not in here is laid out whole. */
    val trimBoxes: Map<Int, PdfRect> = emptyMap(),
    /** Annotate mode (M3 3.3): off by default, and it reads as the viewer does when it is off. */
    val annotate: AnnotateUi = AnnotateUi(),
    /**
     * The tool on screen for the library document (M4 4.4): the table selection, the tool sheet's panel. Null when none is open. It
     * and annotate mode own the pages one at a time, and so do the signature layers: while a tool is open they are suspended.
     */
    val proTool: ViewerProTool? = null,
    /** Fill & Sign (M4 4.1): off by default, and it reads as the viewer does when it is off. */
    val fill: FillSignUi = FillSignUi(),
    /** The loupe of Fill & Sign (FR-FRM-002), up while a finger is held down after a long press; null when it is not up. */
    val loupe: FillLoupeUi? = null,
    /** True when the file was opened from outside the library (M3 3.2, FR-VWR-008). */
    val external: Boolean = false,
    /** True once an outside file has been queued to be copied into the library. The copy itself may still fail after this. */
    val addedToLibrary: Boolean = false,
    /** Why an outside file was not queued, until the person dismisses it (A7b-018). Null when there is nothing to say. */
    val addNotice: AddToLibraryResult? = null,
    /** The text of the pages on the screen, for a screen reader (A7-012). A page not in here has not been read yet. */
    val pageText: Map<Int, String> = emptyMap(),
    /** True when annotations kept from a save that failed on the last close are waiting to be restored or discarded (A7-011). */
    val unsavedRecovered: Boolean = false,
    /**
     * True after the file changed under the viewer while annotations were unsaved: they went with the old copy, and the screen says so
     * until the person dismisses it.
     */
    val annotationsDiscarded: Boolean = false,
    /** A Fill & Sign problem with saving the file, until the person dismisses it; null when there is none. */
    val fillNotice: FillNotice? = null,
    /** The sheet that asks what to do with a Fill & Sign save that was refused: save again, leave without saving, or stay (R07b-012). */
    val fillLeaveOpen: Boolean = false,
    /**
     * True when the file carries a signature that is already signed. The app does not check such a signature, so the screen says so until
     * the person dismisses it (A12a-012).
     */
    val signedSignatures: Boolean = false,
    /** The colours the pages are drawn in (M3 3.2, FR-VWR-006). */
    val theme: PdfReadingTheme = PdfReadingTheme.DEFAULT,
    /** True while the screen is kept on (M3 3.2, FR-VWR-006). */
    val keepAwake: Boolean = false,
    /** The text selected on a page, or null when nothing is selected. */
    val selection: TextSelectionUi? = null,
    /** The password question, while a protected PDF is waiting for one; [failure] is [ViewerFailure.PASSWORD] then. */
    val passwordPrompt: PasswordPrompt? = null,
    /** True while a password is remembered for this file, so the reading panel can offer to forget it. */
    val passwordRemembered: Boolean = false,
) {
    /** The size a page is laid out at: its content box with trim margins on, otherwise its whole size; null until it is read. */
    fun layoutSize(page: Int): PdfSize? {
        val size = sizes[page] ?: return null
        val crop = cropOf(page) ?: return size
        return PdfSize(crop.width, crop.height)
    }

    /** The part of a page drawn: its content box while trim margins are on, or null for the whole page. */
    fun cropOf(page: Int): PdfRect? = if (trimMargins) trimBoxes[page] else null
}

/** What the screen asks of the viewer. Every gesture and button becomes one of these. */
sealed interface PdfViewerAction {
    /** The area the pages are drawn in, in pixels; sent when it is laid out and when it changes. */
    data class Viewport(val width: Float, val height: Float) : PdfViewerAction

    /**
     * The content has moved by ([dx], [dy]) pixels of scroll, as a drag or a fling reports it. It is relative, so two reports
     * before the screen has redrawn still add up. [dy] also decides whether the chrome hides or shows.
     */
    data class Moved(val dx: Float, val dy: Float = 0f) : PdfViewerAction

    /** A pinch or a zoom step to [zoom], keeping the content under ([focusX], [focusY]) where it was. */
    data class Zoom(val zoom: Float, val focusX: Float, val focusY: Float) : PdfViewerAction

    /**
     * A pinch that grew or shrank the content by [factor] since the last report, keeping the content under ([focusX], [focusY])
     * where it was. Like [Moved] it is relative: the view model multiplies it onto the zoom it holds, so two pinch reports before
     * the screen has redrawn still add up.
     */
    data class ZoomBy(val factor: Float, val focusX: Float, val focusY: Float) : PdfViewerAction

    /** A double tap at ([x], [y]) on screen: toggles between fit-width and a reading size. */
    data class DoubleTap(val x: Float, val y: Float) : PdfViewerAction

    /** Fit page on: the page being read is zoomed to be whole in the viewport. Off returns to fit-width (A7a-D01). */
    data class FitPage(val on: Boolean) : PdfViewerAction

    /** A single tap at ([x], [y]) on screen: follows a link under it, or shows and hides the chrome. */
    data class Tap(val x: Float, val y: Float) : PdfViewerAction

    /** Goes to a page, [fraction] of the way down it, and records the place left. */
    data class GoTo(val page: Int, val fraction: Float = 0f) : PdfViewerAction

    /**
     * Moves to [page] as the person drags the bottom scrubber. [start] is the first report of a drag: only it records the place
     * the drag began from, so Back returns there and not to every page the drag passed.
     */
    data class Scrub(val page: Int, val start: Boolean) : PdfViewerAction

    /** Goes to a page, a number or a label typed by the person. */
    data class GoToText(val text: String) : PdfViewerAction

    data class OutlineItem(val item: PdfOutlineItem) : PdfViewerAction

    data class ViewMode(val mode: PdfViewMode) : PdfViewerAction

    /** In spread, puts the cover on its own (true) or pairs the pages from the first (false). */
    data class CoverAlone(val on: Boolean) : PdfViewerAction

    /** Opens [panel], or closes the open one when null. */
    data class ShowPanel(val panel: ViewerPanel?) : PdfViewerAction

    /** The thumbnails on screen are pages [first] to [last]; they are drawn first. */
    data class ThumbnailsVisible(val first: Int, val last: Int) : PdfViewerAction

    data object Back : PdfViewerAction

    data object Forward : PdfViewerAction

    data class Search(val open: Boolean) : PdfViewerAction

    data class SearchText(val text: String) : PdfViewerAction

    data class SearchOption(val caseSensitive: Boolean, val wholeWord: Boolean) : PdfViewerAction

    /** The find ignores accents when [on] (A7a-D03). */
    data class SearchAccents(val on: Boolean) : PdfViewerAction

    /** Shows the next hit ([delta] = 1) or the previous one (-1). */
    data class SearchStep(val delta: Int) : PdfViewerAction

    /** The question about an outside link is closed, whether or not the link was opened by the screen. */
    data object ExternalLinkClosed : PdfViewerAction

    /** Shows ([visible]) or hides layer [index]; the pages are drawn again with the layers as they now are (FR-VWR-013). */
    data class LayerVisible(val index: Int, val visible: Boolean) : PdfViewerAction

    /** Turns safe mode on or off (FR-VWR-018): on, taps on links do nothing. */
    data class SafeMode(val enabled: Boolean) : PdfViewerAction

    /** Turns trim margins on or off (FR-VWR-012): on, each page is laid out at its content box. Remembered per document. */
    data class TrimMargins(val on: Boolean) : PdfViewerAction

    /** The document's file was replaced under the viewer by an edit to its embedded files (FR-VWR-014): open it again. */
    data object DocumentChanged : PdfViewerAction

    /** Opens a tool ([tool]), or closes the one open when null. Opening one ends annotate mode (M4 4.4). */
    data class OpenProTool(val tool: ViewerProTool?) : PdfViewerAction

    /** Annotate mode's own actions (M3 3.3): the tool, the gestures, the text and the undo. */
    data class Annotate(val action: AnnotateAction) : PdfViewerAction

    /** Fill & Sign (M4 4.1): the form, the flat-form marks and the stamps. Ignored when the document is not a PDF form or annotable. */
    data class FillSign(val action: FillSignAction) : PdfViewerAction

    /**
     * The loupe moved with the finger (FR-FRM-002). [LoupeRequest.render] says whether the region under the finger is drawn again.
     */
    /** Leaves Fill & Sign: the unsaved values are written first, and [done] is told whether they were, so the screen leaves only then (R07b-012). */
    data class LeaveFillSign(val done: (Boolean) -> Unit) : PdfViewerAction

    /** The leave sheet's Save again: the write is tried once more; [done] is told whether it went through (R07b-012). */
    data class FillSaveAgain(val done: (Boolean) -> Unit) : PdfViewerAction

    /** The leave sheet's Leave without saving: the unsaved values are dropped, the document is closed, and [done] leaves the screen (R07b-012). */
    data class LeaveFillWithoutSaving(val done: () -> Unit) : PdfViewerAction

    /** Opens ([show]) or closes the leave sheet: Stay closes it. */
    data class ShowFillLeave(val show: Boolean) : PdfViewerAction

    /** The screen stopped (went to the background): the unsaved Fill & Sign values are written now, off the main thread (R07b-007). */
    data object FillSaveOnStop : PdfViewerAction

    /** The Fill & Sign notice is dismissed (R07b-007, R07b-013). */
    data object DismissFillNotice : PdfViewerAction

    data class Loupe(val request: LoupeRequest) : PdfViewerAction

    /** The finger lifted, or the gesture was taken by something else: the loupe goes. */
    data object LoupeEnd : PdfViewerAction

    /** A long press at ([x], [y]) on screen: selects the word under it. */
    data class SelectAt(val x: Float, val y: Float) : PdfViewerAction

    /** A selection handle dragged to ([x], [y]) on screen; it snaps to whole words. */
    data class DragSelection(val handle: SelectionHandle, val x: Float, val y: Float) : PdfViewerAction

    /** Selects the whole line the selection starts on. */
    data object SelectLine : PdfViewerAction

    data object ClearSelection : PdfViewerAction

    data class Theme(val theme: PdfReadingTheme) : PdfViewerAction

    data class KeepAwake(val on: Boolean) : PdfViewerAction

    /** The notice that unsaved annotations were discarded when the file changed is dismissed. */
    data object DismissDiscardNotice : PdfViewerAction

    /** The notice that the file's signatures are not checked is dismissed (A12a-012). */
    data object DismissSignedNotice : PdfViewerAction

    /** The person has read why an outside file was not queued (A7b-018). */
    data object DismissAddNotice : PdfViewerAction

    /** Puts back the annotations kept from a save that failed on close, into annotate mode (A7-011). */
    data object RestoreUnsaved : PdfViewerAction

    /** Throws away the annotations kept from a save that failed on close (A7-011). */
    data object DiscardUnsaved : PdfViewerAction

    /** The password typed for a protected PDF; [remember] keeps it, sealed, for the next time. */
    data class SubmitPassword(val password: String, val remember: Boolean) : PdfViewerAction

    /** Copies an outside file into the library through the import queue. */
    data object AddToLibrary : PdfViewerAction

    /** Forgets the password remembered for this file: the next visit asks for it again. */
    data object ForgetPassword : PdfViewerAction

    /** The locked file's "Enter password": puts the password question back on the screen (R.14d). */
    data object AskPassword : PdfViewerAction
}
