// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.EngineMemory
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.pdf.FallbackPdfDocument
import app.openscanner.core.domain.pdf.GarbledPageFallback
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.annot.FdfCodec
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.XfdfCodec
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormDocument
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.PdfTextMatcher
import app.openscanner.engine.pdf.viewer.PdfTextRange
import app.openscanner.engine.pdf.viewer.PdfTextSelection
import app.openscanner.engine.pdf.viewer.RegexQuery
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.SearchHit
import app.openscanner.engine.pdf.viewer.SearchQuery
import app.openscanner.engine.pdf.viewer.TileRequest
import app.openscanner.engine.pdf.viewer.searchRegex
import app.openscanner.engine.pdf.viewer.trimBoxOf
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * One PDF on the viewer (M3 3.1, FR-VWR-001 to FR-VWR-004; M3 3.2, FR-VWR-005 to FR-VWR-008).
 *
 * The screen reports what the person does (scrolls, zooms, taps, types, selects) and this decides what that means: where the pages
 * are, which tiles to draw, which page is being read, where a link goes, what the search found, what is selected, how the page is
 * coloured, and where the reading resumes. Gestures that move the content are applied here at once, so the screen only draws the
 * state it is given.
 */
@AssistedInject
class PdfViewerViewModel(
    @Assisted private val source: ViewerSource,
    private val library: ViewerLibrary,
    private val externals: ExternalPdfs,
    private val engine: PdfEngine,
    private val fallback: GarbledPageFallback,
    private val fills: FillSignLibrary,
    private val dispatchers: AppDispatchers,
    private val recovery: AnnotationRecovery,
) : ViewModel(), EngineMemory.Releasable {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PdfViewerViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PdfViewerViewModel =
            create(extras.get(SOURCE) ?: error("PdfViewerViewModel needs $SOURCE"))

        fun create(@Assisted source: ViewerSource): PdfViewerViewModel
    }

    companion object {
        val SOURCE: CreationExtras.Key<ViewerSource> = object : CreationExtras.Key<ViewerSource> {}

        /** The version the annotation save keeps first is recorded under this tool name (FR-LIB-012). */
        const val ANNOTATE_SNAPSHOT_TOOL: String = "annotate-save"

        /** How long a search waits after the last keystroke before it reads the pages. */
        const val SEARCH_DEBOUNCE_MS: Long = 250

        /** How long the place is left alone before it is saved: a fling saves once, when it has stopped. */
        const val SAVE_DEBOUNCE_MS: Long = 800

        /** Pages whose size is read before the layout is updated, so a long document does not relayout on every page. */
        private const val SIZE_BATCH = 16

        /** Trim boxes published together as the pages are scanned for them (R07b-011). */
        private const val TRIM_BATCH = 16

        /** Search hits published to the screen together: a long search with many hits does not copy its list for every hit. */
        private const val SEARCH_BATCH = 32

        /** How far the chrome must move before it hides or shows, in pixels: small jitters do not toggle it. */
        private const val CHROME_THRESHOLD = 24f

        /** The bounds of the memory the tiles may hold: at least 16 MB so a phone shows a page, at most 64 MB. */
        private const val MIN_TILE_BUDGET = 16L * 1024 * 1024
        private const val MAX_TILE_BUDGET = 64L * 1024 * 1024

        /**
         * How many pages' text is kept for search, selection and pictures. A search reads every page on each query, so the cache
         * has to hold a typical document for a repeat query to read nothing; a page's text is a few kilobytes to a few hundred.
         */
        private const val TEXT_CACHE = 96

        /** How many pages' links and labels are kept. Both are small, and they are read again when a page is shown after a while. */
        private const val LINK_CACHE = 256

        private val FALLBACK_SIZE = PdfSize(612f, 792f)
    }

    private val mutable = MutableStateFlow(PdfViewerState())
    val state: StateFlow<PdfViewerState> = mutable.asStateFlow()

    private val mutableImages = MutableStateFlow<Map<TileKey, Bitmap>>(emptyMap())

    /** The tiles and previews drawn so far, by tile. Replaced as a whole each time one arrives. */
    val images: StateFlow<Map<TileKey, Bitmap>> = mutableImages.asStateFlow()

    private val tileBudget: Long =
        (Runtime.getRuntime().maxMemory() / TILE_BUDGET_SHARE).coerceIn(MIN_TILE_BUDGET, MAX_TILE_BUDGET)

    private var document: PdfDocument? = null

    /** The file the document was opened from, when it is in the library: an unusable page's OCR text is read from its picture. */
    private var textFile: java.io.File? = null

    private val replacedPages = MutableStateFlow<Set<Int>>(emptySet())

    /** The pages whose text is read from OCR because their own text is unusable: the screen says so, quietly. */
    val ocrPages: StateFlow<Set<Int>> = replacedPages.asStateFlow()
    private var renderer: TileRenderer<Bitmap>? = null

    /** Annotate mode for this document, or null when the document cannot be annotated (M3 3.3). */
    private var annotations: AnnotateSession? = null

    /** Fill & Sign for this document, or null when the document has no form or cannot be written back (M4 4.1). */
    private var fillSession: FillSignSession? = null

    /** Fill & Sign asked for before the document was open (the Fill and sign tool), applied when the session starts. */
    private var fillWanted = false

    /** The region the loupe is drawing; cancelled when a newer region is asked for or the loupe goes (FR-FRM-002). */
    private var loupeJob: Job? = null
    private val history = JumpHistory<ViewerPosition>()
    private val links = boundedCache<Int, List<PdfLink>>(LINK_CACHE)
    private val labels = boundedCache<Int, String>(LINK_CACHE)

    /**
     * Serialises opening and reopening the document: a reopen that comes while the first open is still reading would otherwise
     * adopt a second document over the first, and both would stay open.
     */
    private val opening = Mutex()

    /**
     * The text of recently used pages, for search, selection and the pictures a night theme keeps. Least recently used dropped
     * first. Only the main thread reads or writes it.
     */
    private val texts = boundedCache<Int, PdfPageText>(TEXT_CACHE)

    /**
     * Registered so a memory trim reaches the text, link and label caches as it reaches the tiles: they are read again when they are
     * needed, so they are let go first when the system is short of memory (A7a-002).
     */
    private val memory: EngineMemory.Registration = EngineMemory.register(this)
    private var thumbnails: IntRange? = null
    private var searchJob: Job? = null
    private var trimJob: Job? = null

    /** How many pages from the start have their trim box decided by the current trim (R07b-011). */
    private var trimScanned = 0
    private var saveJob: Job? = null
    /** Copies the annotate session's state into the screen's state; cancelled when the session is dropped. */
    private var annotateJob: Job? = null

    /** The per-document reads and the Fill & Sign state copy, held so a reopen can cancel them before the old document closes. */
    private var sizesJob: Job? = null
    private var outlineJob: Job? = null
    private var layersJob: Job? = null
    private var signedJob: Job? = null
    private var fillJob: Job? = null
    private var chromeAccumulator = 0f

    /** The place a library document was left at, waiting until every page is sized so it can be put back exactly. */
    private var pendingPosition: PdfReadingPosition? = null

    /** The layout last built, with the inputs it was built from. See [relayout]. */
    private var layoutCache: Pair<LayoutInputs, ViewerLayout>? = null

    /** Everything a layout is built from. Compared by value; the maps are replaced, not changed, when they change. */
    private data class LayoutInputs(
        val mode: PdfViewMode,
        val coverAlone: Boolean,
        val pageCount: Int,
        val viewportWidth: Float,
        val viewportHeight: Float,
        val zoom: Float,
        val sizes: Map<Int, PdfSize>,
        val trimMargins: Boolean,
        val trimBoxes: Map<Int, PdfRect>,
    )

    init {
        viewModelScope.launch { opening.withLock { open() } }
        // The public suffix list is parsed before the first link is checked, not on the main thread then (R14a-020).
        viewModelScope.launch { withContext(dispatchers.default) { LinkAddress.warm() } }
        // A signature finalised over this library document replaces its file: the pages are read again from the new one (M3 3.4).
        (source as? ViewerSource.Library)?.documentId?.let { id ->
            viewModelScope.launch { library.fileChanges(id).collect { reopen() } }
        }
    }

    fun onAction(action: PdfViewerAction) {
        when (action) {
            is PdfViewerAction.Viewport -> {
                viewport(action.width, action.height)
            }

            is PdfViewerAction.Moved -> {
                moved(action.dx, action.dy)
            }

            is PdfViewerAction.Zoom -> {
                zoom(action.zoom, action.focusX, action.focusY)
            }

            is PdfViewerAction.ZoomBy -> {
                zoom(mutable.value.zoom * action.factor, action.focusX, action.focusY)
            }

            is PdfViewerAction.DoubleTap -> {
                zoom(ViewerZoom.afterDoubleTap(mutable.value.zoom), action.x, action.y)
            }

            is PdfViewerAction.FitPage -> {
                fitPage(action.on)
            }

            is PdfViewerAction.Tap -> {
                viewModelScope.launch { tap(action.x, action.y) }
            }

            is PdfViewerAction.GoTo -> {
                jump(action.page, action.fraction, record = true)
            }

            is PdfViewerAction.Scrub -> {
                scrub(action.page, action.start)
            }

            is PdfViewerAction.GoToText -> {
                viewModelScope.launch { goToText(action.text) }
            }

            is PdfViewerAction.OutlineItem -> {
                outlineItem(action.item)
            }

            is PdfViewerAction.ViewMode -> {
                viewMode(action.mode)
            }

            is PdfViewerAction.CoverAlone -> {
                coverAlone(action.on)
            }

            is PdfViewerAction.ShowPanel -> {
                showPanel(action.panel)
            }

            is PdfViewerAction.ThumbnailsVisible -> {
                thumbnails = action.first..action.last
                refreshTiles()
            }

            PdfViewerAction.Back -> {
                stepHistory(back = true)
            }

            PdfViewerAction.Forward -> {
                stepHistory(back = false)
            }

            is PdfViewerAction.Search -> {
                toggleSearch(action.open)
            }

            is PdfViewerAction.SearchText -> {
                updateSearch { it.copy(query = action.text) }
            }

            is PdfViewerAction.SearchOption -> {
                updateSearch {
                    it.copy(caseSensitive = action.caseSensitive, wholeWord = action.wholeWord)
                }
            }

            is PdfViewerAction.SearchAccents -> {
                updateSearch { it.copy(ignoreAccents = action.on) }
            }

            is PdfViewerAction.SearchStep -> {
                stepSearch(action.delta)
            }

            PdfViewerAction.ExternalLinkClosed -> {
                mutable.update { it.copy(externalLink = null) }
            }

            PdfViewerAction.DismissDiscardNotice -> {
                mutable.update { it.copy(annotationsDiscarded = false) }
            }

            PdfViewerAction.DismissSignedNotice -> {
                mutable.update { it.copy(signedSignatures = false) }
            }

            PdfViewerAction.DismissAddNotice -> {
                mutable.update { it.copy(addNotice = null) }
            }

            PdfViewerAction.RestoreUnsaved -> {
                restoreUnsaved()
            }

            PdfViewerAction.DiscardUnsaved -> {
                discardUnsaved()
            }

            is PdfViewerAction.LayerVisible -> {
                layerVisible(action.index, action.visible)
            }

            is PdfViewerAction.SafeMode -> {
                mutable.update { it.copy(safeMode = action.enabled) }
            }

            is PdfViewerAction.TrimMargins -> {
                trimMargins(action.on)
            }

            PdfViewerAction.DocumentChanged -> {
                viewModelScope.launch { reopen() }
            }

            is PdfViewerAction.Annotate -> {
                annotate(action.action)
            }

            is PdfViewerAction.OpenProTool -> {
                openProTool(action.tool)
            }

            is PdfViewerAction.FillSign -> {
                val session = fillSession
                if (session != null) {
                    session.onAction(action.action)
                } else if (action.action is FillSignAction.Activate) {
                    // The Fill and sign tool asks for the mode as the screen opens, before the document has; the session takes the
                    // request when it starts. Dropped, the tool opened as the plain viewer and its fields took no input.
                    fillWanted = action.action.on
                }
            }

            is PdfViewerAction.LeaveFillSign -> {
                leaveFillSign(action.done)
            }

            is PdfViewerAction.FillSaveAgain -> {
                saveFillAgain(action.done)
            }

            is PdfViewerAction.LeaveFillWithoutSaving -> {
                leaveFillWithoutSaving(action.done)
            }

            is PdfViewerAction.ShowFillLeave -> {
                mutable.update { it.copy(fillLeaveOpen = action.show) }
            }

            PdfViewerAction.FillSaveOnStop -> {
                saveFillOnStop()
            }

            PdfViewerAction.DismissFillNotice -> {
                mutable.update { it.copy(fillNotice = null) }
            }

            is PdfViewerAction.Loupe -> {
                loupe(action.request)
            }

            PdfViewerAction.LoupeEnd -> {
                endLoupe()
            }

            is PdfViewerAction.SelectAt -> {
                viewModelScope.launch { selectAt(action.x, action.y) }
            }

            is PdfViewerAction.DragSelection -> {
                viewModelScope.launch { dragHandle(action.handle, action.x, action.y) }
            }

            PdfViewerAction.SelectLine -> {
                viewModelScope.launch { selectLine() }
            }

            PdfViewerAction.ClearSelection -> {
                mutable.update { it.copy(selection = null) }
            }

            is PdfViewerAction.Theme -> {
                setTheme(action.theme)
            }

            is PdfViewerAction.KeepAwake -> {
                setKeepAwake(action.on)
            }

            is PdfViewerAction.SubmitPassword -> {
                submitPassword(action.password, action.remember)
            }

            PdfViewerAction.AddToLibrary -> {
                addToLibrary()
            }

            PdfViewerAction.ForgetPassword -> {
                forgetPassword()
            }

            PdfViewerAction.AskPassword -> {
                askForPassword(refused = false)
            }
        }
    }

    /**
     * Opens [panel], or closes the open one. The thumbnails of the Pages sheet are drawn only while that sheet is open: once
     * another panel is shown, or none, they are let go, so no preview keeps being rendered behind the page being read.
     */
    private fun showPanel(panel: ViewerPanel?) {
        mutable.update { it.copy(panel = panel, goToMissing = false) }
        if (panel != ViewerPanel.THUMBNAILS && thumbnails != null) {
            thumbnails = null
            refreshTiles()
        }
    }

    /**
     * Annotate mode and the Pro tools own the pages one at a time (M4 4.4): turning annotate on closes the tool open.
     */
    private fun annotate(action: AnnotateAction) {
        if (action is AnnotateAction.Activate && action.on) mutable.update { it.copy(proTool = null) }
        annotations?.onAction(action)
    }

    /** Opens a Pro tool, which ends annotate mode first; null closes the tool open. */
    private fun openProTool(tool: ViewerProTool?) {
        if (tool != null && mutable.value.annotate.active) annotations?.onAction(AnnotateAction.Activate(false))
        mutable.update { it.copy(proTool = tool) }
    }

    /**
     * Turns trim margins on or off. On, the content box of each page is found from the document, and every page is laid out and
     * drawn at that box; the tiles drawn before are dropped, because they show the whole sheet. The choice is remembered.
     */
    private fun trimMargins(on: Boolean) {
        if (on == mutable.value.trimMargins) return
        trimJob?.cancel()
        trimJob = null
        mutable.update { it.copy(trimMargins = on, trimBoxes = if (on) it.trimBoxes else emptyMap()) }
        // Only a library document keeps its view; an outside file is trimmed for as long as it is open.
        (source as? ViewerSource.Library)?.let { s -> viewModelScope.launch { library.setTrimMargins(s.documentId, on) } }
        renderer?.reset()
        relayout()
        if (on) computeTrimBoxes()
    }

    /** Finds the content box of every page, then lays the pages out at them. A page with no box is laid out whole. */
    private fun computeTrimBoxes() {
        val doc = document ?: return
        trimJob?.cancel()
        trimScanned = 0
        trimJob = viewModelScope.launch {
            val boxes = HashMap<Int, PdfRect>()
            for (page in 0 until doc.pageCount) {
                // A box found by a trim that was cancelled is not published: the next trim finds its own. The pixel scan of each
                // page runs off the main thread, so the screen keeps drawing while the boxes are found.
                ensureActive()
                withContext(dispatchers.default) { doc.trimBoxOf(page) }?.let { boxes[page] = it }
                // The boxes are published in batches as the pages are scanned, so the pages already scanned are trimmed at once and a
                // place waiting for them can be put back (R07b-011). A batch is published only when the scan is not cancelled.
                val last = page == doc.pageCount - 1
                if ((page + 1) % TRIM_BATCH == 0 || last) {
                    ensureActive()
                    trimScanned = page + 1
                    mutable.update { it.copy(trimBoxes = HashMap(boxes)) }
                    renderer?.reset()
                    relayout()
                }
            }
            trimJob = null
        }
    }

    /**
     * Shows or hides a layer of the open document, then draws the pages again: the tiles drawn before the change show the old
     * layers. Nothing changes when the document is not a PDF with layers.
     */
    private fun layerVisible(index: Int, visible: Boolean) {
        val advanced = document as? PdfAdvancedDocument ?: return
        viewModelScope.launch {
            val changed = runCatching { advanced.setLayerVisible(index, visible) }.isSuccess
            if (!changed) return@launch
            renderer?.reset()
            val layers = runCatching { advanced.layers() }.getOrDefault(mutable.value.layers)
            mutable.update { it.copy(layers = layers) }
            refreshTiles()
        }
    }

    /** A memory trim: the page text, links and labels are let go at moderate pressure and above; they are read again when asked for. */
    override fun release(level: Int) {
        if (level < EngineMemory.TRIM_MODERATE) return
        texts.clear()
        links.clear()
        labels.clear()
    }

    public override fun onCleared() {
        memory.unregister()
        renderer?.close()
        renderer = null
        val closing = document
        val session = annotations
        annotations = null
        val fill = fillSession
        fillSession = null
        document = null
        // The place is saved, unsaved annotations are written, and the document released after the scope is cancelled, so all of
        // them run in a non-cancellable coroutine.
        val place = placeNow()
        viewModelScope.launch(NonCancellable) {
            // A failed save keeps the edits in the session, marked unsaved with SAVE_FAILED (AnnotateSession.finish), so nothing is dropped
            // on the first failure: the save is tried once more, since a write that failed once often lands on the second go. A failure
            // that remains cannot be shown, the screen is already gone, so it is logged. While annotate mode is on, leaving it keeps the
            // mode and offers Save again (AnnotateSession.activate). The policy for a close that still fails is the owner's (X2-008, X4-011).
            // The document is still closed below.
            if (session != null) {
                val saved = session.finish() || session.finish()
                if (!saved) keepFailedClose(session)
            }
            if (fill?.finish() == false) OsLog.e("PdfViewer", "form values were not saved when the viewer closed")
            place?.let { (id, position) -> library.savePosition(id, position) }
            closing?.close()
        }
    }

    private suspend fun open() {
        val title = when (val s = source) {
            is ViewerSource.Library -> library.title(s.documentId).orEmpty()
            is ViewerSource.External -> externals.displayName(s.uri)
        }
        mutable.update { it.copy(title = title, external = source is ViewerSource.External) }
        when (val s = source) {
            is ViewerSource.Library -> {
                if (library.pdfFile(s.documentId) == null) {
                    mutable.update { it.copy(loading = false, failure = ViewerFailure.NOT_FOUND) }
                    return
                }
                val reading = library.reading(s.documentId)
                pendingPosition = reading.position
                mutable.update { it.copy(theme = reading.theme, keepAwake = reading.keepAwake) }
            }

            is ViewerSource.External -> {
                // Recorded as soon as it is opened, so the recent list has it whether or not the password is known.
                val kept = externals.keepReadAccess(s.uri)
                externals.remember(s.uri, title, kept)
            }
        }
        // A remembered password is tried first, silently; one that no longer opens the file is forgotten, and the person is asked.
        val remembered = library.rememberedPassword(source.passwordKey)
        var failure = attempt(remembered)
        // Only a password the file refused is forgotten: a file that cannot be read for another reason keeps the password it was opened with.
        if (remembered != null && (failure == PdfOpenFailure.PASSWORD_REQUIRED || failure == PdfOpenFailure.WRONG_PASSWORD)) {
            library.forgetPassword(source.passwordKey)
            failure = attempt(null)
        }
        // Only a password that opened the file is still remembered; a stale one was forgotten above.
        mutable.update { it.copy(passwordRemembered = failure == null && remembered != null) }
        when (failure) {
            null -> ready()

            PdfOpenFailure.PASSWORD_REQUIRED, PdfOpenFailure.WRONG_PASSWORD -> askForPassword(
                refused =
                    failure == PdfOpenFailure.WRONG_PASSWORD,
            )

            PdfOpenFailure.UNREADABLE -> fail(if (noAccess) ViewerFailure.NO_ACCESS else ViewerFailure.UNREADABLE)

            PdfOpenFailure.NO_PAGES -> fail(ViewerFailure.NO_PAGES)

            // The parser stopped on this file in its own process (FR-SEC-013): the file is not opened, and the app is untouched.
            PdfOpenFailure.UNSAFE -> fail(ViewerFailure.UNSAFE)
        }
    }

    /** The password the document is open with (null for none), kept so a reopen after a write does not ask for it again. */
    private var openedWith: String? = null

    /** The password the document is open with, or null for none; the tools that read the same file open it with this (A7a-001). */
    val openedPassword: String? get() = openedWith

    /** True when an external file could not even be opened for reading, as opposed to read and found not to be a PDF. */
    private var noAccess = false

    /**
     * Opens the source with [password] (null for none). Null on success, with the document held and its renderer made; otherwise the
     * reason it did not open. Nothing about the screen changes here.
     */
    private suspend fun attempt(password: String?): PdfOpenFailure? {
        // Set again by this attempt only: a "no access" from an earlier file must not be reported for this one.
        noAccess = false
        val opened = try {
            when (val s = source) {
                is ViewerSource.Library -> {
                    val file = library.pdfFile(s.documentId) ?: return PdfOpenFailure.UNREADABLE
                    textFile = file
                    engine.open(PdfSource.FilePath(file), password)
                }

                is ViewerSource.External -> {
                    val handle = externals.open(s.uri) ?: return PdfOpenFailure.UNREADABLE.also { noAccess = true }
                    try {
                        engine.open(PdfSource.Descriptor(handle.fd), password)
                    } finally {
                        // The engine has its own duplicate of the descriptor, so this one is released as soon as the document is open.
                        handle.close()
                    }
                }
            }
        } catch (refused: PdfOpenException) {
            return refused.reason
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            // A failure that is not a refusal (the worker's pipe closing, an I/O error) is a file that cannot be read, not a crash.
            OsLog.w("PdfViewer", "open stopped: ${failed.javaClass.simpleName}")
            return PdfOpenFailure.UNREADABLE
        }
        adopt(opened)
        openedWith = password
        return null
    }

    private fun adopt(opened: PdfDocument) {
        document = opened
        renderer = TileRenderer(
            document = opened,
            scope = viewModelScope,
            sizeOf = { sizeOf(it) },
            budgetBytes = tileBudget,
            sizeOfImage = { it.allocationByteCount.toLong() },
            toImage = { request, tile -> themed(request, tile) },
            onImagesChanged = { images -> mutableImages.value = images },
            onFinished = { refreshTiles() },
            originOf = { page -> mutable.value.cropOf(page) },
            recycle = { it.recycle() },
        )
    }

    // Showing the document: its pages, outline, labels, and the view mode and place it was last left in.

    /**
     * True when the document has a signature field the form has signed (A12a-012). The pages are read in turn and the first signed field
     * ends the search. A page that cannot be read has no signed field here. The app does not check the signature.
     */
    private suspend fun signedSignatureIn(document: PdfDocument, forms: PdfFormDocument): Boolean {
        for (page in 0 until document.pageCount) {
            val signed = try {
                forms.fields(page).any { it.type == FormFieldType.SIGNATURE && it.signed }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                false
            }
            if (signed) return true
        }
        return false
    }

    private suspend fun ready() {
        val opened = document ?: return
        val mode = when (val s = source) {
            is ViewerSource.Library -> library.viewMode(s.documentId)
            is ViewerSource.External -> PdfViewMode.DEFAULT
        }
        val trim = when (val s = source) {
            is ViewerSource.Library -> runCatching { library.trimMargins(s.documentId) }.getOrDefault(false)
            is ViewerSource.External -> false
        }
        mutable.update {
            it.copy(
                loading = false,
                failure = null,
                passwordPrompt = null,
                pageCount = opened.pageCount,
                viewMode = mode,
                trimMargins = trim,
            )
        }
        if (trim) computeTrimBoxes()
        // Annotate mode is offered only for a document that can be written back into its own file (M3 3.3).
        if (opened is PdfAnnotationDocument && source is ViewerSource.Library) {
            val session = AnnotateSession(
                document = opened,
                scope = viewModelScope,
                pageCount = opened.pageCount,
                styles = library.annotationStyles(),
                onStylesChanged = { styles -> viewModelScope.launch { library.saveAnnotationStyles(styles) } },
                onPageWritten = { page ->
                    renderer?.forgetPage(page)
                    refreshTiles()
                },
                snapshot = { library.snapshotBeforeChange(source.documentId, ANNOTATE_SNAPSHOT_TOOL) },
                pageHeightOf = { sizeOf(it).height },
                keepUnsaved = { unsaved -> keepCopy(unsaved) },
                forgetUnsaved = { forgetCopy() },
            )
            annotations = session
            annotateJob?.cancel()
            annotateJob = viewModelScope.launch {
                session.state.collect { ui -> mutable.update { it.copy(annotate = ui) } }
            }
            // Annotations kept by an earlier session are offered back, if the file is still the one they were made against (A7-011, A7b-014).
            val file = textFile
            val kept = recoveryKey()?.let { key ->
                file != null && withContext(dispatchers.io) { recovery.has(key, fileVersionOf(file)) }
            } == true
            if (kept) mutable.update { it.copy(unsavedRecovered = true) }
        }
        // Fill & Sign is offered for a library document with a form or annotations that can be written back into its own file (M4 4.1).
        val fillDocument = (source as? ViewerSource.Library)?.documentId
        if (opened is PdfFormDocument && opened is PdfAnnotationDocument && fillDocument != null) {
            // A session that replaces the one before it after a write keeps the mode it was in.
            val wasActive = fillSession?.state?.value?.active == true || fillWanted
            fillWanted = false
            val session = FillSignSession(
                documentId = fillDocument,
                forms = opened,
                annotations = opened,
                pages = opened,
                library = fills,
                scope = viewModelScope,
                active = wasActive,
                onPageWritten = { page ->
                    renderer?.forgetPage(page)
                    refreshTiles()
                },
                // A flatten the file refused: the document holds the baked pages, so it is read again from the file (R07b-013).
                onFlattenRefused = {
                    mutable.update { it.copy(fillNotice = FillNotice.FLATTEN_REFUSED) }
                    viewModelScope.launch { reopen() }
                },
            )
            fillSession = session
            session.start()
            fillJob?.cancel()
            fillJob = viewModelScope.launch { session.state.collect { ui -> mutable.update { it.copy(fill = ui) } } }
        }
        // Sizes, outline and labels are read in their own coroutines: the outline and the first labels are not held up by a long
        // document's page sizes, and the screen is usable as soon as the first page can be laid out.
        sizesJob = viewModelScope.launch { readSizes(opened) }
        outlineJob = viewModelScope.launch {
            val outline = runCatching { opened.outline() }.getOrDefault(emptyList())
            // A reopen cancels this read; its answer is for the document it was asked of, so it is not shown on the next one.
            ensureActive()
            mutable.update { it.copy(outline = outline) }
        }
        layersJob = viewModelScope.launch {
            val layers = (opened as? PdfAdvancedDocument)?.let { runCatching { it.layers() }.getOrNull() }.orEmpty()
            ensureActive()
            mutable.update { it.copy(layers = layers) }
        }
        // A signature the file already carries is not checked by the app, and the screen says so (A12a-012). The pages are read in the
        // background, so the document is usable while they are.
        signedJob?.cancel()
        signedJob = viewModelScope.launch {
            val forms = opened as? PdfFormDocument
            val signed = forms != null && signedSignatureIn(opened, forms)
            ensureActive()
            mutable.update { it.copy(signedSignatures = signed) }
        }
        labelChanged(mutable.value.currentPage)
        // A search that was asked for while the document was closing, or that a reopen stopped, runs again on this document.
        if (mutable.value.search.open) startSearch()
    }

    /**
     * Closes the document it has open and reads the file again, for when the file was replaced under it (M3 3.4). The person's place
     * and zoom stay where they were; the pages, their sizes and the tiles drawn from the old file are dropped. The file is opened with
     * the password it already opened with, so a protected PDF does not ask again; only if that no longer works does the normal open
     * (which asks) run.
     */
    private suspend fun reopen() = opening.withLock { reopenWhileLocked() }

    private suspend fun reopenWhileLocked() {
        val closing = document
        document = null
        renderer?.close()
        renderer = null
        // The reads of the old document are stopped first: a size or an outline read after the close would fail, and the failure
        // would be taken for a page of the new document.
        sizesJob?.cancel()
        outlineJob?.cancel()
        layersJob?.cancel()
        signedJob?.cancel()
        fillJob?.cancel()
        trimJob?.cancel()
        loupeJob?.cancel()
        loupeJob = null
        searchJob?.cancel()
        searchJob = null
        // The annotation session is dropped without saving: its document's path now names the file that was replaced, and a save
        // from the old document would append to it. Unsaved annotations go with the old copy, and the person is told so.
        val discarded = annotations?.state?.value?.unsaved == true
        annotateJob?.cancel()
        annotateJob = null
        annotations = null
        // The Fill & Sign session is dropped without saving, as the annotation session is: the file changed, so the document held here is
        // not the file any more, and saving it would put the old pages back over the new file. Unsaved work is said to be discarded.
        // The session stays in place until the new one replaces it, so the mode it was in carries over.
        val unsavedFill = withContext(NonCancellable) {
            val dropped = fillSession?.abandon() == true
            closing?.close()
            dropped
        }
        mutableImages.value = emptyMap()
        links.clear()
        labels.clear()
        texts.clear()
        thumbnails = null
        mutable.update {
            it.copy(
                loading = true,
                failure = null,
                passwordPrompt = null,
                sizes = emptyMap(),
                layout = null,
                outline = null,
                pageCount = 0,
                annotate = AnnotateUi(),
                pageText = emptyMap(),
                annotationsDiscarded = it.annotationsDiscarded || discarded || unsavedFill,
            )
        }
        if (attempt(openedWith) == null) ready() else open()
    }

    private fun askForPassword(refused: Boolean) {
        mutable.update {
            it.copy(loading = false, failure = ViewerFailure.PASSWORD, passwordPrompt = PasswordPrompt(refused = refused))
        }
    }

    private fun fail(failure: ViewerFailure) {
        mutable.update { it.copy(loading = false, failure = failure, passwordPrompt = null) }
    }

    /** The password the person typed: the document opens with it, or the question is asked again. Remembered only when asked to be. */
    private fun submitPassword(password: String, remember: Boolean) {
        if (password.isEmpty() || document != null) return
        viewModelScope.launch {
            opening.withLock {
                when (val failure = attempt(password)) {
                    null -> {
                        if (remember) {
                            library.rememberPassword(source.passwordKey, password)
                            mutable.update { it.copy(passwordRemembered = true) }
                        }
                        ready()
                    }

                    PdfOpenFailure.PASSWORD_REQUIRED, PdfOpenFailure.WRONG_PASSWORD -> {
                        askForPassword(refused = true)
                    }

                    // A file whose read permission has gone is named so, as the first attempt names it; "not a PDF" would be wrong.
                    PdfOpenFailure.UNREADABLE -> {
                        fail(if (noAccess) ViewerFailure.NO_ACCESS else ViewerFailure.UNREADABLE)
                    }

                    PdfOpenFailure.NO_PAGES -> {
                        fail(ViewerFailure.NO_PAGES)
                    }

                    PdfOpenFailure.UNSAFE -> {
                        fail(ViewerFailure.UNSAFE)
                    }
                }
            }
        }
    }

    /** Forgets the password remembered for this file. The next visit asks for it again. */
    private fun forgetPassword() {
        mutable.update { it.copy(passwordRemembered = false) }
        viewModelScope.launch { library.forgetPassword(source.passwordKey) }
    }

    /** Queues an outside file to be copied into the library; the sign that it was queued is kept on the state. */
    private fun addToLibrary() {
        val external = source as? ViewerSource.External ?: return
        viewModelScope.launch {
            // A file that did not queue says why, until the person dismisses it: a tap never does nothing (A7b-018).
            val result = externals.addToLibrary(external.uri)
            mutable.update {
                it.copy(
                    addedToLibrary = result == AddToLibraryResult.QUEUED,
                    addNotice = result.takeUnless { queued -> queued == AddToLibraryResult.QUEUED },
                )
            }
        }
    }

    /** Reads every page's size, in batches, so the layout catches up with the pages as they are read. */
    private suspend fun readSizes(opened: PdfDocument) {
        val batch = HashMap<Int, PdfSize>()
        for (page in 0 until opened.pageCount) {
            // A cancelled read stops here: a size read from a document that has been closed is not a size of the page.
            currentCoroutineContext().ensureActive()
            batch[page] = try {
                opened.pageSize(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                FALLBACK_SIZE
            }
            if (batch.size == SIZE_BATCH || page == opened.pageCount - 1) {
                val done = HashMap(batch)
                batch.clear()
                mutable.update { it.copy(sizes = it.sizes + done) }
                relayout()
            }
        }
    }

    /**
     * The area the pages are drawn in has changed size (a rotation, a split screen). The pages are rescaled to the new width, so a scroll
     * kept in content pixels would land somewhere else: the place at the middle of the old viewport is kept at the middle of the new one.
     */
    private fun viewport(width: Float, height: Float) {
        val s = mutable.value
        val resized = s.viewportWidth > 0f && s.viewportHeight > 0f && (width != s.viewportWidth || height != s.viewportHeight)
        // A place still waiting to be restored is put back by the layout that follows; it is not moved here.
        val scroll = if (resized && pendingPosition == null) centreKept(s, width, height) ?: s.scroll else s.scroll
        mutable.update { it.copy(viewportWidth = width, viewportHeight = height, scroll = scroll) }
        relayout()
    }

    /** The scroll for a viewport of [width] by [height] that keeps the place at the middle of the viewport in [s]; null with no layout. */
    private fun centreKept(s: PdfViewerState, width: Float, height: Float): Scroll? {
        val layout = s.layout ?: return null
        val point = layout.pagePointAt(s.scroll.x + s.viewportWidth / 2f, s.scroll.y + s.viewportHeight / 2f) ?: return null
        val after = layoutOf(s.copy(viewportWidth = width, viewportHeight = height))
        return after.scrollKeeping(point, width / 2f, height / 2f, width, height)
    }

    private fun moved(dx: Float, dy: Float) {
        val at = mutable.value.scroll
        mutable.update { it.copy(scroll = Scroll(at.x + dx, at.y + dy)) }
        relayout()
        chromeFor(dy)
    }

    /** Hides the chrome while the person reads down the page and shows it again when they go back up. */
    private fun chromeFor(dy: Float) {
        chromeAccumulator = if (dy * chromeAccumulator < 0f) dy else chromeAccumulator + dy
        val visible = mutable.value.chromeVisible
        when {
            visible && chromeAccumulator > CHROME_THRESHOLD -> {
                chromeAccumulator = 0f
                mutable.update { it.copy(chromeVisible = false) }
            }

            !visible && chromeAccumulator < -CHROME_THRESHOLD -> {
                chromeAccumulator = 0f
                mutable.update { it.copy(chromeVisible = true) }
            }
        }
    }

    private fun zoom(to: Float, focusX: Float, focusY: Float) {
        val s = mutable.value
        val zoom = ViewerZoom.clamp(to)
        val scroll = focusedScroll(s, zoom, focusX, focusY)
        mutable.update { it.copy(zoom = zoom, scroll = scroll, fitPage = false) }
        relayout()
    }

    /**
     * Fit page (A7a-D01): the zoom goes to the one at which the page being read is whole in the viewport, and the page's top is put at
     * the top of the viewport so the whole of it is on screen. Off goes back to fit-width. The state is set after the zoom, which clears it.
     */
    private fun fitPage(on: Boolean) {
        val s = mutable.value
        if (!on) {
            zoom(1f, s.viewportWidth / 2f, s.viewportHeight / 2f)
            return
        }
        val layout = s.layout ?: return
        val pageHeight = sizeOf(s.currentPage).height
        val target = ViewerZoom.fitPage(s.viewportHeight, pageHeight, layout.pixelsPerPoint, s.zoom) ?: return
        zoom(target, s.viewportWidth / 2f, s.viewportHeight / 2f)
        mutable.update { it.copy(fitPage = true) }
        jump(mutable.value.currentPage, 0f, record = false)
    }

    /**
     * The scroll after a zoom that keeps the content under the focus where it was. The point under the focus is held as a place on its
     * page, not as a content pixel: the gaps between pages do not scale with the zoom, so a point scaled from the top of a long
     * document drifted away from the finger. Falls back to scaling when there is no layout to read the place from.
     */
    private fun focusedScroll(s: PdfViewerState, zoom: Float, focusX: Float, focusY: Float): Scroll {
        val point = s.layout?.pagePointAt(s.scroll.x + focusX, s.scroll.y + focusY)
        if (point == null) return ViewerZoom.keepFocus(s.scroll, focusX, focusY, from = s.zoom, to = zoom)
        // The layout at the new zoom is made here and kept, so the relayout that follows reuses it.
        val after = layoutOf(s.copy(zoom = zoom))
        return after.scrollKeeping(point, focusX, focusY, s.viewportWidth, s.viewportHeight)
            ?: ViewerZoom.keepFocus(s.scroll, focusX, focusY, from = s.zoom, to = zoom)
    }

    /**
     * The layout the state describes. It is built again only when something a layout is built from has changed; a scroll or a fling
     * changes none of those, so it reuses the layout the last one built.
     */
    private fun layoutOf(s: PdfViewerState): ViewerLayout {
        val inputs = LayoutInputs(
            mode = s.viewMode,
            coverAlone = s.coverAlone,
            pageCount = s.pageCount,
            viewportWidth = s.viewportWidth,
            viewportHeight = s.viewportHeight,
            zoom = s.zoom,
            sizes = s.sizes,
            trimMargins = s.trimMargins,
            trimBoxes = s.trimBoxes,
        )
        return layoutCache?.takeIf { it.first == inputs }?.second ?: ViewerLayout.build(
            mode = s.viewMode,
            pageCount = s.pageCount,
            sizeOf = { s.layoutSize(it) },
            viewportWidth = s.viewportWidth,
            viewportHeight = s.viewportHeight,
            zoom = s.zoom,
            coverAlone = s.coverAlone,
        ).also { layoutCache = inputs to it }
    }

    /**
     * Lays the pages out for the current viewport, zoom and sizes; keeps the scroll inside them; works out the page being
     * read; and asks for the tiles the viewport needs. A place waiting to be restored is put back first, once every page is sized.
     */
    private fun relayout() {
        applyPendingPosition()
        val s = mutable.value
        if (s.pageCount == 0 || s.viewportWidth <= 0f) return
        val layout = layoutOf(s)
        val scroll = s.scroll.clamped(layout, s.viewportWidth, s.viewportHeight)
        val page = layout.positionOf(scroll, s.viewportWidth, s.viewportHeight)?.page ?: s.currentPage
        mutable.update {
            it.copy(
                layout = layout,
                scroll = scroll,
                currentPage = page,
                canGoBack = history.canGoBack,
                canGoForward = history.canGoForward,
            )
        }
        if (page != s.currentPage || s.layout == null) labelChanged(page)
        if (s.layout == null || page != s.currentPage) prefetchLinks(page)
        refreshTiles()
        readScreenText(layout, scroll)
        saveLater()
    }

    /** The pages read so far for the screen's text, so a page is read once; a page that could not be read is kept as empty. */
    private val screenTextLoading = HashSet<Int>()

    /**
     * Reads the text of the pages on the screen, for a screen reader (A7-012). A page is read when it first shows, and the text of a page
     * that has scrolled away is let go, so the map holds the screen's pages only.
     */
    private fun readScreenText(layout: ViewerLayout, scroll: Scroll) {
        val s = mutable.value
        val visible = layout.framesIn(scroll.x, scroll.y, scroll.x + s.viewportWidth, scroll.y + s.viewportHeight).map { it.page }.toSet()
        if (s.pageText.keys.any { it !in visible }) {
            mutable.update { it.copy(pageText = it.pageText.filterKeys { page -> page in visible }) }
        }
        for (page in visible) {
            if (page in s.pageText || !screenTextLoading.add(page)) continue
            val reading = document
            viewModelScope.launch {
                val text = try {
                    textOf(page)?.let { read -> String(read.codePoints, 0, read.codePoints.size) }.orEmpty()
                } finally {
                    screenTextLoading.remove(page)
                }
                // A text read from a document that a reopen has since closed is not shown for the document now open.
                if (document === reading) mutable.update { it.copy(pageText = it.pageText + (page to text)) }
            }
        }
    }

    /**
     * Puts a library document back where it was left: the zoom first, then the page at its fraction. Waits until every page has a
     * size, so the place is the same place the layout will show, and does nothing for an outside file, which has no saved place.
     */
    private fun applyPendingPosition() {
        val pending = pendingPosition ?: return
        val s = mutable.value
        if (s.pageCount == 0 || s.viewportWidth <= 0f || s.sizes.size < s.pageCount) return
        // With trim margins the pages are laid out at their content boxes, which are still being found: the place is put back once
        // they are, or the fraction would be taken on the whole sheets and the page would move when the boxes arrive.
        // The place needs the boxes of the pages ahead of it, not of the whole document: it is put back once those are scanned (R07b-011).
        if (s.trimMargins && trimScanned <= pending.page.coerceIn(0, s.pageCount - 1)) return
        pendingPosition = null
        val zoom = ViewerZoom.clamp(pending.zoom)
        val page = pending.page.coerceIn(0, s.pageCount - 1)
        val layout = ViewerLayout.build(
            mode = s.viewMode,
            pageCount = s.pageCount,
            sizeOf = { s.layoutSize(it) },
            viewportWidth = s.viewportWidth,
            viewportHeight = s.viewportHeight,
            zoom = zoom,
            coverAlone = s.coverAlone,
        )
        val scroll = layout.scrollTo(page, pending.pageFraction, s.viewportWidth, s.viewportHeight)
        mutable.update { it.copy(zoom = zoom, scroll = scroll) }
    }

    /** Asks the renderer for what the screen shows now, and the thumbnails it shows, most wanted first. */
    private fun refreshTiles() {
        val r = renderer ?: return
        val s = mutable.value
        val layout = s.layout ?: return
        val ready = r.readyKeys()
        val main = ViewerPlan.wanted(layout, { sizeOf(it) }, s.scroll, s.viewportWidth, s.viewportHeight) { it in ready }
        val thumbs = thumbnails?.let { range ->
            range.filter { it in 0 until s.pageCount }.map { page ->
                TileKey.preview(page, ViewerPlan.previewLevel(sizeOf(page), ViewerPlan.THUMBNAIL_EDGE_PX))
            }.filterNot { it in ready }
        }.orEmpty()
        r.update((main + thumbs).distinct())
    }

    /** The key the annotations of this document are kept under: the library document's id, for a document that can be annotated. */
    private fun recoveryKey(): String? = (source as? ViewerSource.Library)?.documentId?.value

    /**
     * Keeps the unsaved annotations of the open document in the app's own storage (A7-011, A7b-014), against the file as it is now. The
     * copy is not written while an offer to restore an earlier copy is waiting: that copy is the person's to decide on first.
     */
    private suspend fun keepCopy(unsaved: List<PdfAnnotation>) {
        if (mutable.value.unsavedRecovered) return
        val key = recoveryKey() ?: return
        val file = textFile ?: return
        val xfdf = try {
            withContext(dispatchers.default) { XfdfCodec.write(unsaved, ::heightOf) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.e("PdfViewer", "annotations could not be encoded for keeping")
            return
        }
        if (!withContext(dispatchers.io) { recovery.write(key, fileVersionOf(file), xfdf, KeptParts.of(unsaved)) }) {
            OsLog.e("PdfViewer", "annotations could not be kept")
        }
    }

    /**
     * Keeps the annotations a failed close could not write (A7-011). The session's copy is kept as the marks are made; this writes the
     * list once more, from what the session holds after the close failed, so the copy is current when the viewer closes.
     */
    private suspend fun keepFailedClose(session: AnnotateSession) {
        val list = try {
            session.unsavedAnnotations()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            OsLog.e("PdfViewer", "annotations could not be read after a failed save")
            return
        }
        keepCopy(list)
    }

    /**
     * Forgets the kept copy once the annotations are in the file (A7b-014). Not while an offer to restore is waiting: the copy is not
     * touched until the person chooses Restore or Discard.
     */
    private suspend fun forgetCopy() {
        if (mutable.value.unsavedRecovered) return
        val key = recoveryKey() ?: return
        withContext(dispatchers.io) { recovery.delete(key) }
    }

    /**
     * Puts the annotations kept by an earlier session back into the open document, in annotate mode, as one undoable step (A7-011).
     * They stay kept until a save writes them, because the kept copy is refreshed as they are changed (A7b-014).
     */
    private fun restoreUnsaved() {
        val session = annotations ?: return
        val key = recoveryKey() ?: return
        val file = textFile ?: return
        viewModelScope.launch {
            val xfdf = withContext(dispatchers.io) { recovery.read(key, fileVersionOf(file)) }
            mutable.update { it.copy(unsavedRecovered = false) }
            if (xfdf == null) {
                // The file changed after the copy was kept, so the copy is not put back (the same as when a file changes under the viewer).
                withContext(dispatchers.io) { recovery.delete(key) }
                mutable.update { it.copy(annotationsDiscarded = true) }
                return@launch
            }
            // The copy is parsed off the main thread: a long copy is a large XML document.
            // The pictures of stamps and the audio of voice comments are kept beside the XFDF, which cannot carry them.
            val parts = withContext(dispatchers.io) { recovery.readParts(key, fileVersionOf(file)) }
            val kept = try {
                withContext(dispatchers.default) { parts.applyTo(XfdfCodec.read(xfdf, ::heightOf)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unreadable: Exception) {
                emptyList<PdfAnnotation>()
            }
            // Nothing in the copy can be put back: the copy is no use, so it is forgotten rather than offered again.
            if (kept.isEmpty()) {
                withContext(dispatchers.io) { recovery.delete(key) }
                return@launch
            }
            // Through the same path as the annotate button, so a Pro tool that is open is closed first.
            annotate(AnnotateAction.Activate(true))
            session.onAction(AnnotateAction.RestoreKept(kept))
        }
    }

    /** Forgets the annotations kept by an earlier session, as the person chose (A7-011). */
    private fun discardUnsaved() {
        val key = recoveryKey() ?: return
        mutable.update { it.copy(unsavedRecovered = false) }
        viewModelScope.launch(dispatchers.io) { recovery.delete(key) }
    }

    /**
     * Writes every annotation of the document to [onBytes] as an XFDF or FDF file (FR-ANN-012). The annotations are read on the annotate
     * queue, and encoded off the main thread.
     */
    fun exportAnnotations(xfdf: Boolean, onBytes: (ByteArray) -> Unit) {
        val session = annotations ?: return
        session.onAction(
            AnnotateAction.Export { read ->
                viewModelScope.launch(dispatchers.default) {
                    onBytes(encodeExchange(read, xfdf))
                }
            },
        )
    }

    /**
     * Reads the annotations of an XFDF or FDF file and writes them into the document as one undoable step (FR-ANN-012). A file that
     * cannot be read adds nothing, and the person is told that no annotations were found.
     */
    fun importAnnotations(xfdf: Boolean, bytes: ByteArray) {
        val session = annotations ?: return
        viewModelScope.launch(dispatchers.default) {
            val read = try {
                if (xfdf) XfdfCodec.read(bytes.toString(Charsets.UTF_8), ::heightOf) else FdfCodec.read(bytes, ::heightOf)
            } catch (unreadable: Exception) {
                emptyList<PdfAnnotation>()
            }
            session.onAction(AnnotateAction.Import(read))
        }
    }

    /**
     * Leaves Fill & Sign: the unsaved values are written first, off the main thread. [done] is told whether they were, and the screen leaves
     * only then; a refused write keeps the screen, with the refusal on it and Save to try again (R07b-012).
     */
    private fun leaveFillSign(done: (Boolean) -> Unit) {
        viewModelScope.launch {
            // A save already refused stays on screen: a second Back asks what to do, with the sheet, rather than trying again or doing nothing.
            if (mutable.value.fillNotice == FillNotice.NOT_SAVED) {
                mutable.update { it.copy(fillLeaveOpen = true) }
                done(false)
                return@launch
            }
            val saved = withContext(dispatchers.io) { fillSession?.saveUnsaved() ?: true }
            mutable.update { it.copy(fillNotice = if (saved) null else FillNotice.NOT_SAVED) }
            done(saved)
        }
    }

    /** The sheet's Save again: the save is tried once more; the screen leaves only if it goes through, and otherwise the sheet stays (R07b-012). */
    private fun saveFillAgain(done: (Boolean) -> Unit) {
        viewModelScope.launch {
            val saved = withContext(dispatchers.io) { fillSession?.saveUnsaved() ?: true }
            mutable.update { it.copy(fillNotice = if (saved) null else FillNotice.NOT_SAVED, fillLeaveOpen = !saved) }
            done(saved)
        }
    }

    /**
     * The sheet's Leave without saving: the unsaved Fill & Sign values are dropped, and the document is closed here, once, with the
     * annotation session dropped unsaved too. The form values are already in the open document, so closing it before the screen goes is what
     * keeps them out of the file: the teardown would otherwise save the document's changes (R07b-012).
     */
    private fun leaveFillWithoutSaving(done: () -> Unit) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                fillSession?.abandon()
                annotateJob?.cancel()
                annotateJob = null
                annotations = null
                val closing = document
                document = null
                renderer?.close()
                renderer = null
                mutableImages.value = emptyMap()
                closing?.close()
            }
            mutable.update { it.copy(fillLeaveOpen = false, fillNotice = null) }
            done()
        }
    }

    /**
     * The screen stopped: the unsaved Fill & Sign values are written now. A refused write is kept as a notice, until a later write goes
     * through or the person dismisses it, so it is said again when the screen is opened (R07b-007). Not tied to the screen's lifetime.
     */
    private fun saveFillOnStop() {
        val session = fillSession ?: return
        viewModelScope.launch {
            val saved = withContext(dispatchers.io) { session.saveUnsaved() }
            mutable.update { ui ->
                when {
                    !saved -> ui.copy(fillNotice = FillNotice.NOT_SAVED)
                    ui.fillNotice == FillNotice.NOT_SAVED -> ui.copy(fillNotice = null)
                    else -> ui
                }
            }
        }
    }

    private fun heightOf(page: Int): Float = sizeOf(page).height

    private fun encodeExchange(list: List<PdfAnnotation>, xfdf: Boolean): ByteArray =
        if (xfdf) XfdfCodec.write(list, ::heightOf).toByteArray(Charsets.UTF_8) else FdfCodec.write(list, ::heightOf)

    private fun sizeOf(page: Int): PdfSize = mutable.value.let { s -> s.layoutSize(page) ?: s.layoutSize(0) ?: FALLBACK_SIZE }

    private fun currentPosition(): ViewerPosition? {
        val s = mutable.value
        val layout = s.layout ?: return null
        return layout.positionOf(s.scroll, s.viewportWidth, s.viewportHeight)
    }

    /**
     * Goes to [page], [fraction] of the way down it. [record] keeps the place left, so Back can return to it; [onePlacePerPage]
     * keeps only one of several places on the same page (a search step).
     */
    private fun jump(page: Int, fraction: Float, record: Boolean, onePlacePerPage: Boolean = false) {
        val s = mutable.value
        val layout = s.layout ?: return
        if (page !in 0 until s.pageCount) return
        if (record) {
            currentPosition()?.let { from ->
                if (onePlacePerPage) history.record(from) { top, place -> top.page == place.page } else history.record(from)
            }
        }
        val scroll = layout.scrollTo(page, fraction, s.viewportWidth, s.viewportHeight)
        mutable.update { it.copy(scroll = scroll) }
        relayout()
    }

    private fun stepHistory(back: Boolean) {
        val current = currentPosition() ?: return
        val target = (if (back) history.back(current) else history.forward(current)) ?: return
        jump(target.page, target.fraction, record = false)
    }

    /** A drag on the scrubber. Only its first report records the place it began from; the pages it passes are not recorded. */
    private fun scrub(page: Int, start: Boolean) {
        if (start) currentPosition()?.let { history.record(it) }
        jump(page, 0f, record = false)
    }

    private fun outlineItem(item: PdfOutlineItem) {
        when (val target = item.target) {
            is PdfLinkTarget.Page -> jump(target.index, 0f, record = true)
            is PdfLinkTarget.External -> mutable.update { it.copy(externalLink = target.uri) }
            null -> Unit
        }
        mutable.update { it.copy(panel = null) }
    }

    private fun viewMode(mode: PdfViewMode) {
        if (mode == mutable.value.viewMode) return
        val here = currentPosition()
        mutable.update { it.copy(viewMode = mode) }
        val saved = source as? ViewerSource.Library
        if (saved != null) viewModelScope.launch { library.setViewMode(saved.documentId, mode) }
        relayout()
        // The person stays on the page they were reading when the layout changes under them.
        here?.let { jump(it.page, it.fraction, record = false) }
    }

    /** In spread, puts the cover on its own or pairs the pages again. The page being read stays the page being read. */
    private fun coverAlone(on: Boolean) {
        if (on == mutable.value.coverAlone) return
        val here = currentPosition()
        mutable.update { it.copy(coverAlone = on) }
        relayout()
        here?.let { jump(it.page, it.fraction, record = false) }
    }

    /** A tap: clears a selection, else follows the link under it, else shows and hides the chrome. */
    private suspend fun tap(x: Float, y: Float) {
        if (mutable.value.selection != null) {
            mutable.update { it.copy(selection = null) }
            return
        }
        val s = mutable.value
        val layout = s.layout ?: return
        val contentX = x + s.scroll.x
        val contentY = y + s.scroll.y
        val frame = layout.frameAt(contentX, contentY)
        if (frame == null) {
            toggleChrome()
            return
        }
        // The link boxes are in the page's own points; a trimmed page is laid out from its crop's corner, so the crop is added back.
        val crop = s.cropOf(frame.page)
        val pointX = (contentX - frame.left) / layout.pixelsPerPoint + (crop?.left ?: 0f)
        val pointY = (contentY - frame.top) / layout.pixelsPerPoint + (crop?.top ?: 0f)
        // In safe mode a link is not followed: the tap only shows or hides the chrome, as it does on bare paper.
        val hit = if (s.safeMode) null else linksOf(frame.page).firstOrNull { it.bounds.contains(pointX, pointY) }
        when (val target = hit?.target) {
            is PdfLinkTarget.Page -> jump(target.index, 0f, record = true)
            is PdfLinkTarget.External -> mutable.update { it.copy(externalLink = target.uri) }
            null -> toggleChrome()
        }
    }

    private fun toggleChrome() {
        mutable.update { it.copy(chromeVisible = !it.chromeVisible) }
        chromeAccumulator = 0f
    }

    private suspend fun linksOf(page: Int): List<PdfLink> {
        links[page]?.let { return it }
        val reading = document ?: return emptyList()
        val read = runCatching { reading.links(page) }.getOrNull() ?: return emptyList()
        // The read may finish after a reopen has put another document in place: its answer is for the document it was asked of.
        if (document === reading) links[page] = read
        return read
    }

    private fun prefetchLinks(page: Int) {
        viewModelScope.launch { linksOf(page) }
    }

    private suspend fun labelOf(page: Int): String {
        labels[page]?.let { return it }
        val reading = document ?: return ""
        // A read that fails is not kept, so the next ask reads the label again; a cancelled read is not taken for an empty label.
        val label = try {
            reading.pageLabel(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            return ""
        }
        // A label read from a document that a reopen has since closed is not kept for the document now open.
        if (document === reading) labels[page] = label
        return label
    }

    private fun labelChanged(page: Int) {
        viewModelScope.launch {
            val label = labelOf(page)
            mutable.update { if (it.currentPage == page) it.copy(currentLabel = label) else it }
        }
    }

    /** A number, or a label as the document prints it. A number counts pages from one; a label is matched as typed. */
    private suspend fun goToText(text: String) {
        val wanted = text.trim()
        val count = mutable.value.pageCount
        if (wanted.isEmpty()) return
        val number = wanted.toIntOrNull()
        val page = when {
            number != null && number in 1..count -> number - 1
            else -> (0 until count).firstOrNull { labelOf(it).equals(wanted, ignoreCase = true) }
        }
        if (page == null) {
            mutable.update { it.copy(goToMissing = true) }
            return
        }
        mutable.update { it.copy(panel = null, goToMissing = false) }
        jump(page, 0f, record = true)
    }

    private fun toggleSearch(open: Boolean) {
        searchJob?.cancel()
        searchJob = null
        mutable.update {
            it.copy(search = if (open) it.search.copy(open = true) else SearchUi(), chromeVisible = true)
        }
        if (open) startSearch()
    }

    private fun updateSearch(change: (SearchUi) -> SearchUi) {
        mutable.update { it.copy(search = change(it.search)) }
        startSearch()
    }

    /**
     * Starts a search over the document for the current query. The previous search is cancelled first, so a query that is
     * still being typed never finishes after the one that replaced it.
     */
    private fun startSearch() {
        searchJob?.cancel()
        val query = mutable.value.search
        if (!query.open || query.query.isBlank()) {
            mutable.update { it.copy(search = it.search.copy(hits = emptyList(), active = -1, running = false)) }
            return
        }
        mutable.update {
            it.copy(search = it.search.copy(hits = emptyList(), active = -1, running = true, stopped = false))
        }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val options = SearchQuery(query.query, caseSensitive = query.caseSensitive, wholeWord = query.wholeWord)
            val matcher = PdfTextMatcher(options)
            // The hits are published in batches: adding each one to the list on the screen copies the whole list every time.
            val batch = ArrayList<SearchHit>()
            var stopped = false
            try {
                if (query.ignoreAccents) {
                    // A find that ignores accents runs as the pattern that folds them, over the same pages and the same hit shape (A7a-D03).
                    textDocument()?.let { source ->
                        source.searchRegex(accentFreeQuery(query)).flowOn(dispatchers.default).collect { hit ->
                            batch += hit
                            if (batch.size >= SEARCH_BATCH) publishHits(batch)
                        }
                    }
                } else {
                    val pages = textDocument()?.pageCount ?: 0
                    if (matcher.hasNeedle && pages > 0) {
                        for (page in 0 until pages) {
                            ensureActive()
                            val text = readText(page)
                            // The matching is the work over the page's characters, so it runs off the main thread.
                            val found = withContext(dispatchers.default) { matcher.find(text) }
                            for (match in found) batch += SearchHit(page = page, rects = match.rects, excerpt = match.excerpt)
                            if (batch.size >= SEARCH_BATCH) publishHits(batch)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                // A page that cannot be read ends the search: the hits found so far stay, and the panel says the search stopped.
                OsLog.w("PdfViewer", "search stopped: ${failed.javaClass.simpleName}")
                stopped = true
            }
            publishHits(batch)
            mutable.update { it.copy(search = it.search.copy(running = false, stopped = stopped)) }
        }
    }

    /**
     * The find that ignores accents (A7a-D03): the words as typed, quoted so no character is a pattern, folded on both sides; and between
     * word boundaries when whole word is on, which is the same test for words of letters as the plain find's.
     */
    private fun accentFreeQuery(query: SearchUi): RegexQuery {
        val words = Regex.escape(query.query.trim())
        val pattern = if (query.wholeWord) "\\b$words\\b" else words
        return RegexQuery(pattern, caseSensitive = query.caseSensitive, ignoreDiacritics = true)
    }

    /**
     * The text of [page] for a search, from the cache when it is there. Unlike [textOf], a page that cannot be read is an error,
     * so the search can say it stopped instead of skipping the page without a word.
     */
    private suspend fun readText(page: Int): PdfPageText {
        texts[page]?.let { return it }
        val read = (textDocument() ?: throw IllegalStateException("the document is closed")).pageText(page)
        texts[page] = read
        return read
    }

    /** Adds the hits in [batch] to the ones on the screen, and empties [batch]. */
    private fun publishHits(batch: MutableList<SearchHit>) {
        if (batch.isEmpty()) return
        val found = batch.toList()
        batch.clear()
        mutable.update { it.copy(search = it.search.copy(hits = it.search.hits + found)) }
    }

    /** Shows the next or previous hit. The first step goes to the first hit forwards, or the last one backwards. */
    private fun stepSearch(delta: Int) {
        val search = mutable.value.search
        val hits = search.hits
        if (hits.isEmpty()) return
        val next = when {
            search.active < 0 -> if (delta >= 0) 0 else hits.lastIndex
            else -> Math.floorMod(search.active + delta, hits.size)
        }
        mutable.update { it.copy(search = it.search.copy(active = next)) }
        val hit = hits[next]
        val rect: PdfRect = hit.rects.firstOrNull() ?: return
        val height = sizeOf(hit.page).height
        val top = rect.top - (mutable.value.cropOf(hit.page)?.top ?: 0f)
        val fraction = if (height <= 0f) 0f else (top / height).coerceIn(0f, 1f)
        jump(hit.page, fraction, record = true, onePlacePerPage = true)
    }

    // --- Text selection (M3 3.2, FR-VWR-005) -------------------------------------------------------------------------------

    /**
     * The open document as the text readers see it (search, selection, copy, pictures): a page whose own text is unusable reads its
     * OCR text instead, and [ocrPages] records it. The document itself is untouched, so drawing and annotating are unchanged.
     */
    private fun textDocument(): PdfDocument? {
        val opened = document ?: return null
        val file = textFile ?: return opened
        return FallbackPdfDocument(opened, file, fallback) { page -> replacedPages.update { it + page } }
    }

    /** The text of [page], read once and kept while it is recent; null when the page cannot be read. */
    private suspend fun textOf(page: Int): PdfPageText? {
        texts[page]?.let { return it }
        val read: PdfPageText? = try {
            textDocument()?.pageText(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            null
        }
        if (read == null) return null
        texts[page] = read
        return read
    }

    /** The page point under the screen point ([x], [y]), and the page it is on; null in the margins. */
    private fun pageHit(x: Float, y: Float): Triple<Int, Float, Float>? {
        val s = mutable.value
        val layout = s.layout ?: return null
        val contentX = x + s.scroll.x
        val contentY = y + s.scroll.y
        val frame = layout.frameAt(contentX, contentY) ?: return null
        // Text is in the page's own points; a trimmed page is laid out from its crop's corner, so the crop is added back.
        val crop = s.cropOf(frame.page)
        val pointX = (contentX - frame.left) / layout.pixelsPerPoint + (crop?.left ?: 0f)
        val pointY = (contentY - frame.top) / layout.pixelsPerPoint + (crop?.top ?: 0f)
        return Triple(frame.page, pointX, pointY)
    }

    /** A long press: selects the word under the finger, or clears the selection when there is no word there. */
    private suspend fun selectAt(x: Float, y: Float) {
        val (page, pointX, pointY) = pageHit(x, y) ?: return clearSelection()
        val text = textOf(page) ?: return clearSelection()
        val index = PdfTextSelection.nearest(text, pointX, pointY) ?: return clearSelection()
        val word = PdfTextSelection.wordAt(text, index) ?: return clearSelection()
        showSelection(page, word, text)
    }

    /** A handle dragged on the page the selection is on. Dragged past the other handle, it stops at it. */
    private suspend fun dragHandle(handle: SelectionHandle, x: Float, y: Float) {
        val current = mutable.value.selection ?: return
        val s = mutable.value
        val layout = s.layout ?: return
        val frame = layout.frameOf(current.page) ?: return
        val text = textOf(current.page) ?: return
        val contentX = x + s.scroll.x
        val contentY = y + s.scroll.y
        val crop = s.cropOf(current.page)
        val pointX = (contentX - frame.left) / layout.pixelsPerPoint + (crop?.left ?: 0f)
        val pointY = (contentY - frame.top) / layout.pixelsPerPoint + (crop?.top ?: 0f)
        val index = PdfTextSelection.nearest(text, pointX, pointY) ?: return
        val range = when (handle) {
            SelectionHandle.START -> {
                val start = PdfTextSelection.snapStart(text, index) ?: return
                PdfTextRange(min(start, current.range.end), current.range.end)
            }

            SelectionHandle.END -> {
                val end = PdfTextSelection.snapEnd(text, index) ?: return
                PdfTextRange(current.range.start, max(end, current.range.start))
            }
        }
        showSelection(current.page, range, text)
    }

    /** Selects the whole line the selection starts on. */
    private suspend fun selectLine() {
        val current = mutable.value.selection ?: return
        val text = textOf(current.page) ?: return
        val line = PdfTextSelection.lineAt(text, current.range.start) ?: return
        showSelection(current.page, line, text)
    }

    private fun showSelection(page: Int, range: PdfTextRange, text: PdfPageText) {
        val picked = PdfTextSelection.textOf(text, range)
        val selection = if (picked.isBlank()) {
            null
        } else {
            TextSelectionUi(page = page, range = range, text = picked, rects = PdfTextSelection.rectsOf(text, range))
        }
        mutable.update { it.copy(selection = selection) }
    }

    private fun clearSelection() {
        mutable.update { it.copy(selection = null) }
    }

    // --- Reading comfort (M3 3.2, FR-VWR-006) ------------------------------------------------------------------------------

    /**
     * The tile as the current theme draws it. A picture on the page is read from the engine's text once, when a theme needs it;
     * paper and sepia-free pages skip it.
     */
    private suspend fun themed(request: TileRequest, tile: RenderedTile): Bitmap {
        val theme = mutable.value.theme
        // Not on the shared CPU dispatcher: on a two-core or Lite phone it runs one job at a time, and the text reader holds it
        // for a whole page. A tile the engine had already drawn then waited there for seconds before it could be shown, and the
        // page stayed blank (round 4, FR1). Making the picture is a copy, so it goes on the I/O threads, which are never all taken.
        if (theme == PdfReadingTheme.PAPER) return withContext(dispatchers.io) { bitmapOf(tile) }
        // The picture boxes and the tile's place are in the whole page's points, so the page is the whole page, not its crop:
        // measured against the crop, a scan could be missed and a picture at the edge clipped.
        val size = mutable.value.sizes[request.page] ?: FALLBACK_SIZE
        val pictures = textOf(request.page)?.images.orEmpty()
        // The tile is drawn once, so its own bytes are recoloured: a copy of a full tile is not made for every one.
        return withContext(dispatchers.io) {
            bitmapOf(ReadingPixels.render(theme, tile, request, size.width, size.height, pictures, inPlace = true))
        }
    }

    /**
     * The loupe follows the finger at once. A region is drawn again only when the screen asks for one, and the render asked for before is
     * cancelled, so a quick drag draws the region it has now and not every one on the way. The picture keeps the last region until
     * the new one is ready.
     */
    private fun loupe(request: LoupeRequest) {
        mutable.update { it.copy(loupe = FillLoupeUi(request.screenX, request.screenY, it.loupe?.image)) }
        if (!request.render) return
        val doc = document ?: return
        loupeJob?.cancel()
        // The point is in the page's own points. A trimmed page is drawn from the corner of its content box, so the box's corner is
        // taken off the point, and the same origin is put back on the tile, as the page renderer does for its tiles.
        val crop = mutable.value.cropOf(request.page)
        val scale = LoupeRegion.renderScale(request.pixelsPerPoint)
        val region = LoupeRegion.tileFor(
            page = request.page,
            pointX = request.pageX - (crop?.left ?: 0f),
            pointY = request.pageY - (crop?.top ?: 0f),
            pixelsPerPoint = request.pixelsPerPoint,
            diameterPx = request.diameterPx,
        )
        val tileRequest = if (crop == null) {
            region
        } else {
            region.copy(
                left = region.left + floor(crop.left * scale).toInt(),
                top = region.top + floor(crop.top * scale).toInt(),
            )
        }
        loupeJob = viewModelScope.launch {
            // A render that fails (the document was closed under it) draws nothing; the loupe keeps the image it has.
            val tile: RenderedTile? = try {
                doc.renderTile(tileRequest)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                null
            }
            if (tile == null) return@launch
            val image = themed(tileRequest, tile)
            mutable.update { ui -> ui.loupe?.let { ui.copy(loupe = it.copy(image = image)) } ?: ui }
        }
    }

    /** The finger lifted or the gesture was taken: the loupe goes and its render, if any is running, stops. */
    private fun endLoupe() {
        loupeJob?.cancel()
        loupeJob = null
        mutable.update { it.copy(loupe = null) }
    }

    /** A new theme: every tile is drawn again in its colours, and the choice is kept for a library document. */
    private fun setTheme(theme: PdfReadingTheme) {
        if (theme == mutable.value.theme) return
        mutable.update { it.copy(theme = theme) }
        renderer?.reset()
        refreshTiles()
        val saved = source as? ViewerSource.Library
        if (saved != null) viewModelScope.launch { library.setTheme(saved.documentId, theme) }
    }

    private fun setKeepAwake(on: Boolean) {
        if (on == mutable.value.keepAwake) return
        mutable.update { it.copy(keepAwake = on) }
        val saved = source as? ViewerSource.Library
        if (saved != null) viewModelScope.launch { library.setKeepAwake(saved.documentId, on) }
    }

    /**
     * Saves where the person is, after a short pause, for a library document. Nothing is saved while a place is still waiting to be
     * restored, so the first layout never overwrites the place it is about to put back.
     */
    private fun saveLater() {
        val place = placeNow() ?: return
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            library.savePosition(place.first, place.second)
        }
    }

    /** The library document and the place it is now at, when there is a place to save. */
    private fun placeNow(): Pair<DocumentId, PdfReadingPosition>? {
        val saved = source as? ViewerSource.Library ?: return null
        if (pendingPosition != null) return null
        val s = mutable.value
        val layout = s.layout ?: return null
        val here = layout.positionOf(s.scroll, s.viewportWidth, s.viewportHeight) ?: return null
        return saved.documentId to PdfReadingPosition(
            page = here.page,
            pageFraction = here.fraction.coerceIn(0f, 1f),
            zoom = s.zoom,
        )
    }

    private fun PdfRect.contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
}

/** How much of the heap the tiles may use, as one share: an eighth. */
private const val TILE_BUDGET_SHARE = 8L

private fun bitmapOf(tile: RenderedTile): Bitmap =
    createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888).also {
        it.copyPixelsFromBuffer(ByteBuffer.wrap(tile.rgba))
    }
