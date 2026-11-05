// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.contract

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode

/**
 * One capture mode (ADR-0014 `CaptureMode`).
 *
 * A mode is a *configuration of the one detection pipeline*, never a second pipeline: it changes the
 * detector's priorities, the guide the user sees, the default filter and document type, and the
 * post-processing that runs when the session finishes. The camera core does not know which modes
 * exist, which is what lets Phase 8 add five of them without touching it.
 *
 * The interface is deliberately declarative. A mode that needs to *do* something during capture
 * overrides [onCaptured] or [onSessionFinished]; anything more invasive is a sign the behaviour
 * belongs in the core behind a mode-independent switch.
 */
interface CaptureMode {
    val info: CaptureModeInfo

    /** The mode's id, matching [info]; used as the registry key and in the persisted session. */
    val id: String get() = info.id

    /**
     * The aspect ratio the detector prefers, or null for "any rectangle".
     *
     * ID cards are ISO/IEC 7810 ID-1 (85.60 x 53.98 mm, ratio 1.586); receipts are tall and narrow.
     * Phase 5's detector turns this into a prior; until then it shapes the guide and the post-check.
     */
    val preferredAspectRatio: Float? get() = null

    /**
     * How far from [preferredAspectRatio] a page may be before it counts against the detection, as a factor: a receipt
     * of 3 with a spread of 2 accepts anything from 1:1.5 to 1:6, while a card of 1.585 with a spread of 1.1 does not.
     */
    val aspectSpread: Float get() = 1f

    /**
     * True for a mode whose subject is a code and not a page (M1 1.7-08): the camera reads every analysis frame for
     * barcodes, shows what it found, and takes no photograph - there is no shutter and no page to keep.
     */
    val readsBarcodes: Boolean get() = false

    /**
     * False for a mode that reads what the camera sees and keeps nothing (M1 1.15-01): Text grab takes a still, reads it and
     * offers the lines to copy or share. No page is added to the session, and no document is made from it.
     */
    val createsDocument: Boolean get() = true

    /**
     * True for a mode whose subject is turned page by page with the phone left alone (M1 1.17-02): the camera offers a
     * hands-free switch and, when it is on, takes each page when the picture settles after a page turn.
     */
    val pageTurnCapture: Boolean get() = false

    /** True when the page is expected to fill the frame edge to edge (whiteboards, slides). */
    val toleratesGlare: Boolean get() = false

    /** The paper a finished page is composed onto, when the mode composes at true size. */
    val compositionPaper: PaperPreset? get() = null

    /** How many pages one logical item needs before it is complete (ID cards: 2). */
    val pagesPerItem: Int get() = 1

    /**
     * What the camera should tell the person before the next capture, as a key the camera maps to a string, or null
     * for "nothing beyond the usual guidance". [pagesCaptured] is how many pages this camera session has taken, without the
     * pages a reopened document already had (the pages [CaptureContext.capturedThisSession] lists); an ID card says "front"
     * at 0 and "flip the card" at 1, which is how a two-sided item is walked through without a wizard.
     */
    fun promptKey(pagesCaptured: Int): String? = null

    /**
     * True when the session ends on the shutter and opens the ID photo maker on its picture instead of the review screen
     * (M1 1.20-02).
     */
    val opensIdPhotoMaker: Boolean get() = false

    /**
     * True when the mode's shots are overlapping pieces of one long thing, taken top to bottom (M1 1.18-02): the camera shows
     * the bottom of the last piece at the top of the viewfinder, so the next one is taken repeating it.
     */
    val joinsPieces: Boolean get() = false

    /**
     * True when the mode replaces the shot's crop with its own as soon as it hears of the shot (a book spread, cut into its
     * two halves at the gutter): the camera then does not show the shot on its crop first, because an outline the person
     * adjusted there would be thrown away without a word (A1-013).
     */
    val cutsOwnCrop: Boolean get() = false

    /** Called after a page's original is safely on disk. Return false to reject the capture. */
    suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean = true

    /**
     * Called when the page [by], just captured and accepted, has taken the place of [replaced] (a retake from the tray). A mode
     * that remembers something about each page, such as which side of an ID card it is, moves it to the new page here.
     */
    suspend fun onReplaced(context: CaptureContext, replaced: PageId, by: PageId) = Unit

    /**
     * Called when the user finishes the session, before the document leaves draft state. This is
     * where a mode composes pages (an ID card's front and back onto one sheet) or splits a spread.
     */
    suspend fun onSessionFinished(context: CaptureContext) = Unit
}

/**
 * What a mode is allowed to do to a session.
 *
 * The host owns storage and the document; the mode only asks. Keeping the surface this small means a
 * plug-in cannot corrupt a document, and every operation stays testable without a camera.
 */
interface CaptureContext {
    val documentId: DocumentId
    val mode: SourceMode
    val docType: DocumentType
    val pageCount: Int

    /**
     * The pages captured so far, in order.
     *
     * A mode needs the order and not just the count because a split has to insert next to the page it
     * split, and a reversal has to know what it is reversing.
     */
    fun pageIds(): List<PageId>

    /**
     * The pages taken in this camera session, in order: [pageIds] without the pages a reopened document already had.
     * A mode that composes at the end of a session works on these, so adding a page to an old document does not
     * compose the old pages a second time.
     */
    fun capturedThisSession(): List<PageId>

    /** The page just captured, or null when the session is empty. */
    fun lastPageId(): PageId

    /** A page's original image, so a mode can read what it just captured. */
    fun originalPathOf(pageId: PageId): String

    /**
     * Copies a page, original included, and returns the copy's id.
     *
     * A book spread becomes two pages by giving one capture two crops, and a page's crop is its own -
     * so the second page has to be a second page. The copy shares nothing mutable with the original:
     * its recipe is its own, so cropping one half leaves the other alone.
     *
     * Null when the copy could not be made, which a mode treats as "leave the capture as one page"
     * rather than as a failure: a spread that stayed whole is recoverable, and a lost capture is not.
     */
    suspend fun duplicatePage(pageId: PageId): PageId?

    /**
     * Tells the person something about the shot just taken, as a key the camera maps to a string, shown in place of the
     * mode's prompt until the next shot (a passport page whose zone is not in view, M1 1.14). A note never refuses a shot.
     */
    fun note(key: String) = Unit

    /**
     * Joins [pageIds] (overlapping pieces of one long page, top to bottom) into one tall page that takes the place of the
     * first; returns it, or null when they could not be joined, and the pieces then stay as they are (M1 1.18-02).
     */
    suspend fun stitch(pageIds: List<PageId>): PageId? = null

    /**
     * A small upright luminance picture of a page's original, no longer than [maxEdgePx] on its long side, for a mode
     * that has to look at what it captured (the book mode finds the gutter this way). Null when the original cannot be read.
     */
    suspend fun lumaOf(pageId: PageId, maxEdgePx: Int): app.openscanner.engine.imaging.LumaImage?

    /**
     * Lays the rendered pages named in [placements] onto one sheet of [paper], each at its place and size in
     * millimetres, and adds the sheet to the document as a new page. Returns the new page, or null when the sheet could
     * not be made - which a mode treats as "leave the pages as they are", because two good pages are better than none.
     * Nothing is removed: the pages that were composed stay, and the mode decides what to do with them.
     */
    suspend fun composeSheet(paper: PaperPreset, placements: List<app.openscanner.core.model.SheetPlacement>): PageId?

    /** Sets a page's paper geometry (FR-EDT-006). */
    suspend fun setPageSize(pageSize: app.openscanner.core.model.PageSize)

    /** Renames the document, which is how a decoded barcode becomes the record's name. */
    suspend fun setTitle(title: String)

    /** Removes a page; a book mode uses it after splitting a spread. */
    suspend fun removePage(pageId: PageId)

    /** Rewrites the page order; a right-to-left book reverses it here. */
    suspend fun reorderPages(orderedIds: List<PageId>)

    /**
     * Combines the shots [pageIds] (two to four of one picture) into one page without the glare any one of them has, which
     * takes the place of the first; returns the new page, or null when they could not be combined (they do not look like
     * one picture, or this build cannot). A mode treats null as "keep the shots": three imperfect pages are better than
     * none (M1 1.20-01).
     */
    suspend fun fuseGlare(pageIds: List<PageId>): PageId?

    /**
     * Evidence mode's note for this session (M1 1.23-02): asks the host to record where the phone is, once, and whether the
     * pages are stamped. Returns the text of the stamp to draw on each page, or null when none is wanted - and always null in a
     * build or a session that has no evidence support.
     */
    suspend fun noteEvidence(): String?

    /** Sets a page's filter, which is how a mode applies its default look. */
    suspend fun setFilter(pageId: PageId, filterId: String)

    /**
     * Gives a page the recipe operations [ops] (M1 1.17): the clean-up a mode wants on every page it takes, such as
     * straightening a book's curved lines. The person can switch each off in review.
     */
    suspend fun setRecipeOps(pageId: PageId, ops: List<app.openscanner.core.model.RecipeOp>)

    /** Records the document type the mode recognised. */
    suspend fun setDocumentType(docType: DocumentType, confidence: Float?)

    /**
     * Sets a page's crop, as fractions of the frame.
     *
     * The Book mode's spread splitting is why this exists: a photographed spread is two pages, and the
     * only honest way to make two pages out of it is to give the one capture two crops. It is a crop
     * rather than a destructive slice because nothing in this app writes over an original (ARD 7.2),
     * so a wrongly-split spread is recoverable.
     */
    suspend fun setCrop(pageId: PageId, quad: Quad)

    /**
     * A page's crop as it is now, as fractions of the frame, or null when it has none or this context cannot say. For a shot
     * the camera just took this is the part of the picture the viewfinder showed (for a mode that [CaptureMode.cutsOwnCrop])
     * or the page it found: the book mode splits a spread inside it, so neither half takes in what the person never framed.
     */
    suspend fun cropOf(pageId: PageId): Quad? = null
}

/**
 * The modes available in this build (ADR-0014).
 *
 * A registry rather than a multibinding, because the app has no annotation processor (see
 * `AppContainer`): the shell hands the list in, and each `capture:*` module contributes one entry.
 * The camera shows whatever is registered, in order, so Phase 8 adds modes by adding modules.
 */
class CaptureModeRegistry(
    private val modes: List<CaptureMode>,
    /** The mode a session starts in when nothing asks for another; the first registered mode when null. */
    private val defaultId: String? = null,
) {
    init {
        require(modes.map { it.id }.toSet().size == modes.size) {
            "Two capture modes share an id: ${modes.map { it.id }}"
        }
        require(defaultId == null || modes.any { it.id == defaultId }) {
            "The default capture mode $defaultId is not registered: ${modes.map { it.id }}"
        }
    }

    val all: List<CaptureMode> get() = modes

    /** The mode a session runs in; falls back to the default mode. */
    fun byId(id: String?): CaptureMode =
        modes.firstOrNull { it.id == id }
            ?: modes.firstOrNull { it.id == defaultId }
            ?: modes.firstOrNull()
            ?: error("No capture modes registered")

    fun default(): CaptureMode = byId(null)
}

/**
 * A mode that only describes itself.
 *
 * Most modes are pure configuration, so they extend this instead of implementing every hook. It also
 * keeps the interface's growth honest: when a mode needs behaviour, the hook it overrides shows up
 * in that mode's diff.
 */
abstract class ConfigOnlyCaptureMode(
    final override val info: CaptureModeInfo,
    final override val preferredAspectRatio: Float? = null,
    final override val aspectSpread: Float = 1f,
    final override val toleratesGlare: Boolean = false,
    final override val compositionPaper: PaperPreset? = null,
    final override val pagesPerItem: Int = 1,
    final override val readsBarcodes: Boolean = false,
    final override val createsDocument: Boolean = true,
    final override val pageTurnCapture: Boolean = false,
) : CaptureMode
