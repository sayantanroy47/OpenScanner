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
import app.openscanner.core.datastore.TypedSettingsStore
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
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionHints
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.LumaPool
import app.openscanner.engine.imaging.QuadSmoother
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
            else -> modes.firstOrNull { it.id == activeModeId }?.promptKey(pageCount)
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

/** The pass of a two-sided stack the camera is on (M1 1.16-02). */
enum class DuplexPhase {
    OFF,

    /** The fronts are being taken. */
    FRONTS,

    /** The stack has been turned over and the backs are being taken. */
    BACKS,
}

/**
 * What finishing a session did besides saving it (M1 1.16): how many documents it made, and the blank backs it took out,
 * which the screen offers to put back.
 */
data class FinishNotice(
    val documents: Int,
    val droppedBlanks: List<Page>,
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
    data object Discard : CameraAction
    data object DismissError : CameraAction

    /** Closes the barcode sheet; the same code is not offered again until it has left the picture. */
    data object DismissBarcode : CameraAction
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
) : ViewModel() {
    private val state = MutableStateFlow(
        CameraUiState(
            modes = modes.all,
            activeModeId = modes.byId(requestedModeId).id,
            canSplit = !oneDocument,
        ),
    )

    val uiState: StateFlow<CameraUiState> = state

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
                        session = it.session?.copy(shutterSoundEnabled = settings.shutterSound),
                    )
                }
            }
        }
        viewModelScope.launch { startSession() }
        viewModelScope.launch(analysisContext) {
            for (frame in frames) {
                try {
                    analyse(frame)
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
        val mode = modes.byId(requestedModeId)
        val result = persistence.startSession(
            title = sessionTitle,
            sourceMode = mode.info.sourceMode,
            docType = mode.info.defaultDocType,
        )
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
        state.value = state.value.copy(
            activeModeId = mode.id,
            modeNote = null,
            liveText = emptyList(),
            barcodeResult = null,
            detectedQuad = null,
            textGrab = TextGrabState.None,
        )
        barcodeTracker.reset()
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
            lastErrorKey = (cameraState as? CameraState.Failed)?.reasonKey ?: state.value.lastErrorKey,
        )
        if (cameraState !is CameraState.Previewing) {
            // A paused viewfinder has no steady hand to report on, and keeping the last verdict would
            // leave "hold still" on screen behind a permission prompt.
            guidanceResetRequested = true
            detectors?.reset()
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

    private suspend fun analyse(frame: LumaImage) {
        if (guidanceResetRequested) {
            guidanceResetRequested = false
            guidanceEngine.reset()
            smoother.reset()
        }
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
        val detection = detectors?.detect(frame, hints) ?: Detection.fullFrame()
        val quad = smoother.update(detection.quad.takeIf { detection.isUsable })
        latestQuad = quad
        if (state.value.multiDocument && mode.createsDocument) {
            val all = detectors?.detectAll(frame, hints).orEmpty().map { it.quad }
            latestQuads = all
            state.update { it.copy(detectedQuads = all) }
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
            var fire = pageTurn.onFrame(guidance.scores.steadiness, good, now) &&
                !state.value.capturing && !state.value.busy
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
            var fire = continuousPolicy.onFrame(good, guidance.scores.sharpness) &&
                !state.value.capturing && !state.value.busy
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
            shouldFire = guidance.readyToCapture && windowElapsed && !state.value.capturing && !state.value.busy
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
            onAction(CameraAction.Shutter)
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
        val bytes = frame.luminance.copyOf(frame.width * frame.height)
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
                app.openscanner.core.common.OsLog.w("Camera", "barcode history not written: ${failure::class.simpleName}: ${failure.message}")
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
            }

            CameraAction.Shutter -> {
                viewModelScope.launch { capture() }
            }

            is CameraAction.DeletePage -> {
                viewModelScope.launch { deletePage(action.pageId) }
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
                // The screen restarts the camera when this changes; the lens is bound by `start`.
                state.update { it.copy(activeLensId = next, camera = CameraState.Idle) }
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
                viewModelScope.launch { discard() }
            }

            CameraAction.ToggleMultiDocument -> {
                state.update { it.copy(multiDocument = !it.multiDocument, detectedQuads = emptyList()) }
                latestQuads = emptyList()
            }

            CameraAction.ToggleHandsFree -> {
                state.update { it.copy(handsFree = !it.handsFree) }
                pageTurn.reset()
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
                continuousPolicy.reset()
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
                state.update { current ->
                    val fronts = current.session?.pages.orEmpty().filter { it.id !in current.baselinePageIds }
                    if (current.duplexPhase != DuplexPhase.FRONTS || fronts.isEmpty()) {
                        current
                    } else {
                        // The fingerprints of the fronts are forgotten: a back is never a duplicate of a front.
                        duplicates.forget()
                        current.copy(duplexPhase = DuplexPhase.BACKS, frontPageIds = fronts.map { it.id })
                    }
                }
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
        }
    }

    /**
     * Takes a still and persists it.
     *
     * The original is written before anything else touches it (ARD 7.5), and the mode gets its say
     * only after the bytes are safe, so a mode can reject a capture but never lose one.
     */
    private suspend fun capture() {
        val current = state.value
        val session = current.session ?: return
        val mode = modes.byId(current.activeModeId)
        if (current.capturing) return
        state.value = current.copy(capturing = true, lastErrorKey = null, modeNote = null)

        // The outline the user was looking at when they pressed, taken before the shutter's own latency.
        val quadAtShutter = latestQuad
        val quadsAtShutter = if (current.multiDocument) latestQuads else emptyList()
        var captured: CapturedStill? = null
        val result = facade.takePicture { still ->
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
        val pageQuad = quadAtShutter?.let { StillGeometry.toStill(it, viewport) } ?: viewport.asQuad()
        val quarterTurned = still.rotationDegrees % 180 != 0
        val persisted = persistence.persistPage(
            documentId = session.documentId,
            openStream = { still.jpeg.inputStream() },
            width = if (quarterTurned) still.height else still.width,
            height = if (quarterTurned) still.width else still.height,
            quad = pageQuad,
        )

        persisted.fold(
            onSuccess = { page ->
                // The page joins the session before the mode hears about it: a mode that asks for the last
                // page (a book spread, an ID card second side) must get the page that was just taken.
                val withPage = session.withPage(page)
                state.value = state.value.copy(session = withPage, focusedPageId = page.id)
                val accepted = mode.onCaptured(contextFor(withPage, mode), withPage.pages.size - 1)
                if (!accepted) {
                    persistence.discardPage(page.id)
                    state.value = state.value.copy(
                        capturing = false,
                        session = state.value.session?.withoutPage(page.id),
                        focusedPageId = null,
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
                    persistence.replacePage(session.documentId, retaking, page.id)
                    state.update {
                        it.copy(
                            session = it.session?.withoutPage(retaking)?.withPageAt(page, retaking, session),
                            baselinePageIds = it.baselinePageIds - retaking,
                            quality = it.quality - retaking,
                            pendingRetake = null,
                        )
                    }
                    if (retakePageId != null) finish()
                }
                checkQuality(page.id)
                // A mode may have made more pages of this shot (a book spread's second half): they are checked and get a
                // picture in the tray too, now that the mode has given them their crops.
                state.value.session?.pages
                    ?.filter {
                        it.id != page.id && it.id !in state.value.thumbnails &&
                            it.id !in state.value.baselinePageIds
                    }
                    ?.forEach { checkQuality(it.id) }
                // Several documents: the other pages in the picture are kept too, each cut by its own outline from the
                // same still, so one press of the shutter makes as many pages as there are pages on the table (1.18-01).
                quadsAtShutter.drop(1).forEach { other ->
                    val extra = persistence.persistPage(
                        documentId = session.documentId,
                        openStream = { still.jpeg.inputStream() },
                        width = if (quarterTurned) still.height else still.width,
                        height = if (quarterTurned) still.width else still.height,
                        quad = StillGeometry.toStill(other, viewport),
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

    /** Runs the quality check off the capture path; the result only decorates the tray (FR-CAP-008). */
    private fun checkQuality(pageId: PageId) {
        viewModelScope.launch {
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
        }
    }

    private suspend fun deletePage(pageId: PageId) {
        val session = state.value.session ?: return
        // The page may be scanned again, so it is no longer one already taken.
        duplicates.forgetLast()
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

    /**
     * Finishes the session: the active mode gets its post-processing, then the draft is promoted.
     * The mode runs first, so a composed or split document is complete before the library sees it.
     */
    private suspend fun finish() {
        val session = state.value.session ?: return
        if (session.isEmpty) return
        state.value = state.value.copy(busy = true)
        val mode = modes.byId(state.value.activeModeId)
        mode.onSessionFinished(contextFor(session, mode))
        var current = state.value.session ?: session
        var blanks: List<Page> = emptyList()
        if (state.value.duplexPhase == DuplexPhase.BACKS) {
            val merged = mergeDuplex(current, mode)
            current = merged.first
            blanks = merged.second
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
        val finishedId = if (split != null) {
            split.first()
        } else {
            persistence.finishSession(session.documentId)
            session.documentId
        }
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
    private suspend fun mergeDuplex(session: CaptureSession, mode: CaptureMode): Pair<CaptureSession, List<Page>> {
        val fronts = state.value.frontPageIds.filter { id -> session.pages.any { it.id == id } }
        val baseline = state.value.baselinePageIds
        val backs = session.pages.filter { it.id !in baseline && it.id !in fronts }.map { it.id }
        if (fronts.isEmpty() || backs.isEmpty()) return session to emptyList()
        val context = contextFor(session, mode)
        val blank = if (state.value.dropBlankBacks) backs.filter { isBlank(context, it) }.toSet() else emptySet()
        val merged = Duplex.interleave(fronts, backs, state.value.backOrder)
        val before = session.pages.filter { it.id in baseline }.map { it.id }
        persistence.reorder(session.documentId, before + merged)
        val removed = if (blank.isEmpty()) emptyList() else actions.deletePages(blank.toList()).getOrNull().orEmpty()
        val byId = session.pages.associateBy { it.id }
        val pages = (before + merged).filter { it !in blank }.mapNotNull { byId[it] }
        val next = session.copy(pages = pages)
        state.value = state.value.copy(session = next, duplexPhase = DuplexPhase.OFF, frontPageIds = emptyList())
        return next to removed
    }

    /** True when a back has almost nothing printed on it: ink on under 0.3% of the page, measured on the page and not the desk. */
    private suspend fun isBlank(context: CaptureContext, pageId: PageId): Boolean = runCatching {
        // A page that cannot be read is kept: finishing must never be stopped, or a page lost, by a picture that will not decode.
        val luma = pageLuma(context, pageId, BLANK_CHECK_EDGE) ?: return@runCatching false
        Duplex.isBlank(AutoEnhance.statsOf(luma.width, luma.height, luma.luminance))
    }.getOrDefault(false)

    /** A page's picture cut to the page the camera found in it, so a mark at the top of the page is at the top of the picture. */
    private suspend fun pageLuma(context: CaptureContext, pageId: PageId, edge: Int): LumaImage? {
        val luma = context.lumaOf(pageId, edge) ?: return null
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
        val made = persistence.finishSessionSplit(
            draft = session.documentId,
            separatorPageIds = readings.filter { it.second.separator }.map { it.first },
            groups = groups.map { SplitGroup(it.pages, it.asn, it.barcode, it.barcodeFormat) },
            titleFor = { index, count ->
                String.format(java.util.Locale.getDefault(), splitTitleTemplate, base, index, count)
            },
        ).getOrNull()
        return made?.takeIf { it.isNotEmpty() }
    }

    /** Makes each page the session took into a document of its own (M1 1.18-01); null when it took fewer than two. */
    private suspend fun splitEachPage(session: CaptureSession): List<DocumentId>? {
        val added = session.pages.filter { it.id !in state.value.baselinePageIds }
        if (added.size < 2) return null
        val base = repository.document(session.documentId)?.title ?: sessionTitle
        val made = persistence.finishSessionSplit(
            draft = session.documentId,
            separatorPageIds = emptyList(),
            groups = added.map { SplitGroup(listOf(it.id), asn = null, barcode = null) },
            titleFor = { index, count ->
                String.format(java.util.Locale.getDefault(), splitTitleTemplate, base, index, count)
            },
        ).getOrNull()
        return made?.takeIf { it.isNotEmpty() }
    }

    /** What a page says about the stack: the codes on it, and whether it carries the patch. */
    private suspend fun readPage(context: CaptureContext, pageId: PageId): PageReading = runCatching {
        // A page that cannot be read is an ordinary page: finishing must never be stopped by a picture that will not decode.
        val luma = context.lumaOf(pageId, SEPARATOR_EDGE) ?: return@runCatching PageReading()
        val reader = barcodes?.takeIf { it.isAvailable() }
        val decoded = reader?.decode(luma.luminance, luma.width, luma.height).orEmpty()
        val texts = decoded.map { it.text }
        val formats = decoded.associate { it.text to it.symbology.name }
        val page = pageLuma(context, pageId, SEPARATOR_EDGE)
        SeparatorReader.read(texts, patchT = page != null && PatchT.detect(page), formats = formats)
    }.getOrDefault(PageReading())

    /**
     * Throws away this session's pages. A new scan loses its whole draft; a document the camera was only
     * adding pages to keeps everything it had before the camera opened (FR-CAP-010).
     */
    private suspend fun discard() {
        val session = state.value.session ?: return
        val baseline = state.value.baselinePageIds
        state.value = state.value.copy(busy = true)
        if (baseline.isEmpty()) {
            persistence.discardSession(session.documentId)
            state.value = state.value.copy(busy = false, session = null)
            startSession()
        } else {
            session.pages.filter { it.id !in baseline }.forEach { persistence.discardPage(it.id) }
            state.value = state.value.copy(
                busy = false,
                session = session.copy(pages = session.pages.filter { it.id in baseline }),
                focusedPageId = null,
            )
        }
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

    override fun onCleared() {
        frames.close()
        // The draft stays on disk on purpose: that is what makes the next launch recoverable.
        viewModelScope.launch { facade.stop() }
    }
}

/** Result of an action that only the screen needs to know about. */
typealias CaptureOutcome = OsResult<Unit>
/** The session's view of a page: the same record with the fields the tray needs. */
private fun Page.toCapturedPage(): CapturedPage = CapturedPage(
    id = id,
    originalPath = originalPath,
    // The hash is the file's own identity and the copy shares the bytes, so it carries over.
    originalHash = engineVersion,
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
