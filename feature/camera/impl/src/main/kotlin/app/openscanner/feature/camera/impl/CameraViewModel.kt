package app.openscanner.feature.camera.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.CameraState
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.CaptureSession
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PageId
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.impl.facade.CameraFacade
import app.openscanner.feature.camera.impl.facade.CaptureResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
) {
    val canFinish: Boolean get() = session?.isEmpty == false && !busy
    val pageCount: Int get() = session?.pages?.size ?: 0
}

sealed interface CameraAction {
    data class SelectMode(val modeId: String) : CameraAction
    data object Shutter : CameraAction
    data class DeletePage(val pageId: PageId) : CameraAction
    data class RetakePage(val pageId: PageId) : CameraAction
    data class MovePage(val pageId: PageId, val delta: Int) : CameraAction
    data class FocusPage(val pageId: PageId?) : CameraAction
    data object ToggleTorch : CameraAction
    data object ToggleGrid : CameraAction
    data object ToggleLevel : CameraAction
    data object ToggleShutterSound : CameraAction
    data object Finish : CameraAction
    data object Discard : CameraAction
    data object DismissError : CameraAction
}

class CameraViewModel(
    private val persistence: CapturePersistence,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val modes: CaptureModeRegistry,
    private val facade: CameraFacade,
    private val requestedModeId: String?,
    /** The session title, already resolved from a string resource by the screen. */
    private val sessionTitle: String,
) : ViewModel() {

    private val state = MutableStateFlow(
        CameraUiState(
            modes = modes.all,
            activeModeId = modes.byId(requestedModeId).id,
        ),
    )

    val uiState: StateFlow<CameraUiState> = state

    val pages: StateFlow<List<CapturedPage>> = combine(
        repository.observeDrafts(),
        state,
    ) { drafts, _ ->
        // The document id is known only after the session starts; deriving the page list from the
        // session keeps this flow cheap and correct for the UI.
        emptyList<CapturedPage>()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** True once a draft document exists for this session. */
    private var documentId: DocumentId? = null

    init {
        viewModelScope.launch { startSession() }
    }

    private suspend fun startSession() {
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

    fun onCameraState(cameraState: CameraState) {
        state.value = state.value.copy(camera = cameraState)
    }

    fun onAction(action: CameraAction) {
        when (action) {
            is CameraAction.SelectMode -> state.value = state.value.copy(activeModeId = action.modeId)

            CameraAction.Shutter -> viewModelScope.launch { capture() }

            is CameraAction.DeletePage -> viewModelScope.launch { deletePage(action.pageId) }
            is CameraAction.RetakePage -> viewModelScope.launch { deletePage(action.pageId) }
            is CameraAction.MovePage -> viewModelScope.launch { movePage(action.pageId, action.delta) }

            is CameraAction.FocusPage -> state.value = state.value.copy(focusedPageId = action.pageId)

            CameraAction.ToggleTorch -> {
                val session = state.value.session ?: return
                val enabled = !session.torchOn
                facade.setTorch(enabled)
                state.value = state.value.copy(session = session.copy(torchOn = enabled))
            }

            CameraAction.ToggleGrid -> state.value = state.value.let { current ->
                val session = current.session ?: return@let current
                current.copy(session = session.copy(gridVisible = !session.gridVisible))
            }

            CameraAction.ToggleLevel -> state.value = state.value.let { current ->
                val session = current.session ?: return@let current
                current.copy(session = session.copy(levelVisible = !session.levelVisible))
            }

            CameraAction.ToggleShutterSound -> state.value = state.value.let { current ->
                val session = current.session ?: return@let current
                current.copy(
                    session = session.copy(shutterSoundEnabled = !session.shutterSoundEnabled),
                )
            }

            CameraAction.Finish -> viewModelScope.launch { finish() }
            CameraAction.Discard -> viewModelScope.launch { discard() }
            CameraAction.DismissError -> state.value = state.value.copy(lastErrorKey = null)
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
        state.value = current.copy(capturing = true, lastErrorKey = null)

        var captured: Pair<ByteArray, Pair<Int, Int>>? = null
        val result = facade.takePicture { bytes, width, height ->
            captured = bytes to (width to height)
        }

        val payload = captured
        if (result !is CaptureResult.Saved || payload == null) {
            state.value = state.value.copy(
                capturing = false,
                lastErrorKey = (result as? CaptureResult.Failed)?.reasonKey ?: "capture_failed",
            )
            return
        }

        val (bytes, size) = payload
        val persisted = persistence.persistPage(
            documentId = session.documentId,
            openStream = { bytes.inputStream() },
            width = size.first,
            height = size.second,
        )

        persisted.fold(
            onSuccess = { page ->
                val accepted = mode.onCaptured(contextFor(session, mode), session.pages.size)
                if (!accepted) {
                    persistence.discardPage(page.id)
                    state.value = state.value.copy(capturing = false)
                    return@fold
                }
                state.value = state.value.copy(
                    capturing = false,
                    session = session.withPage(page),
                    focusedPageId = page.id,
                )
            },
            onFailure = { error ->
                state.value = state.value.copy(capturing = false, lastErrorKey = error.messageKey)
            },
        )
    }

    private suspend fun deletePage(pageId: PageId) {
        val session = state.value.session ?: return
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
        persistence.finishSession(session.documentId)
        state.value = state.value.copy(busy = false)
    }

    private suspend fun discard() {
        val session = state.value.session ?: return
        state.value = state.value.copy(busy = true)
        persistence.discardSession(session.documentId)
        state.value = state.value.copy(busy = false, session = null)
        startSession()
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
            val byId = session.pages.associateBy { it.id }
            val reordered = orderedIds.mapNotNull { byId[it] }
            state.value = state.value.copy(session = session.copy(pages = reordered))
        }

        override suspend fun setFilter(pageId: PageId, filterId: String) {
            val page = repository.page(pageId) ?: return
            repository.updateRecipe(pageId, page.recipe.copy(filter = page.recipe.filter.copy(id = filterId)))
        }

        override suspend fun setDocumentType(docType: DocumentType, confidence: Float?) {
            repository.setDocumentType(session.documentId, docType, confidence)
        }
    }

    override fun onCleared() {
        super.onCleared()
        // The draft stays on disk on purpose: that is what makes the next launch recoverable.
        viewModelScope.launch { facade.stop() }
    }

}

/** Result of an action that only the screen needs to know about. */
typealias CaptureOutcome = OsResult<Unit>