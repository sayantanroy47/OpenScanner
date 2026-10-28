// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.capture.SplitGroup
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.data.trash.addPages
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.camera.CameraModeSettings
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.filter.AutoEnhance
import app.openscanner.core.domain.imaging.Guidance
import app.openscanner.core.domain.imaging.GuidanceEngine
import app.openscanner.core.domain.imaging.GuidanceScores
import app.openscanner.core.domain.imaging.Luma
import app.openscanner.core.domain.imaging.SheetComposer
import app.openscanner.core.domain.imaging.StillGeometry
import app.openscanner.core.domain.imaging.StillOutline
import app.openscanner.core.domain.stack.ContinuousPolicy
import app.openscanner.core.domain.stack.Duplex
import app.openscanner.core.domain.stack.DuplicateGuard
import app.openscanner.core.domain.stack.LumaCrop
import app.openscanner.core.domain.stack.PageReading
import app.openscanner.core.domain.stack.PageTurnPolicy
import app.openscanner.core.domain.stack.PatchT
import app.openscanner.core.domain.stack.PerceptualHash
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.domain.stack.SessionSplit
import app.openscanner.core.model.CameraState
import app.openscanner.core.model.CaptureSession
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Quad
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.SheetPlacement
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TrashItemId
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionHints
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.LumaPool
import app.openscanner.engine.imaging.QuadRefiner
import app.openscanner.engine.imaging.QuadSmoother
import app.openscanner.engine.imaging.shrunkTo
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.EvidenceCapture
import app.openscanner.feature.camera.contract.LiveTextLine
import app.openscanner.feature.camera.contract.TextGrabOutcome
import app.openscanner.feature.camera.contract.TextGrabber
import app.openscanner.feature.camera.impl.barcode.BarcodeReadTracker
import app.openscanner.feature.camera.impl.facade.CameraFacade
import app.openscanner.feature.camera.impl.facade.CaptureResult
import app.openscanner.feature.camera.impl.facade.CapturedStill
import app.openscanner.feature.camera.impl.facade.LensOption
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock

/**
 * The capture session's state machine (FR-CAP-009, FR-CAP-010, FR-CAP-011).
 *
 * This class is the part of the camera that must be right without a device, so it holds every rule
 * that is not CameraX's business:
 *
 * - a session is a draft document from the first frame, so a process death is recoverable;
 * - a page exists only after its original is on disk;
 * - the tray's order is the document's order;
 * - finishing promotes the draft; abandoning deletes it.
 */
data class CameraUiState(
    val camera: CameraState = CameraState.Idle,
    val session: CaptureSession? = null,
    val modes: List<CaptureMode> = emptyList(),
    val activeModeId: String = "",
    val busy: Boolean = false,
    /** The page the tray is showing large, for a quick check after a capture. */
    val focusedPageId: PageId? = null,
    /** Set when a capture failed, so the screen can show one message without a log. */
    val lastErrorKey: String? = null,
    val capturing: Boolean = false,
    /** What the viewfinder is telling the user this frame (FR-CAP-003). */
    val guidance: Guidance = Guidance(Guidance.Hint.NONE, GuidanceScores(), readyToCapture = false),
    /** The detected page, for the viewfinder's outline (FR-CAP-002). */
    val detectedQuad: app.openscanner.core.model.Quad? = null,
    /** True while auto-capture is armed; a mode or the user can turn it off. */
    val autoCapture: Boolean = true,
    /** How long the page must stay locked and steady before auto-capture fires (FR-CAP-003). */
    val autoCaptureMillis: Int = ScanningSettings.DEFAULT_AUTO_CAPTURE_MILLIS,
    /** Set for one frame when auto-capture fired, so the screen can show the flash it always shows. */
    val autoCaptureJustFired: Boolean = false,
    /**
     * The pages that were already in the document when the camera opened: a resumed draft's earlier pages, or a
     * finished document's. Only pages outside this set are this session's to finish or discard.
     */
    val baselinePageIds: Set<PageId> = emptySet(),
    /** True when the camera reopened an unfinished scan, which Done can finish without a new page. */
    val resumedDraft: Boolean = false,
    /** Set once the session has been finished, so the screen can leave; null until then. */
    val finishedDocumentId: DocumentId? = null,
    /** The picture to open in the ID photo maker once finished, when the mode asks for it (M1 1.20-02). */
    val finishedIdPhotoPageId: PageId? = null,
    /** The back lenses that can focus, closest first (FR-CAP-006). */
    val lenses: List<LensOption> = emptyList(),
    /** The lens bound now, or null when the platform chose. */
    val activeLensId: String? = null,
    /**
     * The lens the person asked for with the lens control, or null for the app's own choice. The viewfinder restarts the
     * camera when this changes, not when [activeLensId] does: the first start reports the lens it chose, and keying the
     * restart on that report bound the camera a second time on every open.
     */
    val requestedLensId: String? = null,
    /** Where the user last tapped to focus, for the ring the viewfinder draws there. */
    val focusPoint: FocusPoint? = null,
    /** The thumbnail file of each captured page, once it has been made, for the tray and the page stack. */
    val thumbnails: Map<PageId, String> = emptyMap(),
    /** What the quality check found on each captured page, as `QualityFlag` bits, for the tray's retake chip. */
    val quality: Map<PageId, Int> = emptyMap(),
    /** A page the next capture replaces in place; set by the tray's retake chip and cleared by the capture. */
    val pendingRetake: PageId? = null,
    /** The code the sheet is showing, set once a code has really been read and cleared when the person closes it. */
    val barcodeResult: BarcodeValue? = null,
    /** True when the active mode reads codes but this device could not start the reader. */
    val barcodeUnavailable: Boolean = false,
    /** What Text grab is showing: nothing, a read in progress, or the lines it found (M1 1.15-01). */
    val textGrab: TextGrabState = TextGrabState.None,
    /** The lines Text grab sees in the viewfinder now, outlined on the preview to be tapped (M1 1.15-01). */
    val liveText: List<LiveTextLine> = emptyList(),
    /** Continuous mode: the next page is taken at its sharpest, with no dwell, and a page seen again is skipped (1.16-01). */
    val continuous: Boolean = false,
    /** Whether a code read is added to the barcode history (Settings, 1.7-09). */
    val keepBarcodeHistory: Boolean = true,
    /** Hands-free: the longest wait for a page turn before a steady page is taken anyway (1.17-02). */
    val handsFreeIntervalMillis: Long = PageTurnPolicy.DEFAULT_INTERVAL_MILLIS,
    /** Which pass of a two-sided stack this is (1.16-02). */
    val duplexPhase: DuplexPhase = DuplexPhase.OFF,
    /** How the backs will come: the whole stack turned over (last sheet first), or each sheet turned on its own (1.16-02). */
    val backOrder: Duplex.BackOrder = Duplex.BackOrder.REVERSED,
    /** The pages of the fronts pass, set when the person turns to the backs. */
    val frontPageIds: List<PageId> = emptyList(),
    /** True while the page under the camera is one already taken, so the prompt can say it was skipped (1.16-01). */
    val duplicateSkipped: Boolean = false,
    /**
     * Several documents: every page the camera sees in the picture is kept, and each page of the session becomes a document of
     * its own when it is finished (M1 1.18-01) - four receipts on a table, one picture.
     */
    val multiDocument: Boolean = false,
    /** False when the scan must end as one document (scan-for-result), so Several is not offered. */
    val canSplit: Boolean = true,
    /** Every page the detector sees in the current frame, for the outlines the viewfinder draws in several-documents mode. */
    val detectedQuads: List<Quad> = emptyList(),
    /** Hands-free: the book's pages are taken as they settle after each turn (1.17-02). */
    val handsFree: Boolean = false,
    /** The page the first spread of a book starts on, for the "pp. 34-35" counter (M1 1.7-04). */
    val bookStartPage: Int = 1,
    /** True while the person is typing the start page. */
    val editingBookStart: Boolean = false,
    /** Whether finishing cuts the session at separator sheets (1.16-04), from Settings. */
    val splitAtSeparators: Boolean = true,
    /** Whether finishing a two-sided stack drops the blank backs (1.16-02), from Settings. */
    val dropBlankBacks: Boolean = true,
    /** What finishing did beyond saving, for the message the screen shows as it leaves. */
    val finishNotice: FinishNotice? = null,
    /** What the mode said about the last shot, shown instead of its prompt until the next one (M1 1.14). */
    val modeNote: String? = null,
    /** The page just deleted from the tray, in Trash, for the snackbar's Undo; null when none was. */
    val trashedPage: TrashedPage? = null,
    /** Set once Discard has sent the session to Trash: the screen closes and the screen behind offers Undo. */
    val discarded: DiscardedScan? = null,
    /** True in the first run (R.12): the camera opens in Document mode, and the modes and the settings are out of sight. */
    val firstRun: Boolean = false,
    /** The modes on the carousel, in order (R.10): the five everyday modes until the person holds a mode to pin it. */
    val pinnedModeIds: List<String> = CameraModeSettings.DEFAULT_PINNED,
    /** True once the person has pinned a mode, which is when the one-time "hold a mode" hint is done with. */
    val pinHintSeen: Boolean = false,
    /** Whether each shot opens on its crop before the next one is taken (Settings, Scanning). */
    val checkCropAfterShot: Boolean = true,
    /** The shot being checked: its picture and the crop the camera found, until the person keeps it or takes it again. */
    val cropCheck: CropCheck? = null,
) {
    /** The one instruction the viewfinder gives next: a skipped duplicate, the pass of a two-sided stack, or the mode's. */
    val promptKey: String?
        get() = when {
            modeNote != null -> modeNote
            duplicateSkipped -> "duplicate_skipped"
            handsFree && modes.firstOrNull { it.id == activeModeId }?.pageTurnCapture == true -> "handsfree_turn"
            duplexPhase == DuplexPhase.FRONTS -> "duplex_fronts"
            duplexPhase == DuplexPhase.BACKS && backOrder == Duplex.BackOrder.SAME -> "duplex_backs_each"
            duplexPhase == DuplexPhase.BACKS -> "duplex_backs"
            // The pages this session took, as the modes pair them when the session finishes (capturedThisSession): a
            // reopened document with an odd number of pages must still start an ID card at its front.
            else -> modes.firstOrNull { it.id == activeModeId }?.promptKey(addedCount)
        }

    /** True when the active mode joins overlapping pieces, so the last one's bottom is shown as a guide (M1 1.18-02). */
    val joinsPieces: Boolean get() = modes.firstOrNull { it.id == activeModeId }?.joinsPieces == true

    /** True when the active mode can take a page by itself, so the auto-capture switch means something. */
    val offersAutoCapture: Boolean
        get() = modes.firstOrNull { it.id == activeModeId }?.info?.supportsAutoCapture != false

    /** True when the active mode reads the viewfinder's text instead of keeping pages (Text grab, M1 1.15-01). */
    val readsTextLive: Boolean
        get() = modes.firstOrNull { it.id == activeModeId }?.let { !it.createsDocument && !it.readsBarcodes } == true

    /** True when the active mode reads codes instead of taking photographs (M1 1.7-08). */
    val readsBarcodes: Boolean get() = modes.firstOrNull { it.id == activeModeId }?.readsBarcodes == true

    /** How many pages this session added, which is what Finish and Discard are about. */
    val addedCount: Int get() = session?.pages?.count { it.id !in baselinePageIds } ?: 0
    val canFinish: Boolean get() = (addedCount > 0 || resumedDraft) && !busy
    val pageCount: Int get() = session?.pages?.size ?: 0
}

/**
 * A shot shown on its crop before it joins the tray. [imagePath] is the original, upright at [width] x [height]; [quad] is
 * the outline the camera found in it, which is also what a corner snaps to while it is dragged.
 */
data class CropCheck(
    val pageId: PageId,
    val imagePath: String,
    val width: Int,
    val height: Int,
    val quad: Quad,
)

/** What the person decided about a shot shown on its crop. */
private sealed interface CropDecision {
    data class Keep(val quad: Quad) : CropDecision

    data object Retake : CropDecision
}

/** A page deleted from the tray, waiting in Trash (Milestone R D3). [token] tells two deletes in a row apart. */
data class TrashedPage(val itemId: TrashItemId, val token: Long)

/**
 * What Discard sent to Trash. [documentId] is set when the whole draft went (a new scan): Undo takes it out of Trash and it is
 * the Library's unfinished scan again. Otherwise [itemIds] are the pages added to an existing document, each a page in Trash.
 */
data class DiscardedScan(val pages: Int, val documentId: DocumentId? = null, val itemIds: List<TrashItemId> = emptyList())

/** The pass of a two-sided stack the camera is on (M1 1.16-02). */
enum class DuplexPhase {
    OFF,

    /** The fronts are being taken. */
    FRONTS,

    /** The stack has been turned over and the backs are being taken. */
    BACKS,
}

/**
 * How the sheets of a stack are taken, as the Camera settings sheet offers them (R.10): one side, the whole stack turned over
 * (the backs come last sheet first), or each sheet turned on its own.
 */
enum class TwoSides {
    ONE_SIDE,
    TURN_STACK,
    SHEET_BY_SHEET,
}

/**
 * What finishing a session did besides saving it (M1 1.16): how many documents it made, and the blank backs it took out,
 * which the screen offers to put back.
 */
data class FinishNotice(
    val documents: Int,
    val droppedBlanks: List<Page>,
    /** The Trash rows of [droppedBlanks] when there is a Trash: Undo puts the blanks back from it, which empties the rows too. */
    val droppedBlankItems: List<TrashItemId> = emptyList(),
    /**
     * When the Photo mode combined its shots: how much of the glare went, 0 to 1 (M1 1.20-01); -1 when they could not be
     * combined; null when nothing was tried.
     */
    val glareReduction: Float? = null,
    /** When a Long session's pieces were joined: true when they made one page, false when they were kept (M1 1.18-02). */
    val stitched: Boolean? = null,
)

/** The Text grab mode's result, from the shutter to the person closing the sheet. */
sealed interface TextGrabState {
    data object None : TextGrabState

    /** A still has been taken and is being read. */
    data object Reading : TextGrabState

    /** The lines the picture held, in reading order; empty when it held none. */
    data class Lines(val lines: List<String>) : TextGrabState

    /** This build has no text recogniser. */
    data object Unavailable : TextGrabState

    data class Failed(val reasonKey: String) : TextGrabState
}

/** A tap-to-focus point as fractions of the viewfinder; [token] makes two taps in one place two events. */
data class FocusPoint(val x: Float, val y: Float, val locked: Boolean, val token: Long)

sealed interface CameraAction {
    data class FocusAt(val x: Float, val y: Float, val lock: Boolean) : CameraAction
    data object NextLens : CameraAction
    data class SelectMode(val modeId: String) : CameraAction
    data object Shutter : CameraAction

    /** Closes the Text grab sheet. Nothing was kept, so there is nothing to discard. */
    data object DismissTextGrab : CameraAction

    /** A line outlined on the live picture was tapped: it is offered to copy or share (M1 1.15-01). */
    data class PickLiveLine(val line: LiveTextLine) : CameraAction

    data object ToggleContinuous : CameraAction

    /** One picture, several documents (1.18-01). */
    data object ToggleMultiDocument : CameraAction

    /** Hands-free page turning in a book mode (1.17-02). */
    data object ToggleHandsFree : CameraAction

    /** Opens or closes the sheet where the book's start page is typed (1.7-04). */
    data class EditBookStart(val open: Boolean) : CameraAction

    data class SetBookStart(val page: Int) : CameraAction

    /** Starts or stops taking a stack in two passes. */
    data object ToggleDuplex : CameraAction

    /** Switches between a stack turned over as a whole and sheets turned one by one. */
    data object ToggleBackOrder : CameraAction

    /** The fronts are done; the stack has been turned over. */
    data object StartDuplexBacks : CameraAction
    data class DeletePage(val pageId: PageId) : CameraAction
    data class RetakePage(val pageId: PageId) : CameraAction
    data class DismissQuality(val pageId: PageId) : CameraAction
    data class MovePage(val pageId: PageId, val delta: Int) : CameraAction
    data class FocusPage(val pageId: PageId?) : CameraAction
    data object ToggleTorch : CameraAction
    data object ToggleGrid : CameraAction
    data object ToggleLevel : CameraAction
    data object ToggleShutterSound : CameraAction
    data object ToggleAutoCapture : CameraAction
    data object Finish : CameraAction

    /**
     * Sends this session's pages to Trash (Milestone R D5, the ROADMAP's call): a new scan's whole draft, or the pages added
     * to a document. The camera closes at once and the screen behind offers Undo.
     */
    data object Discard : CameraAction

    /** A page deleted from the tray is back from Trash (its Undo): it returns to the tray where it was. */
    data class PageBack(val itemId: TrashItemId) : CameraAction
    data object DismissError : CameraAction

    /** Closes the barcode sheet; the same code is not offered again until it has left the picture. */
    data object DismissBarcode : CameraAction

    /** Puts a mode from More modes on the carousel, in place of the least used one there (R.10, the held tile). */
    data class PinMode(val modeId: String) : CameraAction

    /** Chooses how the sheets of a stack are taken (R.10): the one choice that merges the Two sides and Backs chips. */
    data class SetTwoSides(val choice: TwoSides) : CameraAction

    /** The shot on its crop is kept, with the crop as the person left it. */
    data class KeepCrop(val quad: Quad) : CameraAction

    /** The shot on its crop is thrown away, so the page can be taken again. */
    data object RetakeShot : CameraAction

    /** Turns the crop check after each shot on or off, for this and later sessions. */
    data object ToggleCropCheck : CameraAction
}

class CameraViewModel(
    private val persistence: CapturePersistence,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val modes: CaptureModeRegistry,
    private val facade: CameraFacade,
    /** The page detector; null when the camera cannot analyse frames (FR-CAP-002). */
    private val detectors: DetectorRegistry? = null,
    /** The smart-capture guidance (FR-CAP-003). */
    private val guidanceEngine: GuidanceEngine = GuidanceEngine(),
    /** Where detection runs. One lane, so frames are processed one at a time and in order. */
    analysisContext: CoroutineContext = Dispatchers.Default.limitedParallelism(1),
    /** Where a page's picture is decoded to be looked at (separators, blank backs); a test runs it inline. */
    private val workContext: CoroutineContext = Dispatchers.Default,
    /** Decodes a page's original upright and grey; a test supplies pictures instead of files. */
    private val loadLuma: suspend (path: String, maxEdgePx: Int) -> LumaImage? = ::decodeLuma,
    /** The user's scanning settings, or null for the defaults (Settings, Scanning). */
    private val scanning: TypedSettingsStore<ScanningSettings>? = null,
    /** A monotonic clock in milliseconds, injected so a test can step through the auto-capture window. */
    private val nowMillis: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    private val requestedModeId: String?,
    /** A document to reopen instead of starting a new one (FR-CAP-010). */
    private val resumeDocumentId: DocumentId? = null,
    /** A page to replace with the next capture (FR-CAP-009). */
    private val retakePageId: PageId? = null,
    /**
     * True when another app asked for the scan (M1 1.16): what it gets back is one document, so the stack is not cut at
     * separator sheets or into a document per page, and the Several chip is not offered.
     */
    private val oneDocument: Boolean = false,
    /** The session title, already resolved from a string resource by the screen. */
    private val sessionTitle: String,
    /** Puts pages on one sheet for a mode that composes (an ID card's two sides); null when this build has none. */
    private val sheets: SheetComposer? = null,
    /** Reads the barcodes in an analysis frame; null when this build has no reader (M1 1.7-08). */
    private val barcodes: BarcodeDecoder? = null,
    /** The log of what the barcode mode read; null when there is none (M1 1.7-09). */
    private val barcodeHistory: BarcodeHistory? = null,
    /** Reads a still for Text grab; null when this build has no recogniser (M1 1.15-01). */
    private val textGrabber: TextGrabber? = null,
    /** Combines shots of a print into one page without glare; null when this build cannot (M1 1.20-01). */
    private val pageMoves: PageMoves? = null,
    /** What Evidence mode asks of the app: where the phone is, and the stamp; null when this build has none (M1 1.23-02). */
    private val evidence: EvidenceCapture? = null,
    /** The shortest gap between two viewfinder frames that are looked at; a Lite phone looks less often (M1 1.24-01). */
    private val analysisIntervalMillis: Long = 0,
    /** The title of a document cut from a session: the session's title, the number of the part and how many there are. */
    private val splitTitleTemplate: String = "%1\$s (%2\$d/%3\$d)",
    /**
     * The one Trash (Milestone R D3): a page deleted from the tray, and the pages Discard sends, wait there for 30 days. Null in
     * a build or test without it: a deleted page then goes for good, as before.
     */
    private val trash: TrashRepository? = null,
    /** The name of a page's Trash row: the scan's title and the page's number, resolved by the screen. */
    private val pageTitleTemplate: String = "%1\$s, page %2\$d",
    /** The carousel's modes and their use counts (R.10); null in a build or test without the store, where the defaults stand. */
    private val cameraModes: TypedSettingsStore<CameraModeSettings>? = null,
    /** True for the first run (R.12): the camera opens in Document mode with the modes and the settings out of sight. */
    private val firstRun: Boolean = false,
) : ViewModel() {
    /** Pages deleted from the tray and where they were, so their Undo can put them back in the tray at their place. */
    private val trayTrash = mutableMapOf<TrashItemId, Pair<CapturedPage, Int>>()
    private var trashToken = 0L

    /** The mode a session opens in: the first run always opens in Document, so its first scan is a plain page. */
    private val openingModeId: String? = if (firstRun) CameraModeSettings.DEFAULT_MODE else requestedModeId

    private val state = MutableStateFlow(
        CameraUiState(
            modes = modes.all,
            activeModeId = modes.byId(openingModeId).id,
            canSplit = !oneDocument,
            firstRun = firstRun,
        ),
    )

    val uiState: StateFlow<CameraUiState> = state

    /** The camera this session drives: the viewfinder binds through the same one the shutter takes pictures with. */
    internal val cameraFacade: CameraFacade get() = facade

    /** True once a draft document exists for this session. */
    private var documentId: DocumentId? = null

    /** What the Photo mode's combination of shots did, said when the session finishes (M1 1.20-01). */
    private var glareReduction: Float? = null

    /** Whether the Long mode's pieces were joined, said when the session finishes (M1 1.18-02). */
    private var stitched: Boolean? = null

    /** The buffers analysis frames are copied into; the screen hands them to the camera. */
    val framePool = LumaPool()

    /**
     * Frames wait here for the detector. One slot, newest wins: a detector that falls behind should look at
     * the picture the user is looking at, not at the one from half a second ago (M1 1.3-02).
     */
    private val frames = Channel<LumaImage>(
        capacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { framePool.release(it) },
    )
    private val smoother = QuadSmoother()

    /** The smoothed page outline of the latest frame, in viewfinder fractions; read at the shutter. */
    @Volatile
    private var latestQuad: Quad? = null

    /** Every page the detector saw in the latest frame, best first; only filled in several-documents mode (1.18-01). */
    @Volatile
    private var latestQuads: List<Quad> = emptyList()

    @Volatile
    private var guidanceResetRequested = false

    /*
     * Requests from the UI thread for state that only the analysis lane touches. The detectors' trackers, the barcode
     * tracker, the continuous and hands-free policies and the duplicate guard keep plain fields, so a mode switch, a
     * restart, a toggle or a tray delete raises one of these and the lane carries it out before its next frame
     * ([applyLaneRequests]), as [guidanceResetRequested] does for the guidance.
     */
    private val detectorResetRequested = AtomicBoolean(false)
    private val barcodeResetRequested = AtomicBoolean(false)
    private val barcodeDismissRequested = AtomicBoolean(false)
    private val continuousResetRequested = AtomicBoolean(false)
    private val pageTurnResetRequested = AtomicBoolean(false)
    private val forgetAllRequested = AtomicBoolean(false)

    /** How many of the most recent fingerprints a tray delete asked the lane to forget. */
    private val forgetLastRequests = AtomicInteger(0)

    /**
     * True from the shutter until the shot and every page made from it are kept, set and read on the main thread and read
     * by the lane: `capturing` clears before a several-documents shot's other pages are written, and a second shot in
     * that window wrote its page beside them into the same draft at the same time.
     */
    @Volatile
    private var captureInFlight = false

    /** When the page became ready for auto-capture, or 0 while it is not. Touched only on the analysis lane. */
    private var readySince = 0L

    init {
        viewModelScope.launch {
            scanning?.flow?.collect { settings ->
                state.update {
                    it.copy(
                        autoCapture = settings.autoCapture,
                        autoCaptureMillis = settings.autoCaptureMillis,
                        continuous = settings.continuousMode,
                        splitAtSeparators = settings.splitAtSeparators,
                        dropBlankBacks = settings.dropBlankBacks,
                        handsFreeIntervalMillis = settings.handsFreeIntervalMillis.toLong(),
                        keepBarcodeHistory = settings.barcodeHistory,
                        checkCropAfterShot = settings.checkCropAfterShot,
                        session = it.session?.copy(shutterSoundEnabled = settings.shutterSound),
                    )
                }
            }
        }
        viewModelScope.launch {
            cameraModes?.flow?.collect { settings ->
                state.update {
                    it.copy(pinnedModeIds = settings.pinnedModes, pinHintSeen = settings.pinHintSeen)
                }
            }
        }
        viewModelScope.launch { startSession() }
        viewModelScope.launch(analysisContext) {
            for (frame in frames) {
                try {
                    analyse(frame)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // One frame the detector cannot read is skipped. An exception that escaped here would end the lane,
                    // and with it the outline, the guidance and auto-capture, for the rest of the screen.
                    app.openscanner.core.common.OsLog.w("Camera", "frame skipped: ${failure::class.simpleName}")
                } finally {
                    framePool.release(frame)
                }
            }
        }
    }

    private suspend fun startSession() {
        val resumeId = resumeDocumentId
        val reopened = resumeId?.let { persistence.resumeSession(it).getOrNull() }
        if (resumeId != null && reopened != null) {
            documentId = resumeId
            state.value = state.value.copy(
                session = reopened.session,
                baselinePageIds = reopened.session.pages.map { it.id }.toSet(),
                thumbnails = reopened.thumbnails,
                // An unfinished scan is still the scan being made: its pages can be finished as they are.
                resumedDraft = reopened.isDraft && reopened.session.pages.isNotEmpty(),
                activeModeId = modes.all.firstOrNull { it.info.sourceMode == reopened.session.modeId }?.id
                    ?: state.value.activeModeId,
            )
            return
        }
        val mode = modes.byId(openingModeId)
        // The draft row is written whatever happens next: cancelled half-way, it would be on disk with no session to say
        // so, and onCleared, which discards an empty session, would never hear of it. A camera left while the row was
        // being written discards it here instead.
        val owner = currentCoroutineContext()[Job]
        val result = withContext(NonCancellable) {
            persistence.startSession(
                title = sessionTitle,
                sourceMode = mode.info.sourceMode,
                docType = mode.info.defaultDocType,
            ).also { made ->
                if (owner?.isActive == false) made.getOrNull()?.let { persistence.discardSession(it.id) }
            }
        }
        if (owner?.isActive == false) return
        result.fold(
            onSuccess = { document ->
                documentId = document.id
                state.value = state.value.copy(
                    session = CaptureSession(
                        documentId = document.id,
                        modeId = mode.info.sourceMode,
                        startedAt = Clock.System.now(),
                    ),
                )
            },
            onFailure = { error ->
                state.value = state.value.copy(lastErrorKey = error.messageKey)
            },
        )
    }

    /**
     * Switches the capture mode (M1 1.7-01).
     *
     * Before the first page the draft takes the new mode as its own, so a document made in Receipt is a receipt; after
     * it, the pages already taken keep what they were given and the new mode governs the pages still to come, each of
     * which names its own type when the mode hears of it.
     */
    private fun selectMode(modeId: String) {
        val mode = modes.all.firstOrNull { it.id == modeId } ?: return
        if (mode.id == state.value.activeModeId) return
        viewModelScope.launch { cameraModes?.update { it.usedMode(mode.id) } }
        state.value = state.value.copy(
            activeModeId = mode.id,
            modeNote = null,
            liveText = emptyList(),
            barcodeResult = null,
            detectedQuad = null,
            textGrab = TextGrabState.None,
        )
        barcodeResetRequested.set(true)
        guidanceResetRequested = true
        val session = state.value.session ?: return
        if (session.pages.isNotEmpty()) return
        viewModelScope.launch {
            repository.setSourceMode(session.documentId, mode.info.sourceMode)
            repository.setDocumentType(session.documentId, mode.info.defaultDocType, confidence = null)
        }
    }

    /** Records the lenses the camera reported when it started, so the lens control can offer them. */
    fun onLenses(lenses: List<LensOption>, activeLensId: String?) {
        state.update { it.copy(lenses = lenses, activeLensId = activeLensId) }
    }

    private var torchRestored = false

    fun onCameraState(cameraState: CameraState) {
        // Every start binds the camera again, and a fresh binding has its torch off whatever the flag says. A torch the
        // user left on is lit again on each start (a lens switch, a barcode restart, a return from the background), so
        // the light and the icon agree.
        if (cameraState is CameraState.Previewing && state.value.session?.torchOn == true) {
            facade.setTorch(true)
        }
        if (cameraState is CameraState.Previewing && !torchRestored) {
            torchRestored = true
            // The torch comes back on only if the user asked for that and it was on when they left: a light that
            // switches itself on is a battery drain in the one screen where they cannot see the setting.
            viewModelScope.launch {
                val settings = scanning?.get() ?: return@launch
                if (settings.rememberTorch && settings.lastTorchOn) {
                    facade.setTorch(true)
                    state.update { it.copy(session = it.session?.copy(torchOn = true)) }
                }
            }
        }
        state.value = state.value.copy(
            camera = cameraState,
            // A viewfinder that never starts has a reason key and nowhere else to go. Reporting it
            // through the error banner is what makes a black preview say why it is black.
            lastErrorKey = when {
                cameraState is CameraState.Failed -> cameraState.reasonKey
                // A viewfinder that runs again no longer has the reason it stopped, so the banner over it goes.
                cameraState is CameraState.Previewing && state.value.camera is CameraState.Failed -> null
                else -> state.value.lastErrorKey
            },
        )
        if (cameraState !is CameraState.Previewing) {
            // A paused viewfinder has no steady hand to report on, and keeping the last verdict would
            // leave "hold still" on screen behind a permission prompt.
            guidanceResetRequested = true
            detectorResetRequested.set(true)
        }
    }

    /**
     * Receives one analysis frame from the camera's analysis thread (FR-CAP-002).
     *
     * It only queues the frame. Detection happens on the analysis lane, so the camera thread is never held
     * up, and a newer frame replaces an unprocessed one rather than queueing behind it.
     */
    fun onAnalysisFrame(frame: LumaImage) {
        if (analysisIntervalMillis > 0) {
            val now = nowMillis()
            if (now - lastFrameAt < analysisIntervalMillis) {
                framePool.release(frame)
                return
            }
            lastFrameAt = now
        }
        if (!frames.trySend(frame).isSuccess) framePool.release(frame)
    }

    /** When the last frame was let through to the detector, for [analysisIntervalMillis]. */
    @Volatile
    private var lastFrameAt = Long.MIN_VALUE / 2

    /** Carries out, on the analysis lane and before a frame is looked at, what the UI thread asked of the lane's state. */
    private fun applyLaneRequests() {
        if (guidanceResetRequested) {
            guidanceResetRequested = false
            guidanceEngine.reset()
            smoother.reset()
        }
        if (detectorResetRequested.getAndSet(false)) detectors?.reset()
        if (barcodeResetRequested.getAndSet(false)) barcodeTracker.reset()
        if (barcodeDismissRequested.getAndSet(false)) barcodeTracker.dismissed()
        if (continuousResetRequested.getAndSet(false)) continuousPolicy.reset()
        if (pageTurnResetRequested.getAndSet(false)) pageTurn.reset()
        if (forgetAllRequested.getAndSet(false)) duplicates.forget()
        repeat(forgetLastRequests.getAndSet(0)) { duplicates.forgetLast() }
    }

    /** True when no shot is being taken or kept and the session is not being finished, so auto-capture may fire. */
    private fun canShoot(): Boolean = !state.value.capturing && !state.value.busy && !captureInFlight

    private suspend fun analyse(frame: LumaImage) {
        applyLaneRequests()
        val mode = modes.byId(state.value.activeModeId)
        if (mode.readsBarcodes) {
            analyseBarcodes(frame)
            return
        }
        if (!mode.createsDocument) {
            // Text grab looks for lines, not a page: no outline, and no page guidance ("hold still") to follow.
            readLiveText(frame)
            state.update { it.copy(detectedQuad = null, guidance = NO_GUIDANCE) }
            return
        }
        val hints = DetectionHints(mode.preferredAspectRatio, mode.aspectSpread, mode.toleratesGlare)
        val multiDocument = state.value.multiDocument
        // Several documents: the single-page detection runs once and is handed to the search as what the one-page
        // detector already found, so no model looks at a frame twice. The best page found is the one the guidance and
        // the shutter follow; with none found the single detection's full-frame fallback stands.
        val single = detectors?.detect(frame, hints) ?: Detection.fullFrame()
        val all = if (multiDocument) detectors?.detectAll(frame, hints, known = single).orEmpty() else emptyList()
        val detection = all.firstOrNull() ?: single
        val quad = smoother.update(detection.quad.takeIf { detection.isUsable })
        latestQuad = quad
        if (multiDocument) {
            val quads = all.map { it.quad }
            latestQuads = quads
            state.update { it.copy(detectedQuads = quads) }
        }
        val autoEnabled = state.value.autoCapture && mode.info.supportsAutoCapture
        val guidance = guidanceEngine.evaluate(frame, detection, autoEnabled)

        // The engine says the page is locked and steady; the window says for how long. Auto-capture fires only
        // when the page has stayed ready for the whole window, and the countdown ring on screen is driven by
        // the same `readyToCapture`, so what the user watches is what the shutter waits for.
        val now = nowMillis()
        var skippedDuplicate = false
        var firedHash: Long? = null
        val shouldFire: Boolean
        if (autoEnabled && state.value.handsFree && mode.pageTurnCapture) {
            if (state.value.handsFreeIntervalMillis != pageTurnInterval) {
                pageTurnInterval = state.value.handsFreeIntervalMillis
                pageTurn = PageTurnPolicy(intervalMillis = pageTurnInterval)
            }
            // Hands-free (M1 1.17-02): a page is taken when the picture settles after a page turn, or when the timer says so.
            val good = guidance.hint == Guidance.Hint.HOLD_STILL || guidance.hint == Guidance.Hint.NONE
            var fire = pageTurn.onFrame(guidance.scores.steadiness, good, now) && canShoot()
            if (fire) {
                val hash = PerceptualHash.of(frame)
                if (duplicates.isDuplicate(hash)) {
                    // The same page again (the timer fired on an unturned page): not taken, and the wait starts over.
                    fire = false
                    skippedDuplicate = true
                    pageTurn.taken(now)
                    guidanceEngine.noteFired()
                } else {
                    firedHash = hash
                }
            }
            shouldFire = fire
        } else if (autoEnabled && state.value.continuous) {
            // Continuous mode (M1 1.16-01): no dwell. Once the page is steady the policy waits for the sharpest frame, and a
            // page that looks like one already taken is skipped rather than photographed twice.
            val good = guidance.hint == Guidance.Hint.HOLD_STILL || guidance.hint == Guidance.Hint.NONE
            // The unclamped focus measure: the clamped sharpness saturates, so the policy could not rank frames once it reached the ceiling.
            var fire = continuousPolicy.onFrame(good, guidance.scores.sharpnessVariance) && canShoot()
            if (fire) {
                val hash = PerceptualHash.of(frame)
                if (duplicates.isDuplicate(hash)) {
                    fire = false
                    skippedDuplicate = true
                    continuousPolicy.reset()
                    guidanceEngine.noteFired()
                } else {
                    firedHash = hash
                }
            }
            shouldFire = fire
        } else {
            if (!guidance.readyToCapture) {
                readySince = 0L
            } else if (readySince == 0L) {
                readySince = now
            }
            val windowElapsed = readySince != 0L && now - readySince >= state.value.autoCaptureMillis
            shouldFire = guidance.readyToCapture && windowElapsed && canShoot()
        }
        state.update {
            it.copy(
                guidance = guidance,
                detectedQuad = quad,
                autoCaptureJustFired = shouldFire,
                // The skipped page is still under the camera until it is taken away; the prompt says so for that long.
                duplicateSkipped = skippedDuplicate ||
                    (it.duplicateSkipped && guidance.hint == Guidance.Hint.NEXT_PAGE),
            )
        }
        firedHash?.let { duplicates.remember(it) }
        if (shouldFire) {
            continuousPolicy.reset()
            pageTurn.taken(now)
            // The cooldown is the engine's own: once a capture fires it stays quiet until the page is
            // taken away, so a page left under the phone is photographed once.
            guidanceEngine.noteFired()
            readySince = 0L
            // The frame that fired was judged steady and in focus, so the shot is taken now: a refocus first would wait up
            // to half a second and photograph a later moment than the sharpest frame the policy chose. A frame the engine
            // called blurry still gets one.
            val refocus = guidance.hint == Guidance.Hint.BLURRY
            viewModelScope.launch { capture(refocus = refocus) }
        }
    }

    private val barcodeTracker = BarcodeReadTracker(nowMillis)

    /** Decides which frame continuous mode takes; touched only on the analysis lane. */
    private val continuousPolicy = ContinuousPolicy()

    /** Decides when hands-free takes the next page of a book; touched only on the analysis lane. */
    private var pageTurn = PageTurnPolicy()
    private var pageTurnInterval = PageTurnPolicy.DEFAULT_INTERVAL_MILLIS

    /** The last few pages of the stack, by fingerprint, so a page shown again is not taken again. */
    private val duplicates = DuplicateGuard()

    /** When the last viewfinder frame was handed to the recogniser, and whether it is still reading it. */
    private var liveTextAt = Long.MIN_VALUE / 2

    @Volatile
    private var liveTextBusy = false

    /** The copy of a frame the recogniser reads, reused from read to read: only one read runs at a time ([liveTextBusy]). */
    private var liveTextBytes = ByteArray(0)

    /**
     * Reads the text in a viewfinder frame now and then (M1 1.15-01): at most one frame every [LIVE_TEXT_EVERY_MS], never two
     * at once, off the analysis lane so the preview's guidance is not held up. The frame's bytes are copied, because the
     * frame goes back to the pool as soon as this returns.
     */
    private fun readLiveText(frame: LumaImage) {
        val grabber = textGrabber ?: return
        val now = nowMillis()
        if (liveTextBusy || now - liveTextAt < LIVE_TEXT_EVERY_MS || state.value.textGrab != TextGrabState.None) return
        liveTextAt = now
        liveTextBusy = true
        val size = frame.width * frame.height
        if (liveTextBytes.size != size) liveTextBytes = ByteArray(size)
        val bytes = liveTextBytes
        frame.luminance.copyInto(bytes, endIndex = size)
        val width = frame.width
        val height = frame.height
        viewModelScope.launch(workContext) {
            try {
                val lines = runCatching { grabber.readFrame(bytes, width, height) }.getOrDefault(emptyList())
                // A mode changed while the frame was read is not shown the old mode's text.
                if (state.value.readsTextLive) state.update { it.copy(liveText = lines) }
            } finally {
                liveTextBusy = false
            }
        }
    }

    /**
     * Reads the codes in one frame (M1 1.7-08): the first is outlined, and a code that has really been read - the same one
     * in two frames running - opens the sheet and goes in the history. There is no page to find, no guidance and no
     * shutter in this mode, so none of that runs.
     */
    private suspend fun analyseBarcodes(frame: LumaImage) {
        val reader = barcodes
        if (reader == null || !reader.isAvailable()) {
            state.update { it.copy(barcodeUnavailable = true, detectedQuad = null) }
            return
        }
        val found = reader.decode(frame.luminance, frame.width, frame.height)
        val read = barcodeTracker.onFrame(found)
        val outline = found.firstOrNull()?.corners?.takeIf { it.size == CORNER_FLOATS }?.let(Quad::fromFloats)
        state.update {
            it.copy(
                detectedQuad = outline,
                barcodeResult = read ?: it.barcodeResult,
                barcodeUnavailable = false,
            )
        }
        // As the launch-time sealing does (AppContainer): a history entry that cannot be written must not end frame analysis, which
        // runs for the rest of the screen, so the failure is logged here rather than thrown out of the loop.
        if (read != null && state.value.keepBarcodeHistory) {
            try {
                barcodeHistory?.record(read.text, read.symbology.name)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // The class only: a write's message can carry the code's text, which may be a boarding pass or a payment.
                app.openscanner.core.common.OsLog.w("Camera", "barcode history not written: ${failure::class.simpleName}")
            }
        }
    }

    /** Turns auto-capture on or off for this session (FR-CAP-003). */
    fun setAutoCapture(enabled: Boolean) {
        state.value = state.value.copy(autoCapture = enabled)
        guidanceResetRequested = true
        viewModelScope.launch { scanning?.update { it.copy(autoCapture = enabled) } }
    }

    fun onAction(action: CameraAction) {
        // Every entry is braced because four of them need a block. `when-entry-bracing` wants the whole
        // `when` consistent once any entry is, and the consistency earns its keep here: a reader
        // scanning the branches should not have to notice which ones carry statements rather than an
        // expression.
        when (action) {
            is CameraAction.SelectMode -> {
                selectMode(action.modeId)
            }

            CameraAction.DismissBarcode -> {
                state.update { it.copy(barcodeResult = null) }
                // The code can be read again once the person keeps pointing at it; the lane, which owns the tracker, re-arms it.
                barcodeDismissRequested.set(true)
            }

            CameraAction.Shutter -> {
                // The volume keys and TalkBack's capture action reach here in every mode. A barcode mode has no page to
                // take, so a press there must not add an unseen page to the session.
                if (modes.byId(state.value.activeModeId).readsBarcodes) return
                // A press is not a frame judged sharp, so a focus gone stale is refreshed first.
                viewModelScope.launch { capture(refocus = true) }
            }

            is CameraAction.DeletePage -> {
                viewModelScope.launch { trashPage(action.pageId) }
            }

            is CameraAction.PageBack -> {
                val (page, index) = trayTrash.remove(action.itemId) ?: return
                val session = state.value.session ?: return
                if (session.pages.none { it.id == page.id }) {
                    val pages = session.pages.toMutableList().apply { add(index.coerceIn(0, size), page) }
                    state.update { it.copy(session = session.copy(pages = pages)) }
                }
            }

            is CameraAction.RetakePage -> {
                // The next capture takes this page's place; nothing is deleted until a replacement exists, so
                // backing out of a retake never costs the page (FR-CAP-009).
                state.update { it.copy(pendingRetake = action.pageId, focusedPageId = action.pageId) }
            }

            is CameraAction.DismissQuality -> {
                state.update { it.copy(quality = it.quality - action.pageId) }
                viewModelScope.launch { actions.dismissQuality(action.pageId) }
            }

            is CameraAction.MovePage -> {
                viewModelScope.launch { movePage(action.pageId, action.delta) }
            }

            is CameraAction.FocusPage -> {
                state.value = state.value.copy(focusedPageId = action.pageId)
            }

            CameraAction.ToggleTorch -> {
                val session = state.value.session ?: return
                val enabled = !session.torchOn
                facade.setTorch(enabled)
                state.value = state.value.copy(session = session.copy(torchOn = enabled))
                viewModelScope.launch { scanning?.update { it.copy(lastTorchOn = enabled) } }
            }

            is CameraAction.FocusAt -> {
                facade.focusAt(action.x, action.y, action.lock)
                state.update { it.copy(focusPoint = FocusPoint(action.x, action.y, action.lock, nowMillis())) }
            }

            CameraAction.NextLens -> {
                val current = state.value
                val ids = current.lenses.map { it.id }
                if (ids.size < 2) return
                val next = ids[(ids.indexOf(current.activeLensId) + 1) % ids.size]
                facade.selectLens(next)
                // The screen restarts the camera when the requested lens changes; the lens is bound by `start`.
                state.update { it.copy(activeLensId = next, requestedLensId = next, camera = CameraState.Idle) }
            }

            CameraAction.ToggleGrid -> {
                state.value = state.value.let { current ->
                    val session = current.session ?: return@let current
                    current.copy(session = session.copy(gridVisible = !session.gridVisible))
                }
            }

            CameraAction.ToggleLevel -> {
                state.value = state.value.let { current ->
                    val session = current.session ?: return@let current
                    current.copy(session = session.copy(levelVisible = !session.levelVisible))
                }
            }

            CameraAction.ToggleAutoCapture -> {
                setAutoCapture(!state.value.autoCapture)
            }

            CameraAction.ToggleShutterSound -> {
                val enabled = !(state.value.session?.shutterSoundEnabled ?: true)
                state.value = state.value.let { current ->
                    val session = current.session ?: return@let current
                    current.copy(session = session.copy(shutterSoundEnabled = enabled))
                }
                viewModelScope.launch { scanning?.update { it.copy(shutterSound = enabled) } }
            }

            CameraAction.Finish -> {
                viewModelScope.launch { finish() }
            }

            CameraAction.Discard -> {
                if (state.value.busy) return
                viewModelScope.launch { discard() }
            }

            CameraAction.ToggleMultiDocument -> {
                state.update { it.copy(multiDocument = !it.multiDocument, detectedQuads = emptyList()) }
                latestQuads = emptyList()
                // The single-page detection is skipped while several pages are searched for, so its frame-to-frame memory
                // is stale either way the switch goes.
                detectorResetRequested.set(true)
            }

            CameraAction.ToggleHandsFree -> {
                state.update { it.copy(handsFree = !it.handsFree) }
                pageTurnResetRequested.set(true)
            }

            is CameraAction.EditBookStart -> {
                state.update { it.copy(editingBookStart = action.open) }
            }

            is CameraAction.SetBookStart -> {
                // The counter counts from the next spread: the pages already taken are not renumbered.
                val taken = state.value.addedCount
                state.update {
                    it.copy(bookStartPage = action.page - (taken / 2) * 2, editingBookStart = false)
                }
            }

            CameraAction.ToggleContinuous -> {
                val enabled = !state.value.continuous
                state.update { it.copy(continuous = enabled) }
                continuousResetRequested.set(true)
                viewModelScope.launch { scanning?.update { it.copy(continuousMode = enabled) } }
            }

            CameraAction.ToggleDuplex -> {
                // A stack is two-sided from its first page; changing your mind after the fronts are taken would leave the
                // pages in two minds about what they are, so the control only turns on and off while the pass is empty.
                state.update {
                    when (it.duplexPhase) {
                        DuplexPhase.OFF -> it.copy(duplexPhase = DuplexPhase.FRONTS, frontPageIds = emptyList())
                        DuplexPhase.FRONTS -> it.copy(duplexPhase = DuplexPhase.OFF, frontPageIds = emptyList())
                        DuplexPhase.BACKS -> it
                    }
                }
            }

            CameraAction.ToggleBackOrder -> {
                state.update {
                    val next = if (it.backOrder ==
                        Duplex.BackOrder.REVERSED
                    )
                        Duplex.BackOrder.SAME
                    else
                        Duplex.BackOrder.REVERSED
                    it.copy(backOrder = next)
                }
            }

            CameraAction.StartDuplexBacks -> {
                val current = state.value
                val fronts = current.session?.pages.orEmpty().filter { it.id !in current.baselinePageIds }
                if (current.duplexPhase != DuplexPhase.FRONTS || fronts.isEmpty()) return
                // The fingerprints of the fronts are forgotten: a back is never a duplicate of a front. Asked of the lane,
                // which owns the guard, and outside the state update, which may run its lambda more than once.
                forgetAllRequested.set(true)
                state.update { it.copy(duplexPhase = DuplexPhase.BACKS, frontPageIds = fronts.map { page -> page.id }) }
            }

            is CameraAction.PickLiveLine -> {
                state.update { it.copy(textGrab = TextGrabState.Lines(listOf(action.line.text))) }
            }

            CameraAction.DismissTextGrab -> {
                state.update { it.copy(textGrab = TextGrabState.None) }
            }

            CameraAction.DismissError -> {
                state.value = state.value.copy(lastErrorKey = null)
            }

            is CameraAction.PinMode -> {
                viewModelScope.launch { cameraModes?.update { it.pinned(action.modeId) } }
            }

            is CameraAction.KeepCrop -> {
                cropDecision?.complete(CropDecision.Keep(action.quad))
            }

            CameraAction.RetakeShot -> {
                cropDecision?.complete(CropDecision.Retake)
            }

            CameraAction.ToggleCropCheck -> {
                val enabled = !state.value.checkCropAfterShot
                state.update { it.copy(checkCropAfterShot = enabled) }
                viewModelScope.launch { scanning?.update { it.copy(checkCropAfterShot = enabled) } }
            }

            is CameraAction.SetTwoSides -> {
                // A stack whose backs are being taken keeps its way: the choice is locked until the stack is done.
                state.update { current ->
                    when {
                        current.duplexPhase == DuplexPhase.BACKS -> current
                        action.choice == TwoSides.ONE_SIDE -> {
                            current.copy(duplexPhase = DuplexPhase.OFF, frontPageIds = emptyList())
                        }

                        action.choice == TwoSides.TURN_STACK -> {
                            current.copy(duplexPhase = DuplexPhase.FRONTS, backOrder = Duplex.BackOrder.REVERSED)
                        }

                        else -> current.copy(duplexPhase = DuplexPhase.FRONTS, backOrder = Duplex.BackOrder.SAME)
                    }
                }
            }
        }
    }

    /**
     * Takes a still and persists it.
     *
     * The original is written before anything else touches it (ARD 7.5), and the mode gets its say
     * only after the bytes are safe, so a mode can reject a capture but never lose one. [refocus] refreshes a focus gone
     * stale before the shot; auto-capture passes false for a frame it judged sharp.
     */
    private suspend fun capture(refocus: Boolean) {
        val current = state.value
        // A shot taken while the session is being joined, split or trashed would land in a draft that has already gone, and
        // one taken while the last shot's pages are still being written would race them for the draft's next page index.
        if (current.session == null || current.capturing || current.busy || captureInFlight) return
        captureInFlight = true
        try {
            takeAndKeep(refocus)
        } finally {
            captureInFlight = false
        }
    }

    /** The body of [capture], run while [captureInFlight] holds every other shot off. */
    private suspend fun takeAndKeep(refocus: Boolean) {
        val current = state.value
        val session = current.session ?: return
        val mode = modes.byId(current.activeModeId)
        if (current.capturing || current.busy) return
        state.value = current.copy(capturing = true, lastErrorKey = null, modeNote = null)

        // The outline the user was looking at when they pressed, taken before the shutter's own latency.
        val quadAtShutter = latestQuad
        val quadsAtShutter = if (current.multiDocument) latestQuads else emptyList()
        var captured: CapturedStill? = null
        val result = facade.takePicture(refocus = refocus) { still ->
            captured = still
        }

        val still = captured
        if (result !is CaptureResult.Saved || still == null) {
            state.value = state.value.copy(
                capturing = false,
                lastErrorKey = (result as? CaptureResult.Failed)?.reasonKey ?: "capture_failed",
            )
            return
        }

        // A mode that keeps nothing reads the still and shows what it said; no page is made (M1 1.15-01).
        if (!mode.createsDocument) {
            state.value = state.value.copy(capturing = false, textGrab = TextGrabState.Reading)
            val outcome = textGrabber?.read(still.jpeg) ?: TextGrabOutcome.Unavailable
            state.update { it.copy(textGrab = outcome.toState()) }
            return
        }

        // The page's crop is the page the camera found, expressed in the upright still, or - when it found
        // none - the part of the picture the viewfinder showed (FR-CAP-002: nothing found means the whole of
        // what the user framed, not the whole sensor).
        val viewport = StillGeometry.uprightViewport(
            width = still.width,
            height = still.height,
            cropLeft = still.cropLeft,
            cropTop = still.cropTop,
            cropRight = still.cropRight,
            cropBottom = still.cropBottom,
            rotationDegrees = still.rotationDegrees,
        )
        val liveQuad = quadAtShutter?.let { StillGeometry.toStill(it, viewport) }
        val stillLuma = decodeStill(still.jpeg)
        val pageQuad = outlineInStill(stillLuma, liveQuad, viewport, mode) ?: viewport.asQuad()
        val quarterTurned = still.rotationDegrees % 180 != 0
        val persisted = persistence.persistPage(
            documentId = session.documentId,
            openStream = { still.jpeg.inputStream() },
            width = if (quarterTurned) still.height else still.width,
            height = if (quarterTurned) still.width else still.height,
            quad = pageQuad,
        )

        persisted.fold(
            onSuccess = { taken ->
                // The person sees the shot on its crop first, when they asked for that: a wrong outline is put right, or
                // the page taken again, while it is still under the camera.
                val page = checkCrop(taken, pageQuad, mode) ?: run {
                    persistence.discardPage(taken.id)
                    state.value = state.value.copy(capturing = false)
                    return@fold
                }
                // The page joins the session before the mode hears about it: a mode that asks for the last
                // page (a book spread, an ID card second side) must get the page that was just taken.
                // The tray may have changed while the shutter was open (a page deleted, moved or retaken), so the
                // page joins what the tray holds now: the session as it was when the shutter was pressed would undo those edits.
                val withPage = state.value.session?.withPage(page)
                if (withPage == null) {
                    // The session was discarded while the shutter was open, so the page has no draft to join.
                    persistence.discardPage(page.id)
                    state.value = state.value.copy(capturing = false)
                    return@fold
                }
                state.value = state.value.copy(session = withPage, focusedPageId = page.id)
                // What the tray held before the mode heard of the shot: the pages the mode makes from it (a book spread's
                // second half) are the ones not in here, and only those are checked below.
                val idsBefore = withPage.pages.mapTo(HashSet()) { it.id }
                var modeFailed = false
                val accepted = try {
                    mode.onCaptured(contextFor(withPage, mode), withPage.pages.size - 1)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // A mode that cannot keep the page (an evidence note that did not save, for one) refuses it: the page is discarded
                    // like any refused page, and the person is told the capture failed rather than seeing nothing happen.
                    modeFailed = true
                    false
                }
                if (!accepted) {
                    persistence.discardPage(page.id)
                    state.value = state.value.copy(
                        capturing = false,
                        session = state.value.session?.withoutPage(page.id),
                        focusedPageId = null,
                        lastErrorKey = if (modeFailed) "capture_failed" else state.value.lastErrorKey,
                    )
                    return@fold
                }
                state.value = state.value.copy(capturing = false)
                // One picture is the whole of an ID photo session: it goes straight on to the maker.
                if (mode.opensIdPhotoMaker) {
                    finish()
                    return@fold
                }
                val retaking = state.value.pendingRetake ?: retakePageId
                if (retaking != null) {
                    val replaced = persistence.replacePage(session.documentId, retaking, page.id)
                    if (replaced.isSuccess) {
                        state.update { current ->
                            current.copy(
                                session = current.session?.let { live ->
                                    live.withoutPage(retaking).withPageAt(page, retaking, live)
                                },
                                baselinePageIds = current.baselinePageIds - retaking,
                                quality = current.quality - retaking,
                                pendingRetake = null,
                            )
                        }
                        if (retakePageId != null) finish()
                    } else {
                        // The old page is still on disk, so the tray keeps both pages and says why the retake did not happen.
                        state.update { current ->
                            current.copy(pendingRetake = null, lastErrorKey = replaced.errorOrNull()?.messageKey)
                        }
                    }
                }
                checkQuality(page.id)
                // A mode may have made more pages of this shot (a book spread's second half): they are checked and get a
                // picture in the tray too, now that the mode has given them their crops.
                // Only the pages this shot made: an earlier page whose check is still running is not checked again, which
                // in Continuous mode had every capture re-inspect every page before it.
                state.value.session?.pages
                    ?.filter { it.id !in idsBefore && it.id !in state.value.baselinePageIds }
                    ?.forEach { checkQuality(it.id) }
                // Several documents: the other pages in the picture are kept too, each cut by its own outline from the
                // same still, so one press of the shutter makes as many pages as there are pages on the table (1.18-01).
                quadsAtShutter.drop(1).forEach { other ->
                    val extra = persistence.persistPage(
                        documentId = session.documentId,
                        openStream = { still.jpeg.inputStream() },
                        width = if (quarterTurned) still.height else still.width,
                        height = if (quarterTurned) still.width else still.height,
                        quad = StillGeometry.toStill(other, viewport).let { quad ->
                            stillLuma?.let { refineOn(it, quad) } ?: quad
                        },
                    ).getOrNull() ?: return@forEach
                    state.update { it.copy(session = it.session?.withPage(extra)) }
                    checkQuality(extra.id)
                }
            },
            onFailure = { error ->
                state.value = state.value.copy(capturing = false, lastErrorKey = error.messageKey)
            },
        )
    }

    /** Waits for the person's answer to a shot shown on its crop; set only while one is shown. Touched on the main thread. */
    private var cropDecision: CompletableDeferred<CropDecision>? = null

    /**
     * Shows [page] on its crop and waits: the page to keep, with the crop the person settled on written to it, or null when
     * they want it taken again. A shot is not checked where checking would stop a flow that takes pages by itself
     * (continuous, hands-free), where one shot makes several pages or pieces, or where the mode does its own cutting.
     */
    private suspend fun checkCrop(page: CapturedPage, quad: Quad, mode: CaptureMode): CapturedPage? {
        val current = state.value
        val wanted = current.checkCropAfterShot && !current.continuous && !current.multiDocument &&
            !(current.handsFree && mode.pageTurnCapture) && !mode.joinsPieces && !mode.opensIdPhotoMaker
        if (!wanted) return page
        val decision = CompletableDeferred<CropDecision>()
        cropDecision = decision
        state.update {
            it.copy(capturing = false, cropCheck = CropCheck(page.id, page.originalPath, page.width, page.height, quad))
        }
        val answer = try {
            decision.await()
        } finally {
            cropDecision = null
            state.update { it.copy(cropCheck = null) }
        }
        return when (answer) {
            is CropDecision.Keep -> {
                if (answer.quad != quad) persistence.setCrop(page.id, answer.quad)
                page
            }

            CropDecision.Retake -> {
                null
            }
        }
    }

    /** The still, upright and grey at [StillOutline.DECODE_EDGE], for finding the page in it; null when it cannot be read. */
    private suspend fun decodeStill(jpeg: ByteArray): LumaImage? = runCatching {
        withContext(workContext) {
            val bitmap = UprightBitmap.decode(jpeg, maxEdge = StillOutline.DECODE_EDGE) ?: return@withContext null
            try {
                Luma.fromBitmap(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }.getOrNull()

    /** [quad] put on the page's real edges in [still] (see [QuadRefiner]); [quad] itself if that fails. */
    private suspend fun refineOn(still: LumaImage, quad: Quad): Quad =
        runCatching { withContext(workContext) { QuadRefiner.refine(still, quad) } }.getOrDefault(quad)

    /**
     * The page's outline in the still, put on the page's edges, or null when neither the still nor the viewfinder found one.
     *
     * The viewfinder's outline is from a smoothed preview frame taken before the shutter fired, so a hand that moved in
     * between left the crop a little off the page, and the straightened page came out skewed. The still is what is kept,
     * so the outline is looked for in it. The still's own outline is used only when it is the same page the person framed:
     * its centre inside the viewfinder, and, when the viewfinder had an outline, every corner near that outline's corner.
     * Whichever outline is kept is then moved onto the edges the still shows ([QuadRefiner]): the detector's corners are
     * only roughly right, and that roughness is the tilt of the straightened page.
     */
    private suspend fun outlineInStill(
        still: LumaImage?,
        live: Quad?,
        viewport: StillGeometry.FractionRect,
        mode: CaptureMode,
    ): Quad? {
        val registry = detectors
        if (still == null) return live
        val found = if (registry == null) {
            null
        } else {
            runCatching {
                withContext(workContext) {
                    val hints = DetectionHints(mode.preferredAspectRatio, mode.aspectSpread, mode.toleratesGlare)
                    registry.detect(still.shrunkTo(StillOutline.DETECTION_EDGE), hints).takeIf { it.isUsable }?.quad
                }
            }.getOrNull()
        }
        val agreed = found?.takeIf { quad ->
            val centreX = quad.points.map { it.x }.average().toFloat()
            val centreY = quad.points.map { it.y }.average().toFloat()
            val inside = centreX in viewport.left..viewport.right && centreY in viewport.top..viewport.bottom
            inside && (
                live == null || quad.points.zip(live.points).all { (a, b) ->
                    kotlin.math.hypot(a.x - b.x, a.y - b.y) <= STILL_OUTLINE_AGREEMENT
                }
                )
        }
        val chosen = agreed ?: live ?: return null
        return refineOn(still, chosen)
    }

    /** The pages whose quality check is running, so a page is never inspected twice at once. Touched on the main thread. */
    private val inspecting = HashSet<PageId>()

    /** Runs the quality check off the capture path; the result only decorates the tray (FR-CAP-008). */
    private fun checkQuality(pageId: PageId) {
        if (!inspecting.add(pageId)) return
        viewModelScope.launch {
            try {
                val inspection = actions.inspectCapture(pageId)
                state.update { current ->
                    current.copy(
                        quality = if (inspection.qualityFlags != 0) {
                            current.quality + (pageId to inspection.qualityFlags)
                        } else {
                            current.quality
                        },
                        thumbnails = inspection.thumbnailPath?.let { current.thumbnails + (pageId to it) }
                            ?: current.thumbnails,
                    )
                }
            } finally {
                inspecting.remove(pageId)
            }
        }
    }

    /**
     * The tray's delete (Y1 + Y2): the page goes to Trash at once, its row first and its files kept, and the snackbar offers
     * Undo. Without a Trash in this build it goes for good, as it did before.
     */
    private suspend fun trashPage(pageId: PageId) {
        val trash = trash ?: return deletePage(pageId)
        val session = state.value.session ?: return
        val index = session.pages.indexOfFirst { it.id == pageId }
        val captured = session.pages.getOrNull(index) ?: return
        val page = repository.page(pageId) ?: return deletePage(pageId)
        val title = repository.document(session.documentId)?.title.orEmpty()
        val item = trash.addPages(listOf(page)) { String.format(pageTitleTemplate, title, index + 1) }.first()
        forgetLastRequests.incrementAndGet()
        repository.deletePages(listOf(pageId))
        trayTrash[item.id] = captured to index
        trashToken++
        state.value = state.value.copy(
            session = session.withoutPage(pageId),
            focusedPageId = state.value.focusedPageId.takeIf { it != pageId },
            trashedPage = TrashedPage(item.id, trashToken),
        )
    }

    private suspend fun deletePage(pageId: PageId) {
        val session = state.value.session ?: return
        // The page may be scanned again, so it is no longer one already taken; the lane, which owns the guard, forgets it.
        forgetLastRequests.incrementAndGet()
        persistence.discardPage(pageId)
        state.value = state.value.copy(
            session = session.withoutPage(pageId),
            focusedPageId = state.value.focusedPageId.takeIf { it != pageId },
        )
    }

    private suspend fun movePage(pageId: PageId, delta: Int) {
        val session = state.value.session ?: return
        val from = session.pages.indexOfFirst { it.id == pageId }
        if (from < 0) return
        val moved = session.moved(from, from + delta)
        persistence.reorder(session.documentId, moved.pages.map { it.id })
        state.value = state.value.copy(session = moved)
    }

    /** The message key of a split that failed while the session was being finished; set by the split, read by [finish]. */
    private var splitErrorKey: String? = null

    /**
     * Finishes the session: the active mode gets its post-processing, then the draft is promoted.
     * The mode runs first, so a composed or split document is complete before the library sees it.
     */
    private suspend fun finish() {
        val session = state.value.session ?: return
        // A second press while the join or split is still running would finish the same pages twice.
        if (session.isEmpty || state.value.busy) return
        state.value = state.value.copy(busy = true)
        val mode = modes.byId(state.value.activeModeId)
        mode.onSessionFinished(contextFor(session, mode))
        var current = state.value.session ?: session
        var blanks: List<Page> = emptyList()
        var blankItems: List<TrashItemId> = emptyList()
        if (state.value.duplexPhase == DuplexPhase.BACKS) {
            val merged = mergeDuplex(current, mode)
            current = merged.session
            blanks = merged.dropped
            blankItems = merged.trashed
        }
        val split = if (oneDocument) {
            null
        } else if (state.value.multiDocument) {
            splitEachPage(current)
        } else if (state.value.splitAtSeparators) {
            splitAtSeparators(current, mode)
        } else {
            null
        }
        // A split that failed is reported, not finished over: the draft is left for another press of Done.
        splitErrorKey?.let { key ->
            splitErrorKey = null
            state.value = state.value.copy(busy = false, lastErrorKey = key)
            return
        }
        val finishedId = if (split != null) {
            split.first()
        } else {
            persistence.finishSession(session.documentId)
            session.documentId
        }
        evidence?.end(session.documentId)
        // Finishing goes through the persistence layer, which cannot reach the pipeline; without this the finished
        // pages were never rendered, read (OCR) or indexed, so search found nothing — not even the title.
        (split ?: listOf(session.documentId)).forEach(actions::reprocess)
        state.value = state.value.copy(
            busy = false,
            finishedDocumentId = finishedId,
            finishedIdPhotoPageId = if (mode.opensIdPhotoMaker) current.pages.lastOrNull()?.id else null,
            finishNotice = FinishNotice(
                documents = split?.size ?: 1,
                droppedBlanks = blanks,
                droppedBlankItems = blankItems,
                glareReduction = glareReduction.also { glareReduction = null },
                stitched = stitched.also { stitched = null },
            ),
        )
    }

    /**
     * Puts the two passes of a stack in order (M1 1.16-02): a front, then its back, with the backs that are blank taken out.
     * A stack turned over brings the backs last sheet first; sheets turned one by one keep their order. Returns the session as it is now and the pages removed,
     * which are kept so the screen can offer to put them back.
     */
    private suspend fun mergeDuplex(session: CaptureSession, mode: CaptureMode): DuplexMerge {
        val fronts = state.value.frontPageIds.filter { id -> session.pages.any { it.id == id } }
        val baseline = state.value.baselinePageIds
        val backs = session.pages.filter { it.id !in baseline && it.id !in fronts }.map { it.id }
        if (fronts.isEmpty() || backs.isEmpty()) return DuplexMerge(session, emptyList(), emptyList())
        val context = contextFor(session, mode)
        val blank = if (state.value.dropBlankBacks) backs.filter { isBlank(context, it) }.toSet() else emptySet()
        val merged = Duplex.interleave(fronts, backs, state.value.backOrder)
        val before = session.pages.filter { it.id in baseline }.map { it.id }
        persistence.reorder(session.documentId, before + merged)
        // The blanks go to Trash before their rows leave, as a deleted page does, so their files stay until the purge and Undo
        // can put them back from there.
        val gone = blank.mapNotNull { repository.page(it) }
        val title = repository.document(session.documentId)?.title.orEmpty()
        val trashed = trash?.takeIf { gone.isNotEmpty() }
            ?.addPages(gone) { page -> String.format(pageTitleTemplate, title, page.index + 1) }
            ?: emptyList()
        val removed = if (gone.isEmpty()) emptyList() else actions.deletePages(gone.map { it.id }).getOrNull().orEmpty()
        val byId = session.pages.associateBy { it.id }
        val pages = (before + merged).filter { it !in blank }.mapNotNull { byId[it] }
        val next = session.copy(pages = pages)
        state.value = state.value.copy(session = next, duplexPhase = DuplexPhase.OFF, frontPageIds = emptyList())
        return DuplexMerge(next, removed, trashed.map { it.id })
    }

    /** What a two-sided stack's merge left out: the session, the blank backs taken out, and their Trash rows, if any. */
    private data class DuplexMerge(val session: CaptureSession, val dropped: List<Page>, val trashed: List<TrashItemId>)

    /** True when a back has almost nothing printed on it: ink on under 0.3% of the page, measured on the page and not the desk. */
    private suspend fun isBlank(context: CaptureContext, pageId: PageId): Boolean = runCatching {
        // A page that cannot be read is kept: finishing must never be stopped, or a page lost, by a picture that will not decode.
        val luma = pageLuma(context, pageId, BLANK_CHECK_EDGE) ?: return@runCatching false
        Duplex.isBlank(AutoEnhance.statsOf(luma.width, luma.height, luma.luminance))
    }.getOrDefault(false)

    /** A page's picture cut to the page the camera found in it, so a mark at the top of the page is at the top of the picture. */
    private suspend fun pageLuma(context: CaptureContext, pageId: PageId, edge: Int): LumaImage? =
        context.lumaOf(pageId, edge)?.let { cropToPage(it, pageId) }

    /** [luma], a page's whole picture, cut to the page's crop; the picture itself when the page has none. */
    private suspend fun cropToPage(luma: LumaImage, pageId: PageId): LumaImage {
        val points = repository.page(pageId)?.recipe?.quad?.points ?: return luma
        return LumaCrop.toBox(
            luma,
            left = points.minOf { it.x },
            top = points.minOf { it.y },
            right = points.maxOf { it.x },
            bottom = points.maxOf { it.y },
        )
    }

    /**
     * Cuts the session into documents at its separator sheets (M1 1.16-03, 1.16-04). Null when no page is a separator, or when
     * nothing but separators was taken, and the session is then finished whole.
     */
    private suspend fun splitAtSeparators(session: CaptureSession, mode: CaptureMode): List<DocumentId>? {
        val baseline = state.value.baselinePageIds
        val added = session.pages.filter { it.id !in baseline }
        if (added.isEmpty()) return null
        val context = contextFor(session, mode)
        val readings = added.map { it.id to readPage(context, it.id) }
        if (!SessionSplit.hasSeparator(readings.map { it.second })) return null
        val groups = SessionSplit.split(readings)
        if (groups.isEmpty()) return null
        val base = repository.document(session.documentId)?.title ?: sessionTitle
        val result = persistence.finishSessionSplit(
            draft = session.documentId,
            separatorPageIds = readings.filter { it.second.separator }.map { it.first },
            groups = groups.map { SplitGroup(it.pages, it.asn, it.barcode, it.barcodeFormat) },
            titleFor = { index, count ->
                String.format(java.util.Locale.getDefault(), splitTitleTemplate, base, index, count)
            },
        )
        result.errorOrNull()?.let { splitErrorKey = it.messageKey }
        return result.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** Makes each page the session took into a document of its own (M1 1.18-01); null when it took fewer than two. */
    private suspend fun splitEachPage(session: CaptureSession): List<DocumentId>? {
        val added = session.pages.filter { it.id !in state.value.baselinePageIds }
        if (added.size < 2) return null
        val base = repository.document(session.documentId)?.title ?: sessionTitle
        val result = persistence.finishSessionSplit(
            draft = session.documentId,
            separatorPageIds = emptyList(),
            groups = added.map { SplitGroup(listOf(it.id), asn = null, barcode = null) },
            titleFor = { index, count ->
                String.format(java.util.Locale.getDefault(), splitTitleTemplate, base, index, count)
            },
        )
        result.errorOrNull()?.let { splitErrorKey = it.messageKey }
        return result.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** What a page says about the stack: the codes on it, and whether it carries the patch. */
    private suspend fun readPage(context: CaptureContext, pageId: PageId): PageReading = runCatching {
        // A page that cannot be read is an ordinary page: finishing must never be stopped by a picture that will not decode.
        val luma = context.lumaOf(pageId, SEPARATOR_EDGE) ?: return@runCatching PageReading()
        val reader = barcodes?.takeIf { it.isAvailable() }
        val decoded = reader?.decode(luma.luminance, luma.width, luma.height).orEmpty()
        val texts = decoded.map { it.text }
        val formats = decoded.associate { it.text to it.symbology.name }
        // The bars are looked for in the same decode, cut to the page: decoding the original a second time doubled the
        // cost of finishing a stack.
        val page = cropToPage(luma, pageId)
        SeparatorReader.read(texts, patchT = PatchT.detect(page), formats = formats)
    }.getOrDefault(PageReading())

    /**
     * Sends this session's pages to Trash and closes the camera (Milestone R D5, the ROADMAP's call: a mis-tap costs one
     * tap). A new scan's whole draft goes, as one camera scan in Trash that Put back makes the unfinished scan again; a
     * document the camera was only adding pages to keeps everything it had before the camera opened, and the added pages go
     * to Trash one by one (FR-CAP-010). Nothing is purged here: the files stay until Trash lets them go.
     */
    private suspend fun discard() {
        val session = state.value.session ?: return
        val baseline = state.value.baselinePageIds
        val added = session.pages.filter { it.id !in baseline }
        state.value = state.value.copy(busy = true)
        if (baseline.isEmpty()) {
            actions.trash(session.documentId)
            evidence?.end(session.documentId)
            state.value = state.value.copy(
                busy = false,
                session = null,
                discarded = DiscardedScan(pages = added.size, documentId = session.documentId),
            )
            return
        }
        val trash = trash
        val itemIds = if (trash == null) {
            added.forEach { persistence.discardPage(it.id) }
            emptyList()
        } else {
            val title = repository.document(session.documentId)?.title.orEmpty()
            val pages = added.mapNotNull { repository.page(it.id) }
            val items = trash.addPages(pages) { page -> String.format(pageTitleTemplate, title, page.index + 1) }
            repository.deletePages(added.map { it.id })
            items.map { it.id }
        }
        state.value = state.value.copy(
            busy = false,
            session = session.copy(pages = session.pages.filter { it.id in baseline }),
            focusedPageId = null,
            discarded = DiscardedScan(pages = added.size, itemIds = itemIds),
        )
    }

    /** The surface a mode is allowed to touch. */
    private fun contextFor(session: CaptureSession, mode: CaptureMode) = object : CaptureContext {
        override val documentId: DocumentId = session.documentId
        override val mode: SourceMode = mode.info.sourceMode
        override val docType: DocumentType = mode.info.defaultDocType
        override val pageCount: Int get() = state.value.session?.pages?.size ?: 0

        override suspend fun removePage(pageId: PageId) {
            deletePage(pageId)
        }

        override suspend fun reorderPages(orderedIds: List<PageId>) {
            persistence.reorder(session.documentId, orderedIds)
            // The session as it is now, not as it was when this context was made: a mode that copied a page a moment ago
            // (a book spread's second half) must not see that copy dropped from the tray by the reorder.
            val current = state.value.session ?: session
            val byId = current.pages.associateBy { it.id }
            val reordered = orderedIds.mapNotNull { byId[it] }
            state.value = state.value.copy(session = current.copy(pages = reordered))
        }

        override suspend fun setFilter(pageId: PageId, filterId: String) {
            val page = repository.page(pageId) ?: return
            repository.updateRecipe(pageId, page.recipe.copy(filter = page.recipe.filter.copy(id = filterId)))
        }

        override suspend fun setRecipeOps(pageId: PageId, ops: List<RecipeOp>) {
            val page = repository.page(pageId) ?: return
            repository.updateRecipe(pageId, page.recipe.copy(ops = ops))
        }

        override suspend fun setDocumentType(docType: DocumentType, confidence: Float?) {
            repository.setDocumentType(session.documentId, docType, confidence)
        }

        override fun pageIds(): List<PageId> =
            state.value.session?.pages?.map { it.id } ?: emptyList()

        override fun lastPageId(): PageId =
            state.value.session?.pages?.lastOrNull()?.id
                ?: error("A mode asked for the last page of an empty session")

        override fun capturedThisSession(): List<PageId> =
            pageIds().filterNot { it in state.value.baselinePageIds }

        override suspend fun fuseGlare(pageIds: List<PageId>): PageId? {
            val moves = pageMoves ?: return null
            val result = moves.fuseGlare(pageIds).getOrNull()
            glareReduction = result?.glareReduction ?: GLARE_NOT_COMBINED
            val made = result?.madePage ?: return null
            val page = repository.page(made) ?: return null
            state.value = state.value.copy(
                session = state.value.session?.let { existing ->
                    val at = existing.pages.indexOfFirst { it.id in pageIds }.coerceAtLeast(0)
                    val kept = existing.pages.filterNot { it.id in pageIds }
                    val pages = kept.toMutableList().apply { add(at.coerceAtMost(kept.size), page.toCapturedPage()) }
                    existing.copy(pages = pages)
                },
            )
            return made
        }

        override suspend fun stitch(pageIds: List<PageId>): PageId? {
            val moves = pageMoves ?: return null
            val made = moves.stitch(pageIds).getOrNull()?.madePage
            stitched = made != null
            made ?: return null
            val page = repository.page(made) ?: return null
            state.value = state.value.copy(
                session = state.value.session?.let { existing ->
                    val at = existing.pages.indexOfFirst { it.id in pageIds }.coerceAtLeast(0)
                    val kept = existing.pages.filterNot { it.id in pageIds }
                    val pages = kept.toMutableList().apply { add(at.coerceAtMost(kept.size), page.toCapturedPage()) }
                    existing.copy(pages = pages)
                },
            )
            return made
        }

        override suspend fun noteEvidence(): String? {
            val host = evidence ?: return null
            val stamp = scanning?.get()?.evidenceStamp ?: false
            return host.begin(documentId, stamp)
        }

        override fun note(key: String) {
            state.update { it.copy(modeNote = key) }
        }

        override suspend fun lumaOf(pageId: PageId, maxEdgePx: Int): LumaImage? {
            val path = originalPathOf(pageId).takeIf { it.isNotEmpty() } ?: return null
            return withContext(workContext) { loadLuma(path, maxEdgePx) }
        }

        override suspend fun composeSheet(paper: PaperPreset, placements: List<SheetPlacement>): PageId? {
            val composer = sheets ?: return null
            val page = composer.compose(session.documentId, paper, placements) ?: return null
            state.value = state.value.copy(
                session = state.value.session?.let { existing ->
                    existing.copy(
                        pages =
                            existing.pages + page.toCapturedPage(),
                    )
                },
            )
            return page.id
        }

        override fun originalPathOf(pageId: PageId): String =
            state.value.session?.pages?.firstOrNull { it.id == pageId }?.originalPath.orEmpty()

        override suspend fun duplicatePage(pageId: PageId): PageId? {
            // The copy lives in the repository, because duplicating a page means copying its original
            // file as well as its row, and only that layer touches storage (ARD 5.2 rule 3).
            val copy = repository.duplicatePage(pageId).getOrNull() ?: return null
            state.value = state.value.copy(
                session = state.value.session?.let { existing ->
                    val index = existing.pages.indexOfFirst { it.id == pageId }
                    val pages = existing.pages.toMutableList()
                    pages.add(if (index >= 0) index + 1 else pages.size, copy.toCapturedPage())
                    existing.copy(pages = pages)
                },
            )
            return copy.id
        }
        override suspend fun setPageSize(pageSize: PageSize) {
            val page = state.value.session?.pages?.lastOrNull() ?: return
            val stored = repository.page(page.id) ?: return
            repository.updateRecipe(page.id, stored.recipe.copy(pageSize = pageSize))
        }

        override suspend fun setTitle(title: String) {
            repository.rename(session.documentId, title)
        }

        override suspend fun setCrop(pageId: PageId, quad: Quad) {
            val page = repository.page(pageId) ?: return
            repository.updateRecipe(pageId, page.recipe.copy(quad = quad))
        }
    }

    /**
     * Work that must finish after the ViewModel has gone: viewModelScope is cancelled before [onCleared] runs, so a launch
     * from there never starts.
     */
    private val leaveScope = CoroutineScope(SupervisorJob() + workContext)

    override fun onCleared() {
        frames.close()
        // The camera is released directly, not in a coroutine: viewModelScope is already cancelled here, and a launch
        // would never run, leaving the camera bound and its indicator on. onCleared runs on the main thread, where CameraX unbinds.
        facade.stop()
        val session = state.value.session
        // The draft with pages stays on disk on purpose: that is what makes the next launch recoverable. A draft that
        // nothing was taken into has nothing to recover, and no screen would show it again, so it is removed.
        if (session != null && session.isEmpty && !state.value.resumedDraft && state.value.finishedDocumentId == null) {
            val documentId = session.documentId
            evidence?.end(documentId)
            leaveScope.launch { persistence.discardSession(documentId) }
        }
    }
}

/** Result of an action that only the screen needs to know about. */
typealias CaptureOutcome = OsResult<Unit>
/** The session's view of a page: the same record with the fields the tray needs. */
private fun Page.toCapturedPage(): CapturedPage = CapturedPage(
    id = id,
    originalPath = originalPath,
    // A Page does not carry its file's hash, so none is claimed: empty, as a resumed session's pages have it.
    originalHash = "",
    width = width,
    height = height,
    capturedAt = kotlin.time.Instant.fromEpochMilliseconds(0),
)

private const val NANOS_PER_MILLI = 1_000_000L

/** No advice: what a mode that is not looking for a page shows. */
private val NO_GUIDANCE = Guidance(Guidance.Hint.NONE, GuidanceScores(), readyToCapture = false)

/** How often Text grab reads the viewfinder: often enough to follow a hand, rarely enough for a Lite phone. */
private const val LIVE_TEXT_EVERY_MS = 1_500L

/** [FinishNotice.glareReduction] when the shots could not be combined. */
internal const val GLARE_NOT_COMBINED = -1f

/** A barcode outline is four corners, so eight fractions. */
private const val CORNER_FLOATS = 8

/**
 * Puts [page] at the index [replaced] had in [before], after [replaced] has been removed from this session.
 * A retake keeps the page's place in the tray, which is what makes it a retake and not a delete plus a capture.
 */
private fun CaptureSession.withPageAt(page: CapturedPage, replaced: PageId, before: CaptureSession): CaptureSession {
    val index = before.pages.indexOfFirst { it.id == replaced }.coerceAtLeast(0)
    val without = pages.filterNot { it.id == page.id }
    return copy(pages = without.toMutableList().apply { add(index.coerceAtMost(size), page) })
}

private fun TextGrabOutcome.toState(): TextGrabState = when (this) {
    is TextGrabOutcome.Lines -> TextGrabState.Lines(lines)
    TextGrabOutcome.Unavailable -> TextGrabState.Unavailable
    is TextGrabOutcome.Failed -> TextGrabState.Failed(reasonKey)
}

/** How far, as a fraction of the picture, a corner found in the still may be from the viewfinder's and still be the same page. */
private const val STILL_OUTLINE_AGREEMENT = 0.08f

private const val BLANK_CHECK_EDGE = 400
private const val SEPARATOR_EDGE = 1600

internal fun decodeLuma(path: String, maxEdgePx: Int): LumaImage? {
    val bitmap = UprightBitmap.decodeFile(path, maxEdgePx) ?: return null
    return try {
        Luma.fromBitmap(bitmap)
    } finally {
        bitmap.recycle()
    }
}
