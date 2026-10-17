// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.SearchQuery
import app.openscanner.engine.pdf.viewer.search
import app.openscanner.engine.pdf.viewer.trimBoxOf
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * One PDF document in the viewer (M3 3.1, FR-VWR-001 to FR-VWR-004).
 *
 * The screen reports what the person does (scrolls, zooms, taps, types) and this decides what that means: where the pages are,
 * which tiles to draw, which page is being read, where a link goes, what the search found. Gestures that move the content are
 * applied here at once, so the screen only draws the state it is given.
 */
@AssistedInject
class PdfViewerViewModel(
    @Assisted private val documentId: DocumentId,
    private val library: ViewerLibrary,
    private val engine: PdfEngine,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PdfViewerViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PdfViewerViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("PdfViewerViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): PdfViewerViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** How long a search waits after the last keystroke before it reads the pages. */
        const val SEARCH_DEBOUNCE_MS: Long = 250

        /** Pages whose size is read before the layout is updated, so a long document does not relayout on every page. */
        private const val SIZE_BATCH = 16

        /** How far the chrome must move before it hides or shows, in pixels: small jitters do not toggle it. */
        private const val CHROME_THRESHOLD = 24f

        /** The bounds of the memory the tiles may hold: at least 16 MB so a phone shows a page, at most 64 MB. */
        private const val MIN_TILE_BUDGET = 16L * 1024 * 1024
        private const val MAX_TILE_BUDGET = 64L * 1024 * 1024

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
    private var renderer: TileRenderer<Bitmap>? = null
    private val history = JumpHistory<ViewerPosition>()
    private val links = HashMap<Int, List<PdfLink>>()
    private val labels = HashMap<Int, String>()
    private var thumbnails: IntRange? = null
    private var searchJob: Job? = null
    private var trimJob: Job? = null
    private var chromeAccumulator = 0f

    init {
        viewModelScope.launch { open() }
    }

    fun onAction(action: PdfViewerAction) {
        when (action) {
            is PdfViewerAction.Viewport -> viewport(action.width, action.height)
            is PdfViewerAction.Moved -> moved(action.dx, action.dy)
            is PdfViewerAction.Zoom -> zoom(action.zoom, action.focusX, action.focusY)
            is PdfViewerAction.DoubleTap -> zoom(ViewerZoom.afterDoubleTap(mutable.value.zoom), action.x, action.y)
            is PdfViewerAction.Tap -> viewModelScope.launch { tap(action.x, action.y) }
            is PdfViewerAction.GoTo -> jump(action.page, action.fraction, record = true)
            is PdfViewerAction.GoToText -> viewModelScope.launch { goToText(action.text) }
            is PdfViewerAction.OutlineItem -> outlineItem(action.item)
            is PdfViewerAction.ViewMode -> viewMode(action.mode)
            is PdfViewerAction.ShowPanel -> mutable.update { it.copy(panel = action.panel, goToMissing = false) }
            is PdfViewerAction.ThumbnailsVisible -> {
                thumbnails = action.first..action.last
                refreshTiles()
            }
            PdfViewerAction.Back -> stepHistory(back = true)
            PdfViewerAction.Forward -> stepHistory(back = false)
            is PdfViewerAction.Search -> toggleSearch(action.open)
            is PdfViewerAction.SearchText -> updateSearch { it.copy(query = action.text) }
            is PdfViewerAction.SearchOption -> updateSearch {
                it.copy(caseSensitive = action.caseSensitive, wholeWord = action.wholeWord)
            }
            is PdfViewerAction.SearchStep -> stepSearch(action.delta)
            PdfViewerAction.ExternalLinkClosed -> mutable.update { it.copy(externalLink = null) }
            is PdfViewerAction.LayerVisible -> layerVisible(action.index, action.visible)
            is PdfViewerAction.SafeMode -> mutable.update { it.copy(safeMode = action.enabled) }
            is PdfViewerAction.TrimMargins -> trimMargins(action.on)
        }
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
        viewModelScope.launch { library.setTrimMargins(documentId, on) }
        renderer?.invalidate()
        relayout()
        if (on) computeTrimBoxes()
    }

    /** Finds the content box of every page, then lays the pages out at them. A page with no box is laid out whole. */
    private fun computeTrimBoxes() {
        val doc = document ?: return
        trimJob?.cancel()
        trimJob = viewModelScope.launch {
            val boxes = HashMap<Int, PdfRect>()
            for (page in 0 until doc.pageCount) {
                doc.trimBoxOf(page)?.let { boxes[page] = it }
            }
            mutable.update { it.copy(trimBoxes = boxes) }
            renderer?.invalidate()
            relayout()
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
            renderer?.invalidate()
            val layers = runCatching { advanced.layers() }.getOrDefault(mutable.value.layers)
            mutable.update { it.copy(layers = layers) }
            refreshTiles()
        }
    }

    public override fun onCleared() {
        renderer?.close()
        renderer = null
        val closing = document
        document = null
        // The ViewModel's scope is already cancelled here; the document still has to be released.
        if (closing != null) viewModelScope.launch(NonCancellable) { closing.close() }
        super.onCleared()
    }

    private suspend fun open() {
        val title = library.title(documentId).orEmpty()
        mutable.update { it.copy(title = title) }
        val file = library.pdfFile(documentId)
        if (file == null) {
            mutable.update { it.copy(loading = false, failure = ViewerFailure.NOT_FOUND) }
            return
        }
        val opened = try {
            engine.open(file)
        } catch (refused: PdfOpenException) {
            val failure = when (refused.reason) {
                PdfOpenFailure.PASSWORD_REQUIRED -> ViewerFailure.PASSWORD
                PdfOpenFailure.UNREADABLE -> ViewerFailure.UNREADABLE
                PdfOpenFailure.NO_PAGES -> ViewerFailure.NO_PAGES
            }
            mutable.update { it.copy(loading = false, failure = failure) }
            return
        }
        document = opened
        renderer = TileRenderer(
            document = opened,
            scope = viewModelScope,
            sizeOf = { sizeOf(it) },
            budgetBytes = tileBudget,
            sizeOfImage = { it.allocationByteCount.toLong() },
            toImage = { tile -> withContext(Dispatchers.Default) { bitmapOf(tile) } },
            onImagesChanged = { images -> mutableImages.value = images },
            onFinished = { refreshTiles() },
            originOf = { page -> mutable.value.cropOf(page) },
        )
        val mode = library.viewMode(documentId)
        val trim = runCatching { library.trimMargins(documentId) }.getOrDefault(false)
        mutable.update { it.copy(loading = false, pageCount = opened.pageCount, viewMode = mode, trimMargins = trim) }
        if (trim) computeTrimBoxes()
        // Sizes, outline and labels are read in their own coroutines: the outline and the first labels are not held up by a long
        // document's page sizes, and the screen is usable as soon as the first page can be laid out.
        viewModelScope.launch { readSizes(opened) }
        viewModelScope.launch {
            val outline = runCatching { opened.outline() }.getOrDefault(emptyList())
            mutable.update { it.copy(outline = outline) }
        }
        viewModelScope.launch {
            val layers = (opened as? PdfAdvancedDocument)?.let { runCatching { it.layers() }.getOrNull() }.orEmpty()
            mutable.update { it.copy(layers = layers) }
        }
        labelChanged(mutable.value.currentPage)
    }

    /** Reads every page's size, in batches, so the layout catches up with the pages as they are read. */
    private suspend fun readSizes(opened: PdfDocument) {
        val batch = HashMap<Int, PdfSize>()
        for (page in 0 until opened.pageCount) {
            batch[page] = runCatching { opened.pageSize(page) }.getOrDefault(FALLBACK_SIZE)
            if (batch.size == SIZE_BATCH || page == opened.pageCount - 1) {
                val done = HashMap(batch)
                batch.clear()
                mutable.update { it.copy(sizes = it.sizes + done) }
                relayout()
            }
        }
    }

    private fun viewport(width: Float, height: Float) {
        mutable.update { it.copy(viewportWidth = width, viewportHeight = height) }
        relayout()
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
        val scroll = ViewerZoom.keepFocus(s.scroll, focusX, focusY, from = s.zoom, to = zoom)
        mutable.update { it.copy(zoom = zoom, scroll = scroll) }
        relayout()
    }

    /**
     * Lays the pages out for the current viewport, zoom and sizes; keeps the scroll inside them; works out the page being
     * read; and asks for the tiles the viewport needs.
     */
    private fun relayout() {
        val s = mutable.value
        if (s.pageCount == 0 || s.viewportWidth <= 0f) return
        val layout = ViewerLayout.build(
            mode = s.viewMode,
            pageCount = s.pageCount,
            sizeOf = { s.layoutSize(it) },
            viewportWidth = s.viewportWidth,
            viewportHeight = s.viewportHeight,
            zoom = s.zoom,
        )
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

    private fun sizeOf(page: Int): PdfSize = mutable.value.let { s -> s.layoutSize(page) ?: s.layoutSize(0) ?: FALLBACK_SIZE }

    private fun currentPosition(): ViewerPosition? {
        val s = mutable.value
        val layout = s.layout ?: return null
        return layout.positionOf(s.scroll, s.viewportWidth, s.viewportHeight)
    }

    /** Goes to [page], [fraction] of the way down it. [record] keeps the place left, so Back can return to it. */
    private fun jump(page: Int, fraction: Float, record: Boolean) {
        val s = mutable.value
        val layout = s.layout ?: return
        if (page !in 0 until s.pageCount) return
        if (record) currentPosition()?.let { history.record(it) }
        val scroll = layout.scrollTo(page, fraction, s.viewportWidth, s.viewportHeight)
        mutable.update { it.copy(scroll = scroll) }
        relayout()
    }

    private fun stepHistory(back: Boolean) {
        val current = currentPosition() ?: return
        val target = (if (back) history.back(current) else history.forward(current)) ?: return
        jump(target.page, target.fraction, record = false)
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
        viewModelScope.launch { library.setViewMode(documentId, mode) }
        relayout()
        // The person stays on the page they were reading when the layout changes under them.
        here?.let { jump(it.page, it.fraction, record = false) }
    }

    /** A tap: follows the link under it, or shows and hides the chrome when there is none. */
    private suspend fun tap(x: Float, y: Float) {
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
        val read = runCatching { document?.links(page) }.getOrNull() ?: return emptyList()
        links[page] = read
        return read
    }

    private fun prefetchLinks(page: Int) {
        viewModelScope.launch { linksOf(page) }
    }

    private suspend fun labelOf(page: Int): String {
        labels[page]?.let { return it }
        val label = runCatching { document?.pageLabel(page) }.getOrNull().orEmpty()
        labels[page] = label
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
        mutable.update { it.copy(search = it.search.copy(hits = emptyList(), active = -1, running = true)) }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val doc = document ?: return@launch
            val options = SearchQuery(query.query, caseSensitive = query.caseSensitive, wholeWord = query.wholeWord)
            doc.search(options).collect { hit ->
                mutable.update { it.copy(search = it.search.copy(hits = it.search.hits + hit)) }
            }
            mutable.update { it.copy(search = it.search.copy(running = false)) }
        }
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
        jump(hit.page, fraction, record = true)
    }

    private fun PdfRect.contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
}

/** How much of the heap the tiles may use, as one share: an eighth. */
private const val TILE_BUDGET_SHARE = 8L

private fun bitmapOf(tile: RenderedTile): Bitmap =
    Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888).also {
        it.copyPixelsFromBuffer(ByteBuffer.wrap(tile.rgba))
    }

