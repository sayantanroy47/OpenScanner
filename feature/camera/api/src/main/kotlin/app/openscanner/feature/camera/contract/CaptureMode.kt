package app.openscanner.feature.camera.contract

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode

/**
 * One capture mode (IMPLEMENTATION PLAN 3.3 `CaptureMode`).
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
     * ID cards are ISO/IEC 7810 ID-1 (85.6 x 54 mm, ratio 1.585); receipts are tall and narrow.
     * Phase 5's detector turns this into a prior; until then it shapes the guide and the post-check.
     */
    val preferredAspectRatio: Float? get() = null

    /** True when the page is expected to fill the frame edge to edge (whiteboards, slides). */
    val toleratesGlare: Boolean get() = false

    /** The paper a finished page is composed onto, when the mode composes at true size. */
    val compositionPaper: PaperPreset? get() = null

    /** How many pages one logical item needs before it is complete (ID cards: 2). */
    val pagesPerItem: Int get() = 1

    /** Called after a page's original is safely on disk. Return false to reject the capture. */
    suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean = true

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

    /** Removes a page; a book mode uses it after splitting a spread. */
    suspend fun removePage(pageId: PageId)

    /** Rewrites the page order; a right-to-left book reverses it here. */
    suspend fun reorderPages(orderedIds: List<PageId>)

    /** Sets a page's filter, which is how a mode applies its default look. */
    suspend fun setFilter(pageId: PageId, filterId: String)

    /** Records the document type the mode recognised. */
    suspend fun setDocumentType(docType: DocumentType, confidence: Float?)
}

/**
 * The modes available in this build (IMPLEMENTATION PLAN 3.3).
 *
 * A registry rather than a multibinding, because the app has no annotation processor (see
 * `AppContainer`): the shell hands the list in, and each `capture:*` module contributes one entry.
 * The camera shows whatever is registered, in order, so Phase 8 adds modes by adding modules.
 */
class CaptureModeRegistry(private val modes: List<CaptureMode>) {
    init {
        require(modes.map { it.id }.toSet().size == modes.size) {
            "Two capture modes share an id: ${modes.map { it.id }}"
        }
    }

    val all: List<CaptureMode> get() = modes

    /** The mode a session runs in; falls back to the first registered mode. */
    fun byId(id: String?): CaptureMode =
        modes.firstOrNull { it.id == id }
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
    final override val toleratesGlare: Boolean = false,
    final override val compositionPaper: PaperPreset? = null,
    final override val pagesPerItem: Int = 1,
) : CaptureMode