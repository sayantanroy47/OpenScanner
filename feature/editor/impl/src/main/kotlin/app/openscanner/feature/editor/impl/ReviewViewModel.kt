// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.data.trash.addPages
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.document.UndoToken
import app.openscanner.core.domain.imaging.FilterSwatches
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.StillPageDetector
import app.openscanner.core.domain.imaging.detect
import app.openscanner.core.domain.ops.BlurMode
import app.openscanner.core.domain.ops.BlurOp
import app.openscanner.core.domain.ops.BrushPaths
import app.openscanner.core.domain.ops.BrushStroke
import app.openscanner.core.domain.ops.ColorDropoutOp
import app.openscanner.core.domain.ops.DewarpOp
import app.openscanner.core.domain.ops.FadedRestoreOp
import app.openscanner.core.domain.ops.FingerRemovalOp
import app.openscanner.core.domain.ops.GridRemovalOp
import app.openscanner.core.domain.ops.InpaintOp
import app.openscanner.core.domain.ops.MagicWand
import app.openscanner.core.domain.ops.NormalizePageOp
import app.openscanner.core.domain.ops.OpSchema
import app.openscanner.core.domain.quality.PageQualities
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.Quad
import app.openscanner.core.ui.crop.CropEditor
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.ocr.PageQualityReport
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the review screen is showing: the finished page, or the original with the crop over it. */
enum class ReviewMode {
    /** The render, with the filters; the screen the artboard draws. */
    RESULT,

    /** The original, with the quad and its handles (FR-EDT-001, FR-EDT-002). */
    CROP,

    /** The render, with a brush to rub out what should not be on the page (M1 1.19-02). */
    ERASE,

    /** The render, with a brush that pixelates or blurs what it covers, so it cannot be read (FR-EDT-018). */
    BLUR,
}

/**
 * The review screen's state (FR-CAP-004, FR-EDT-001..008).
 *
 * A review session is per page, not per document: the user checks one page, adjusts it, moves on. The page's recipe is
 * the only thing that changes, which is what keeps this screen honest - it edits the recipe and never the pixels
 * (ARD 7.2). Two pictures are involved and they are kept apart on purpose: the **original**, which the crop editor
 * draws so the quad is always in the picture's own coordinates, and the **result**, the render, which is what the
 * filters and sliders are judged on. Cropping a render would crop a crop.
 */
data class ReviewUiState(
    val loading: Boolean = true,
    val documentId: DocumentId? = null,
    val pages: List<Page> = emptyList(),
    val currentIndex: Int = 0,
    val mode: ReviewMode = ReviewMode.RESULT,
    /** The crop being edited, which is the current page's recipe until the user lets go. */
    val quad: Quad = Quad.FULL,
    /** Where the detector finds the page in the original, for Auto and for corner snapping; null if it finds none. */
    val detectedQuad: Quad? = null,
    /** The picture the crop editor draws: always the original. */
    val originalPath: String? = null,
    val originalWidth: Int = 0,
    val originalHeight: Int = 0,
    /** The page as rendered, or null until the first render lands. */
    val resultPath: String? = null,
    /** The look the full render on screen was made with, so a late live preview does not cover it. */
    val renderedLook: Pair<FilterRef, Adjustments>? = null,
    /** The filter Auto settled on for this page, so the strip can say "Auto (B&W)"; null while the page has a chosen filter. */
    val autoChoice: String? = null,
    /** True while a render is in flight, so the screen can show progress rather than a stale image. */
    val rendering: Boolean = false,
    val messageKey: String? = null,
    /** The filter applied to the current page (FR-EDT-004). */
    val filter: FilterRef = FilterRef(),
    /** The current page's slider values (FR-EDT-005). */
    val adjustments: Adjustments = Adjustments(),
    /** What the last operation can be undone with, until the snackbar is dismissed or another operation replaces it. */
    val undo: UndoToken? = null,
    val paperSheetOpen: Boolean = false,
    /** The grade of the current page's text, when it has been read (M1 1.21-01); null until then. */
    val quality: PageQualityReport? = null,
    /** The strokes rubbed so far in the eraser, not yet applied (M1 1.19-02). */
    val eraserStrokes: List<BrushStroke> = emptyList(),
    /** How many strokes each rub or wand tap added, so taking one back takes back what one gesture made. */
    val eraserGroups: List<Int> = emptyList(),
    /** True when a tap selects a mark by its colour instead of the finger rubbing (the magic wand). */
    val wand: Boolean = false,
    /** The brush's radius in thousandths of the picture's width. */
    val brushRadius: Int = BRUSH_MEDIUM,
    /** The size of the picture the eraser draws on, which is what its strokes are measured against. */
    val resultWidth: Int = 0,
    val resultHeight: Int = 0,
    /** The strokes rubbed so far in the blur brush, not yet applied (FR-EDT-018). */
    val blurStrokes: List<BrushStroke> = emptyList(),
    /** Pixelate or blur: what the page's blur operation does to every one of its strokes (FR-EDT-018). */
    val blurMode: BlurMode = BlurMode.PIXELATE,
    /** 0 to 1: how strong the page's blur operation is (FR-EDT-018). */
    val blurStrength: Float = BlurOp.DEFAULT_STRENGTH,
    /** The document's name, as the summary page edits it; written when the pages are saved (R.11). */
    val title: String = "",
    /** The folder the document sits in, or null for the top of the library. */
    val folder: Folder? = null,
    /** Every folder, for the choice on the summary page. */
    val folders: List<Folder> = emptyList(),
    val folderSheetOpen: Boolean = false,
    /** True once the stack has been swiped past its last page: the summary (name, folder, Add a page, Save) is in front. */
    val summaryOpen: Boolean = false,
    /** True once the crop editor has looked for the page's edges, so "No edges found" is said only when it is true. */
    val edgesSearched: Boolean = false,
) {
    /** The ids of the clean-up operations the current page has on. */
    val opIds: Set<String> get() = currentPage?.recipe?.ops?.map { it.op }?.toSet().orEmpty()

    /** The current page's operations with the parameters they carry, by id. */
    val ops: Map<String, Map<String, String>>
        get() = currentPage?.recipe?.ops?.associate { it.op to it.parameters }.orEmpty()

    val isErasing: Boolean get() = mode == ReviewMode.ERASE

    val isBlurring: Boolean get() = mode == ReviewMode.BLUR

    /** True while one of the brushes (the eraser or the blur brush) is on: the page's own controls wait until it is done. */
    val isBrushing: Boolean get() = isErasing || isBlurring

    /**
     * True when the text on this page was read badly enough to suggest taking it again (M1 1.21-01): its grade is C or D and
     * the person has not dismissed the suggestion for it. A suggestion only - saving is never blocked.
     */
    val retakeSuggested: Boolean get() = quality?.retakeSuggested == true && currentPage?.qualityDismissed == false

    val currentPage: Page? get() = pages.getOrNull(currentIndex)
    val pageCount: Int get() = pages.size
    val hasPages: Boolean get() = pages.isNotEmpty()
    val isCropping: Boolean get() = mode == ReviewMode.CROP
}

sealed interface ReviewAction {
    data class SelectPage(val index: Int) : ReviewAction
    data class SetQuad(val quad: Quad) : ReviewAction

    /** Applies a filter; the page is re-rendered so the user sees the result (FR-EDT-004). */
    data class SetFilter(val filterId: String) : ReviewAction

    /** Changes the sliders. Debounced by the screen, because a drag emits a value per frame. */
    data class SetAdjustments(val adjustments: Adjustments) : ReviewAction

    /** Re-renders the current page, which is what commits a filter or slider change. */
    data object Render : ReviewAction

    /** Switches a clean-up operation (straighten the lines, remove fingers) on or off for the current page (M1 1.17). */
    data class SetOp(val opId: String, val enabled: Boolean) : ReviewAction

    /** Puts the operation [opId] on the page with [parameters], or takes it off when they are null (M1 1.19). */
    data class SetOpParameters(val opId: String, val parameters: Map<String, String>?) : ReviewAction

    data object EnterErase : ReviewAction

    /** The person does not want the "retake suggested" notice for this page again (M1 1.21-01). */
    data object DismissRetake : ReviewAction

    data class AddStroke(val stroke: BrushStroke) : ReviewAction

    data object UndoStroke : ReviewAction

    /** A tap with the magic wand at a point of the picture, in thousandths: the mark under it is selected. */
    data class Wand(val x: Int, val y: Int) : ReviewAction

    data class SetWand(val on: Boolean) : ReviewAction

    data object ClearStrokes : ReviewAction

    /** Opens the blur brush on the render; the page's blur settings are read from its operation (FR-EDT-018). */
    data object EnterBlur : ReviewAction

    data class AddBlurStroke(val stroke: BrushStroke) : ReviewAction

    data object UndoBlurStroke : ReviewAction

    data object ClearBlurStrokes : ReviewAction

    data class SetBlurMode(val mode: BlurMode) : ReviewAction

    data class SetBlurStrength(val strength: Float) : ReviewAction

    /** Keeps what was blurred: the strokes join the page's blur operation and the page is rendered again. */
    data object ApplyBlur : ReviewAction

    data object CancelBlur : ReviewAction

    data class SetBrushRadius(val radius: Int) : ReviewAction

    /** Keeps what was rubbed out: the strokes join the page's eraser operation and the page is rendered again. */
    data object ApplyErase : ReviewAction

    data object CancelErase : ReviewAction

    /** Opens the crop editor on the original. */
    data object EnterCrop : ReviewAction

    /** Keeps the crop and returns to the result. */
    data object CommitCrop : ReviewAction

    /** Leaves the crop editor without keeping what was changed in it. */
    data object CancelCrop : ReviewAction

    /** The detector's quad (Auto), the whole picture (Full), the quad the camera found (Reset). */
    data object AutoCrop : ReviewAction
    data object FullCrop : ReviewAction
    data object ResetCrop : ReviewAction
    data object ExpandCrop : ReviewAction
    data object RotateClockwise : ReviewAction
    /** Sends the current page to Trash, named [titleFormat] ("%1\$s, page %2\$d") in the Trash list (R.2, D3). */
    data class DeleteCurrent(val titleFormat: String) : ReviewAction
    data class MoveCurrent(val direction: Int) : ReviewAction
    data class SetPaper(val pageSize: PageSize) : ReviewAction
    data class ShowPaperSheet(val open: Boolean) : ReviewAction

    /** Passes the last page: the summary page comes in front (R.11). */
    data object ShowSummary : ReviewAction

    /** The name the summary page shows; it is written when the pages are saved. */
    data class SetTitle(val title: String) : ReviewAction

    data class ShowFolderSheet(val open: Boolean) : ReviewAction

    /** Moves the document into [folder], or to the top of the library when it is null. */
    data class SetFolder(val folder: FolderId?) : ReviewAction

    /** Gives every page of the document the filter and sliders on the screen now (FR-EDT-006). */
    data object ApplyLookToAll : ReviewAction

    /** Puts the page back to as captured: its crop, turn, straightening, look and clean-up, behind one undo (FR-EDT-007). */
    data object ResetPage : ReviewAction
    /** Reverses the operation [token] came from; the screen passes it back because it showed the snackbar. */
    data class Undo(val token: UndoToken) : ReviewAction
    data object DismissUndo : ReviewAction
    data object DismissMessage : ReviewAction
}

/**
 * Reviewing and cropping a document's pages.
 *
 * The crop is committed in two places, and both matter: when the user taps Done in the crop editor, and when they
 * move to another page or leave. Committing only on "done" would lose a crop if the process died, and committing on
 * every drag frame would write a recipe per touch event.
 *
 * ## Injected, with two assisted parameters (1.1-19 step 5)
 *
 * A review session is identified by *which* page of *which* document the user opened - both are route arguments, and
 * no graph can supply either - so they are `@Assisted` and travel in `CreationExtras`. `@Assisted` parameters match
 * **by name** (Metro's MEEP-1826), so the names here and in `create` must stay in step.
 */
@AssistedInject
class ReviewViewModel(
    @Assisted private val documentId: DocumentId,
    @Assisted private val startPageId: PageId?,
    private val repository: DocumentRepository,
    private val renderer: PageRenderer,
    private val operations: PageOperations,
    private val stillDetector: StillPageDetector,
    private val swatchMaker: FilterSwatches,
    private val qualities: PageQualities,
    private val trash: TrashRepository,
    private val folders: FolderRepository,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ReviewViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ReviewViewModel = create(
            documentId = extras.get(DOCUMENT_ID) ?: error("ReviewViewModel needs $DOCUMENT_ID"),
            startPageId = extras.get(START_PAGE_ID),
        )

        fun create(@Assisted documentId: DocumentId, @Assisted startPageId: PageId?): ReviewViewModel
    }

    /**
     * The route arguments' keys. `START_PAGE_ID` is `Key<PageId>` and **not** `Key<PageId?>`: a `CreationExtras` slot
     * holds a non-null value, so "no start page" is expressed by *not setting the key*.
     */
    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        val START_PAGE_ID: CreationExtras.Key<PageId> = object : CreationExtras.Key<PageId> {}

        /** Each tap of "include more" grows the crop by this fraction of the page. */
        const val EXPAND_STEP = 0.02f

        /** How many times, and how far apart, a page's grade is looked for while the pipeline is still reading it. */
        private const val QUALITY_LOOKS = 15
        private const val QUALITY_LOOK_MS = 2000L

        /** The least time between two live previews: about eight a second, which reads as following the finger. */
        private const val LIVE_PREVIEW_GAP_MS = 120L

        /** How long the document's page list must stay still before a change made elsewhere (a retake) is shown. */
        private const val PAGES_SETTLE_MS = 400L
    }

    private val state = MutableStateFlow(ReviewUiState())
    val uiState: StateFlow<ReviewUiState> = state.asStateFlow()

    /** What the sliders say now, for the live preview; conflated, so a drag yields the latest look, not a queue of them. */
    private val liveRequests = MutableStateFlow<Pair<FilterRef, Adjustments>?>(null)

    // Declared before `init`, which starts the first render at once: a property declared below it would still be unset then, and
    // its initialiser would later overwrite what the first render put in it.

    /** The render of the page on screen, if one is running; a newer request cancels it (see [renderCurrent]). */
    private var renderJob: Job? = null

    /** Counts the render requests: a render that finds the count moved on was superseded (see [renderCurrent]). */
    private var renderSerial = 0

    /** Held by the one render that may run at a time, so a cancelled render's last native pass ends before the next starts. */
    private val renderLock = Mutex()

    /** The look for the page's grade (see [watchQuality]); declared here for the same reason. */
    private var qualityJob: Job? = null

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch {
            // Pages changed from outside this screen are picked up: a retake opens the camera over the Review, and the camera
            // swaps the new page in for the old one and comes back here. Without this the Review went on showing the page
            // that had been replaced, as if the retake had done nothing. The camera adds, reorders and deletes in quick succession,
            // so the list is let settle first: rendering in between drew the old page while its files were being deleted.
            repository.observePages(documentId).map { pages -> pages.map { it.id } }.distinctUntilChanged().collectLatest { ids ->
                delay(PAGES_SETTLE_MS)
                val shown = state.value
                if (shown.loading || shown.pages.map { it.id } == ids) return@collectLatest
                reloadPages()
            }
        }
        viewModelScope.launch {
            // While a slider moves the page is filtered at a small size a few times a second (M1 1.6-08); when it settles,
            // the screen asks for the full render, which replaces the preview. A preview that lands after that is dropped.
            liveRequests.filterNotNull().conflate().collect { (filter, adjust) ->
                val page = state.value.currentPage ?: return@collect
                if (state.value.isCropping) return@collect
                // Under the same lock as a full render: the preview also renders the page at full size before it shrinks it, and
                // two of those at once is what renderLock exists to prevent (see renderCurrent).
                val path = renderLock.withLock { swatchMaker.preview(page, filter, adjust) }
                // The finger has usually moved on by the time a preview is ready; it is shown anyway, as the closest look there
                // is. Only a full render of the look now chosen outranks it.
                state.update {
                    val current = it.currentPage?.id == page.id && it.renderedLook != (it.filter to it.adjustments)
                    if (path != null && current) it.copy(resultPath = path) else it
                }
                delay(LIVE_PREVIEW_GAP_MS)
            }
        }
    }

    private suspend fun load() {
        val pages = repository.pages(documentId)
        val startIndex = startPageId?.let { id -> pages.indexOfFirst { it.id == id } } ?: 0
        val index = if (startIndex >= 0) startIndex else 0
        val document = repository.document(documentId)
        val folder = document?.folder?.let { folders.folder(it) }
        val all = folders.observeAll().first()
        state.update {
            it.copy(
                loading = false,
                documentId = documentId,
                pages = pages,
                currentIndex = index,
                title = document?.title.orEmpty(),
                folder = folder,
                folders = all,
            )
        }
        applyPage(pages.getOrNull(index), render = true)
    }

    fun onAction(action: ReviewAction) {
        // Every entry is braced because most of them need a block; see `CameraViewModel.onAction` for why the
        // consistency is worth having.
        when (action) {
            is ReviewAction.SelectPage -> {
                viewModelScope.launch {
                    // An error on the bar is about the page being left; it does not follow the person to the next one. A
                    // failed commit below is said again on the new page's bar.
                    state.update { it.copy(messageKey = null) }
                    commitCrop()
                    commitAppearance()
                    // The picture of the page being left is dropped, so the new page never shows the last page's render while it draws.
                    state.update {
                        it.copy(currentIndex = action.index, mode = ReviewMode.RESULT, summaryOpen = false, resultPath = null)
                    }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            is ReviewAction.SetQuad -> {
                state.update { it.copy(quad = action.quad) }
            }

            ReviewAction.EnterCrop -> {
                state.update { it.copy(mode = ReviewMode.CROP, edgesSearched = false) }
                viewModelScope.launch { detectOnOriginal() }
            }

            ReviewAction.ShowSummary -> {
                viewModelScope.launch {
                    commitCrop()
                    commitAppearance()
                    state.update { it.copy(summaryOpen = true, mode = ReviewMode.RESULT) }
                }
            }

            is ReviewAction.SetTitle -> {
                state.update { it.copy(title = action.title) }
            }

            is ReviewAction.ShowFolderSheet -> {
                state.update { it.copy(folderSheetOpen = action.open) }
            }

            is ReviewAction.SetFolder -> {
                viewModelScope.launch { setFolder(action.folder) }
            }

            ReviewAction.CommitCrop -> {
                viewModelScope.launch {
                    commitCrop()
                    state.update { it.copy(mode = ReviewMode.RESULT) }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            ReviewAction.CancelCrop -> {
                state.update { it.copy(mode = ReviewMode.RESULT, quad = it.currentPage?.recipe?.quad ?: Quad.FULL) }
            }

            ReviewAction.AutoCrop -> {
                val detected = state.value.detectedQuad
                if (detected != null) state.update { it.copy(quad = detected) }
            }

            ReviewAction.FullCrop -> {
                state.update { it.copy(quad = Quad.FULL) }
            }

            ReviewAction.ResetCrop -> {
                state.update { it.copy(quad = it.currentPage?.recipe?.capturedQuad ?: Quad.FULL) }
            }

            ReviewAction.ExpandCrop -> {
                state.update { it.copy(quad = CropEditor.expand(it.quad, EXPAND_STEP)) }
            }

            is ReviewAction.SetFilter -> {
                state.update { it.copy(filter = it.filter.copy(id = action.filterId)) }
            }

            is ReviewAction.SetAdjustments -> {
                state.update { it.copy(adjustments = action.adjustments) }
                liveRequests.value = state.value.filter to action.adjustments
            }

            is ReviewAction.SetOp -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    val op = if (action.enabled) cleanUpOp(action.opId) else null
                    val token = operations.setOp(page.id, action.opId, op).getOrNull() ?: return@launch
                    refreshPage(page.id)
                    state.update { it.copy(undo = token) }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            is ReviewAction.SetOpParameters -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    val op = action.parameters?.let { cleanUpSchema(action.opId)?.op(it) }
                    val token = operations.setOp(page.id, action.opId, op).getOrNull() ?: return@launch
                    refreshPage(page.id)
                    state.update { it.copy(undo = token) }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            ReviewAction.DismissRetake -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    repository.dismissQuality(page.id)
                    refreshPage(page.id)
                }
            }

            ReviewAction.EnterErase -> {
                state.update { it.withoutStrokes().copy(mode = ReviewMode.ERASE, messageKey = null) }
            }

            is ReviewAction.AddStroke -> {
                state.update {
                    it.copy(
                        eraserStrokes = it.eraserStrokes + action.stroke,
                        eraserGroups =
                            it.eraserGroups + 1,
                    )
                }
            }

            is ReviewAction.Wand -> {
                val path = state.value.resultPath ?: return
                viewModelScope.launch {
                    when (val outcome = withContext(Dispatchers.Default) { wandOutcome(path, action.x, action.y) }) {
                        is MagicWand.Outcome.Selected -> state.update {
                            it.copy(
                                eraserStrokes = it.eraserStrokes + outcome.strokes,
                                eraserGroups =
                                    it.eraserGroups + outcome.strokes.size,
                            )
                        }
                        // A tap that reaches most of the page is refused, so the person is told why rather than seeing nothing happen.
                        MagicWand.Outcome.TooMuch -> state.update { it.copy(messageKey = ERROR_WAND_TOO_MUCH) }
                        MagicWand.Outcome.NoPicture -> Unit
                    }
                }
            }

            is ReviewAction.SetWand -> {
                state.update { it.copy(wand = action.on) }
            }

            ReviewAction.UndoStroke -> {
                state.update {
                    val last = it.eraserGroups.lastOrNull() ?: 1
                    it.copy(eraserStrokes = it.eraserStrokes.dropLast(last), eraserGroups = it.eraserGroups.dropLast(1))
                }
            }

            ReviewAction.ClearStrokes -> {
                state.update { it.withoutStrokes() }
            }

            is ReviewAction.SetBrushRadius -> {
                state.update { it.copy(brushRadius = action.radius) }
            }

            ReviewAction.CancelErase -> {
                state.update { it.withoutStrokes().copy(mode = ReviewMode.RESULT) }
            }

            ReviewAction.ApplyErase -> {
                viewModelScope.launch { applyErase() }
            }

            ReviewAction.EnterBlur -> {
                state.update { current ->
                    // The page's own blur settings are the starting point, so a second visit changes what the first one made.
                    val existing = current.currentPage?.recipe?.ops?.firstOrNull { it.op == RecipeOpIds.BLUR }
                    val settled = BlurOp.SCHEMA.normalise(existing?.parameters.orEmpty())
                    current.withoutBlur().copy(
                        mode = ReviewMode.BLUR,
                        blurMode = BlurMode.fromId(settled.getValue(BlurOp.MODE)),
                        blurStrength = settled.getValue(BlurOp.STRENGTH).toFloat(),
                        messageKey = null,
                    )
                }
            }

            is ReviewAction.AddBlurStroke -> {
                state.update { it.copy(blurStrokes = it.blurStrokes + action.stroke) }
            }

            ReviewAction.UndoBlurStroke -> {
                state.update { it.copy(blurStrokes = it.blurStrokes.dropLast(1)) }
            }

            ReviewAction.ClearBlurStrokes -> {
                state.update { it.withoutBlur() }
            }

            is ReviewAction.SetBlurMode -> {
                state.update { it.copy(blurMode = action.mode) }
            }

            is ReviewAction.SetBlurStrength -> {
                state.update {
                    it.copy(blurStrength = action.strength.coerceIn(BlurOp.MIN_STRENGTH, BlurOp.MAX_STRENGTH))
                }
            }

            ReviewAction.ApplyBlur -> {
                viewModelScope.launch { applyBlur() }
            }

            ReviewAction.CancelBlur -> {
                state.update { it.withoutBlur().copy(mode = ReviewMode.RESULT, messageKey = null) }
            }

            ReviewAction.Render -> {
                viewModelScope.launch {
                    commitAppearance()
                    applyPage(state.value.currentPage, render = true)
                }
            }

            ReviewAction.RotateClockwise -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    val token = operations.rotate(page.id, ROTATE_STEP).getOrNull() ?: return@launch
                    refreshPage(page.id)
                    state.update { it.copy(undo = token) }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            is ReviewAction.DeleteCurrent -> {
                viewModelScope.launch { deleteCurrent(action.titleFormat) }
            }

            is ReviewAction.MoveCurrent -> {
                viewModelScope.launch { moveCurrent(action.direction) }
            }

            is ReviewAction.SetPaper -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    val token = operations.updateRecipe(page.id, UndoToken.Operation.CROP) {
                        it.copy(pageSize = action.pageSize)
                    }.getOrNull()
                    refreshPage(page.id)
                    state.update { it.copy(undo = token ?: it.undo, paperSheetOpen = false) }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            ReviewAction.ApplyLookToAll -> {
                viewModelScope.launch {
                    commitAppearance()
                    val token = operations.applyLook(
                        state.value.pages.map { it.id },
                        state.value.filter,
                        state.value.adjustments,
                        ops = state.value.currentPage?.recipe?.ops,
                    ).getOrNull() ?: return@launch
                    state.update { it.copy(undo = token) }
                    reloadPages()
                }
            }

            ReviewAction.ResetPage -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    // Reset as stored: the crop, turn, look and clean-up on screen are replaced by the page's own,
                    // which applyPage reads back below.
                    val token = operations.resetEdits(page.id).getOrNull() ?: return@launch
                    refreshPage(page.id)
                    state.update { it.copy(undo = token) }
                    applyPage(state.value.currentPage, render = true)
                }
            }

            is ReviewAction.ShowPaperSheet -> {
                state.update { it.copy(paperSheetOpen = action.open) }
            }

            is ReviewAction.Undo -> {
                viewModelScope.launch {
                    action.token.undo()
                    reloadPages()
                }
            }

            ReviewAction.DismissUndo -> {
                state.update { it.copy(undo = null) }
            }

            ReviewAction.DismissMessage -> {
                state.update { it.copy(messageKey = null) }
            }
        }
    }

    /**
     * Keeps the eraser's strokes: they join what the page's eraser operation already rubbed out, and the page is rendered again.
     *
     * A recipe entry holds a bounded amount of text. When the joined strokes would not fit they stay on screen with a message,
     * rather than being written and then read back as nothing, which would lose every stroke the page had.
     */
    private suspend fun applyErase() {
        val page = state.value.currentPage ?: return
        val strokes = state.value.eraserStrokes
        if (strokes.isEmpty()) {
            state.update { it.withoutStrokes().copy(mode = ReviewMode.RESULT) }
            return
        }
        // What was rubbed out before stays rubbed out: the new strokes join the old.
        val earlier = page.recipe.ops.firstOrNull { it.op == RecipeOpIds.INPAINT }
        val before = earlier?.parameters?.get(InpaintOp.PATHS)
        val joined = BrushPaths.encode(BrushPaths.decode(before.orEmpty()) + strokes)
        if (joined.length > BrushPaths.MAX_LENGTH) {
            state.update { it.copy(messageKey = ERROR_BRUSH_FULL) }
            return
        }
        val op = InpaintOp.SCHEMA.op(mapOf(InpaintOp.PATHS to joined))
        val token = operations.setOp(page.id, RecipeOpIds.INPAINT, op).getOrNull()
        if (token == null) {
            state.update { it.copy(messageKey = "error_recipe_write") }
            return
        }
        state.update { it.withoutStrokes().copy(mode = ReviewMode.RESULT) }
        refreshPage(page.id)
        state.update { it.copy(undo = token) }
        applyPage(state.value.currentPage, render = true)
    }

    /**
     * Keeps the blur brush's strokes: they join the page's blur operation, which takes the mode and the strength on screen
     * for every stroke it holds. The length check and the failure path are [applyErase]'s: strokes stay on screen if not kept.
     */
    private suspend fun applyBlur() {
        val page = state.value.currentPage ?: return
        val pending = state.value
        if (pending.blurStrokes.isEmpty()) {
            state.update { it.withoutBlur().copy(mode = ReviewMode.RESULT) }
            return
        }
        val earlier = page.recipe.ops.firstOrNull { it.op == RecipeOpIds.BLUR }?.parameters?.get(BlurOp.PATHS)
        val joined = BrushPaths.encode(BrushPaths.decode(earlier.orEmpty()) + pending.blurStrokes)
        if (joined.length > BrushPaths.MAX_LENGTH) {
            state.update { it.copy(messageKey = ERROR_BRUSH_FULL) }
            return
        }
        val op = BlurOp.SCHEMA.op(
            mapOf(
                BlurOp.PATHS to joined,
                BlurOp.MODE to pending.blurMode.id,
                BlurOp.STRENGTH to pending.blurStrength.toString(),
            ),
        )
        val token = operations.setOp(page.id, RecipeOpIds.BLUR, op).getOrNull()
        if (token == null) {
            state.update { it.copy(messageKey = "error_recipe_write") }
            return
        }
        state.update { it.withoutBlur().copy(mode = ReviewMode.RESULT) }
        refreshPage(page.id)
        state.update { it.copy(undo = token) }
        applyPage(state.value.currentPage, render = true)
    }

    /** Runs the detector on the original so Auto and corner snapping have something to offer. */
    private suspend fun detectOnOriginal() {
        val path = state.value.originalPath ?: return
        val detection = stillDetector.detect(path)
        state.update { it.copy(detectedQuad = detection?.quad, edgesSearched = true) }
    }

    /** Moves the document into [folder] (or to the top of the library); the summary's folder row shows the new place. */
    private suspend fun setFolder(folder: FolderId?) {
        if (!repository.moveToFolder(listOf(documentId), folder).isSuccess) return
        val chosen = folder?.let { id -> state.value.folders.firstOrNull { it.id == id } }
        state.update { it.copy(folder = chosen, folderSheetOpen = false) }
    }

    /**
     * Writes the filter and the adjustments into the page's recipe.
     *
     * Separate from [commitCrop] because the two are committed at different moments: the crop when the user lets go
     * of a handle and moves on, and the appearance when they ask for a render - a slider drag emits a value per frame.
     */
    private suspend fun commitAppearance() {
        val page = state.value.currentPage ?: return
        val filter = state.value.filter
        val adjust = state.value.adjustments
        if (page.recipe.filter == filter && page.recipe.adjust == adjust) return
        // Onto the stored recipe, not this screen's copy of it: a turn still being written would otherwise be written back out.
        val token = operations.updateRecipe(page.id, UndoToken.Operation.FILTER) { it.copy(filter = filter, adjust = adjust) }
            .getOrNull()
        if (token == null) {
            state.update { it.copy(messageKey = "error_recipe_write") }
            return
        }
        refreshPage(page.id)
        // Replaces the crop's undo: that token holds the whole recipe from before the crop, so keeping it would let "Undo crop"
        // also put back the look the person has just changed. This token holds the recipe from before this write instead.
        state.update { it.copy(undo = token) }
    }

    /** Writes the crop into the page's recipe if it actually changed, and offers the undo. */
    private suspend fun commitCrop() {
        val page = state.value.currentPage ?: return
        val quad = state.value.quad
        // A page with no detected edges shows the whole picture, and its recipe holds no quad: that is no change to record.
        if ((page.recipe.quad ?: Quad.FULL) == quad) return
        val token = operations.updateRecipe(page.id, UndoToken.Operation.CROP) { it.copy(quad = quad) }.getOrNull()
        if (token == null) {
            state.update { it.copy(messageKey = "error_recipe_write") }
            return
        }
        refreshPage(page.id)
        state.update { it.copy(undo = token) }
    }

    /** Re-reads one page from the repository, so the next action sees the recipe that was written. */
    private suspend fun refreshPage(pageId: PageId) {
        val fresh = repository.page(pageId) ?: return
        state.update { current ->
            current.copy(pages = current.pages.map { if (it.id == pageId) fresh else it })
        }
    }

    /** Re-reads the document's pages. The page on screen stays on screen, or [focus] (a page just put back) is brought up. */
    private suspend fun reloadPages(focus: PageId? = null) {
        val pages = repository.pages(documentId)
        val currentId = focus ?: state.value.currentPage?.id
        val index = pages.indexOfFirst { it.id == currentId }.takeIf { it >= 0 }
            ?: state.value.currentIndex.coerceAtMost((pages.size - 1).coerceAtLeast(0))
        state.update { it.copy(pages = pages, currentIndex = index) }
        applyPage(pages.getOrNull(index), render = true)
    }

    /**
     * Points the screen at a page: the original for the crop editor, the render for the result.
     *
     * The original is always the crop editor's picture, because cropping a render would compound one crop on top of
     * another and the user would be adjusting something they had already adjusted.
     */
    private suspend fun applyPage(page: Page?, render: Boolean) {
        if (page == null) {
            renderJob?.cancel()
            state.update { it.copy(originalPath = null, resultPath = null, quad = Quad.FULL, rendering = false) }
            return
        }
        state.update {
            it.copy(
                quad = page.recipe.quad ?: Quad.FULL,
                filter = page.recipe.filter,
                adjustments = page.recipe.adjust,
                originalPath = page.originalPath,
                originalWidth = page.width,
                originalHeight = page.height,
                detectedQuad = null,
            )
        }
        if (!render) return
        renderCurrent(page)
    }

    /**
     * Renders [page] for the screen, then its grade, and returns once that is done or superseded.
     *
     * Only the newest request counts. Each tap on a switch, a chip or a clean-up tool asks for a full-size render, and each one
     * is a few passes over a page of many megapixels in native code: run side by side, three or four of them took every core of
     * a small phone and most of its memory, and the screen stopped answering touches (R.fixA1). So a new request cancels the
     * one before, which stops at its next step, and waits on [renderLock] until that step has finished; at most one render runs,
     * and a render that has been superseded never lands on screen.
     */
    private suspend fun renderCurrent(page: Page) {
        renderJob?.cancel()
        val request = ++renderSerial
        val job = viewModelScope.launch {
            renderLock.withLock {
                state.update { it.copy(rendering = true) }
                val rendered = renderer.render(page)
                // A cancel cannot stop a native pass already running; a superseded render is caught here and draws nothing.
                if (request != renderSerial) return@withLock
                state.update {
                    if (it.currentPage?.id != page.id) {
                        it.copy(rendering = false)
                    } else if (rendered.isSuccess) {
                        it.copy(
                            rendering = false,
                            // A failure of an earlier render is no longer true once this one has drawn the page.
                            messageKey = it.messageKey.takeUnless { key -> key == "error_render_failed" || key == ERROR_PAGE_TOO_LARGE },
                            resultPath = rendered.getOrNull()?.path ?: page.originalPath,
                            autoChoice = rendered.getOrNull()?.autoFilterId,
                            renderedLook = page.recipe.filter to page.recipe.adjust,
                            resultWidth = rendered.getOrNull()?.widthPx ?: page.width,
                            resultHeight = rendered.getOrNull()?.heightPx ?: page.height,
                        )
                    } else {
                        // A picture too large to draw says so: the person can then pick a smaller page, which a generic failure does not tell them.
                        val tooLarge = rendered.errorOrNull()?.messageKey == ERROR_PAGE_TOO_LARGE
                        it.copy(rendering = false, messageKey = if (tooLarge) ERROR_PAGE_TOO_LARGE else "error_render_failed")
                    }
                }
                watchQuality(page)
            }
        }
        renderJob = job
        job.join()
    }

    /**
     * Looks for the grade of [page]'s text. The pipeline reads a page after it renders, so the first look may find nothing: it
     * looks again every couple of seconds for half a minute and then leaves the page without a grade (no notice is better than a
     * wrong one).
     */
    private fun watchQuality(page: Page) {
        qualityJob?.cancel()
        state.update { it.copy(quality = null) }
        qualityJob = viewModelScope.launch {
            repeat(QUALITY_LOOKS) {
                val fresh = repository.page(page.id) ?: return@launch
                val report = qualities.of(fresh)
                if (report != null) {
                    state.update { if (it.currentPage?.id == page.id) it.copy(quality = report) else it }
                    return@launch
                }
                delay(QUALITY_LOOK_MS)
            }
        }
    }

    /**
     * The page goes to Trash at once (R.2, D3): its row is written there first, its files are kept, and only then does the page
     * leave its document. Undo puts it back from Trash at its old place, so a process death in the window leaves the page in
     * Trash, never half-deleted.
     */
    private suspend fun deleteCurrent(titleFormat: String) {
        val page = state.value.currentPage ?: return
        val documentTitle = state.value.title
        val item = trash.addPages(listOf(page)) { String.format(titleFormat, documentTitle, it.index + 1) }.firstOrNull()
        if (item == null) {
            state.update { it.copy(messageKey = "error_delete_failed") }
            return
        }
        if (operations.delete(page.id).getOrNull() == null) {
            // The page is still in its document, so taking its Trash row back loses nothing.
            trash.putBack(item.id)
            state.update { it.copy(messageKey = "error_delete_failed") }
            return
        }
        val remaining = state.value.pages.filterNot { it.id == page.id }
        val index = state.value.currentIndex.coerceAtMost((remaining.size - 1).coerceAtLeast(0))
        val token = UndoToken(UndoToken.Operation.DELETE) {
            trash.putBack(item.id)
            reloadPages(focus = page.id)
        }
        state.update {
            it.copy(
                pages = remaining,
                currentIndex = index,
                messageKey = null,
                undo = token,
                resultPath = null,
                summaryOpen = it.summaryOpen && remaining.isNotEmpty(),
            )
        }
        applyPage(remaining.getOrNull(index), render = true)
    }

    private suspend fun moveCurrent(direction: Int) {
        val page = state.value.currentPage ?: return
        val token = operations.move(documentId, page.id, direction).getOrNull() ?: return
        state.update { it.copy(undo = token) }
        reloadPages()
    }

    /** Commits on the way out, so a crop is never lost to a back press, and the name the summary shows is kept. */
    fun commitAndExit(onDone: () -> Unit) {
        viewModelScope.launch {
            commitCrop()
            commitAppearance()
            commitTitle()
            onDone()
        }
    }

    /** Writes the name the summary page shows, when the person has changed it. An empty name keeps the one the document had. */
    private suspend fun commitTitle() {
        val typed = state.value.title.trim()
        val saved = repository.document(documentId)?.title ?: return
        if (typed.isEmpty() || typed == saved) return
        repository.rename(documentId, typed)
    }
}

private const val ROTATE_STEP = 90

/** The state with one more gesture's strokes, which an undo takes back together. */
private fun ReviewUiState.withStrokes(strokes: List<BrushStroke>) =
    copy(eraserStrokes = eraserStrokes + strokes, eraserGroups = eraserGroups + strokes.size)

private fun ReviewUiState.withoutStrokes() = copy(eraserStrokes = emptyList(), eraserGroups = emptyList())

private fun ReviewUiState.withoutBlur() = copy(blurStrokes = emptyList())

/** The message key shown when the brush's strokes would not fit in the page's recipe; see [ReviewViewModel.applyErase]. */
internal const val ERROR_BRUSH_FULL = "error_brush_full"

/** The message key shown when the magic wand's tap reaches too much of the page to select, which is a tap on blank paper. */
internal const val ERROR_WAND_TOO_MUCH = "error_wand_too_much"

/** The message key for a picture too large to draw: the page renderer names it when a pass runs out of memory. */
internal const val ERROR_PAGE_TOO_LARGE = "error_page_too_large"

/**
 * What the magic wand selects at ([x], [y]) in thousandths of the rendered page at [path] (M1 1.19-02). The page is read a
 * few hundred pixels across: the wand's strokes are as coarse as its bands, so more detail would only cost memory.
 */
private fun wandOutcome(path: String, x: Int, y: Int): MagicWand.Outcome {
    // Upright, as the eraser shows it: an untouched page's picture is its original, turned by its EXIF tag.
    val bitmap = app.openscanner.core.common.UprightBitmap.decodeFile(path, maxEdge = WAND_SIDE) ?: return MagicWand.Outcome.NoPicture
    return try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        MagicWand.outcome(bitmap.width, bitmap.height, pixels, x, y)
    } finally {
        bitmap.recycle()
    }
}

/** About how many pixels across the wand reads the page. */
private const val WAND_SIDE = 600

/** The recipe entry that switches the clean-up operation [opId] on, with its standard parameters. */
private fun cleanUpOp(opId: String): RecipeOp = when (opId) {
    RecipeOpIds.DEWARP -> RecipeOp(opId, version = 1, parameters = mapOf("mode" to "auto"))
    else -> RecipeOp(opId, version = 1)
}

/** The schema of a clean-up operation the editor can put on a page, by id. */
private fun cleanUpSchema(opId: String): OpSchema? = when (opId) {
    RecipeOpIds.DEWARP -> DewarpOp.SCHEMA
    RecipeOpIds.FINGER_REMOVAL -> FingerRemovalOp.SCHEMA
    RecipeOpIds.FADED_RESTORE -> FadedRestoreOp.SCHEMA
    RecipeOpIds.COLOR_DROPOUT -> ColorDropoutOp.SCHEMA
    RecipeOpIds.GRID_REMOVAL -> GridRemovalOp.SCHEMA
    RecipeOpIds.NORMALIZE_PAGE -> NormalizePageOp.SCHEMA
    RecipeOpIds.INPAINT -> InpaintOp.SCHEMA
    RecipeOpIds.BLUR -> BlurOp.SCHEMA
    else -> null
}

/** The brush sizes the eraser offers, as thousandths of the picture's width. */
const val BRUSH_SMALL = 10
const val BRUSH_MEDIUM = 25
const val BRUSH_LARGE = 50

/** The blur strengths the editor offers, 0 to 1: light, medium and strong (FR-EDT-018). */
const val BLUR_LIGHT = 0.25f
const val BLUR_MEDIUM = 0.5f
const val BLUR_STRONG = 1f
