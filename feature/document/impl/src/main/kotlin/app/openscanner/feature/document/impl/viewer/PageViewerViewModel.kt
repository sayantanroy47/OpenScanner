// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.search.FtsQuery
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.ocr.OcrEdit
import app.openscanner.engine.ocr.OcrHighlights
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRegion
import app.openscanner.engine.ocr.OcrSelection
import app.openscanner.engine.ocr.OcrText
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.PageGrading
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/** What the page viewer shows (FR-OCR-005, FR-OCR-006, M1 1.8-09..11). */
data class PageViewerState(
    val loading: Boolean = true,
    val pages: List<Page> = emptyList(),
    val index: Int = 0,
    /** The recognised text of each page that has been opened, by page; absent until the page is first shown. */
    val results: Map<PageId, OcrPageResult?> = emptyMap(),
    val selection: OcrSelection.Selection? = null,
    /** The words the search that led here matched, by page; empty when the person opened the page themselves. */
    val highlights: Map<PageId, List<OcrSelection.WordRef>> = emptyMap(),
    /** The text being edited, or null while the editor is closed. */
    val editing: String? = null,
    /** True while a page's text is being read for the first time on this screen. */
    val reading: Boolean = false,
    /** True while the screen is checking the text: the doubtful words are outlined and a tap on a word opens it (M1 1.21-02). */
    val proofreading: Boolean = false,
    /** The word being checked, or null while no word is open. */
    val checking: OcrSelection.WordRef? = null,
    /** Other readings of the word being checked: the recogniser's alternatives, then what reading it again found. */
    val candidates: List<String> = emptyList(),
    /** True while the word being checked is being read again from the page. */
    val rereading: Boolean = false,
    /** The text the last correction replaced, so the screen can offer Undo for it (R08c-013); null when there is none. */
    val undo: EditUndo? = null,
) {
    /** The words of the page on screen that the recogniser was unsure of, in reading order. */
    val doubtful: List<OcrSelection.WordRef>
        get() = result?.let { r ->
            if (r.userEdited) {
                emptyList()
            } else {
                r.lines.flatMapIndexed { l, line ->
                    line.words.mapIndexedNotNull { w, word ->
                        if (word.hasUsableBox &&
                            word.confidence < PageGrading.UNSURE
                        )
                            OcrSelection.WordRef(l, w)
                        else
                            null
                    }
                }
            }
        }.orEmpty()

    /** The word being checked, as the recogniser read it. */
    val checkingWord: OcrWord?
        get() = checking?.let { ref -> result?.lines?.getOrNull(ref.line)?.words?.getOrNull(ref.word) }

    val page: Page? get() = pages.getOrNull(index)
    val result: OcrPageResult? get() = page?.let { results[it.id] }
    val highlighted: List<OcrSelection.WordRef> get() = page?.let { highlights[it.id] }.orEmpty()
    val selectedText: String?
        get() = result?.let { r -> selection?.let { OcrSelection.textOf(r, it) } }
}

sealed interface PageViewerAction {
    data class Show(val index: Int) : PageViewerAction

    /** A long press at a point, in fractions of the page. */
    data class Press(val x: Float, val y: Float) : PageViewerAction

    /** A selection handle dragged to a point, in fractions of the page (M1 1.8-10). */
    data class DragHandle(val end: OcrSelection.End, val x: Float, val y: Float) : PageViewerAction

    data object SelectAll : PageViewerAction
    data object ClearSelection : PageViewerAction
    data object OpenEditor : PageViewerAction
    data object CloseEditor : PageViewerAction

    /** Keeps the person's corrected text, re-indexes it, and closes the editor. */
    data class SaveText(val text: String) : PageViewerAction

    /** Switches checking the text on or off (M1 1.21-02). */
    data object ToggleProofreading : PageViewerAction

    /** A tap at a point, in fractions of the page: while checking, it opens the word under it. */
    data class Tap(val x: Float, val y: Float) : PageViewerAction

    /** Opens the next doubtful word after the one open (or the first). */
    data object NextDoubtful : PageViewerAction

    data object CloseWord : PageViewerAction

    /** Reads the open word again from the page, and offers what it finds. */
    data object ReReadWord : PageViewerAction

    /** Replaces the open word with [text], re-indexes the page, and closes the word. */
    data class ApplyWord(val text: String) : PageViewerAction

    /** Runs the open word and the next one together: the recogniser put a space where there is none (M1 1.21-02). */
    data object JoinWithNext : PageViewerAction

    /** Puts back the text the last correction replaced (the Undo the screen offers after it). */
    data object UndoEdit : PageViewerAction
}

/**
 * The text a correction replaced: [before] is the page's recognised text from before it, on [page]. [serial] tells one correction from
 * the next, so the screen offers Undo once per correction.
 */
data class EditUndo(val serial: Long, val page: PageId, val before: OcrPageResult)

/**
 * The page viewer's state: a pager over a document's pages with each page's recognised text on it.
 *
 * Reading a page's text here is the same [OcrJob] the pipeline uses, which returns what is recorded when it is still
 * current and reads the page only when nothing is - so a page the pipeline has not reached yet is read on demand
 * rather than shown as empty, and a page it has reached costs a file read.
 */
@AssistedInject
class PageViewerViewModel(
    @Assisted private val documentId: DocumentId,
    @Assisted private val startPageId: PageId?,
    @Assisted private val query: String,
    private val repository: DocumentRepository,
    private val ocr: OcrJob,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PageViewerViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PageViewerViewModel = create(
            extras.get(DOCUMENT_ID) ?: error("PageViewerViewModel needs $DOCUMENT_ID"),
            extras.get(START_PAGE_ID),
            extras.get(QUERY).orEmpty(),
        )

        fun create(
            @Assisted documentId: DocumentId,
            @Assisted startPageId: PageId?,
            @Assisted query: String,
        ): PageViewerViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}
        val START_PAGE_ID: CreationExtras.Key<PageId> = object : CreationExtras.Key<PageId> {}
        val QUERY: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}

        /** How much of the page, around a doubted word, is read again: a little more than the word, as a share of the page. */
        private const val REGION_PAD = 0.006f
        private const val MAX_CANDIDATES = 5
    }

    private val terms = FtsQuery.termsOf(query)

    private val mutable = MutableStateFlow(PageViewerState())
    val state: StateFlow<PageViewerState> = mutable.asStateFlow()

    /** The reads of pages that are running now, by page, so a page swiped over twice is read once (see [startRead]). */
    private val reads = HashMap<PageId, Job>()

    /** One correction at a time: each one is computed from the text the last one stored, not from the text before it. */
    private val edits = Mutex()

    /** The number of corrections made on this screen, so each one has its own serial for [EditUndo]. */
    private var editSerial = 0L

    init {
        viewModelScope.launchSafely("PageViewerViewModel.init") {
            val pages = repository.pages(documentId)
            val start = startPageId?.let { id -> pages.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
            mutable.update { it.copy(loading = false, pages = pages, index = start) }
            startRead(start)
        }
    }

    fun onAction(action: PageViewerAction) {
        when (action) {
            is PageViewerAction.Show -> {
                // A word being checked or a text being edited belongs to the page it was opened on. The screen does not let the pages
                // turn while one is open, and this closes them too, so Use or Save can never write that page's text into the next one.
                mutable.update {
                    it.copy(
                        index = action.index,
                        selection = null,
                        checking = null,
                        candidates = emptyList(),
                        rereading = false,
                        editing = null,
                    )
                }
                cancelReadsExcept(mutable.value.page?.id)
                startRead(action.index)
            }

            is PageViewerAction.Press -> {
                mutable.update { current ->
                    val result = current.result ?: return@update current
                    current.copy(selection = OcrSelection.press(result, current.selection, action.x, action.y))
                }
            }

            is PageViewerAction.DragHandle -> {
                mutable.update { current ->
                    val result = current.result ?: return@update current
                    val moved = OcrSelection.drag(result, current.selection, action.end, action.x, action.y)
                    current.copy(selection = moved)
                }
            }

            PageViewerAction.SelectAll -> {
                mutable.update { current ->
                    val result = current.result ?: return@update current
                    current.copy(selection = OcrSelection.all(result))
                }
            }

            PageViewerAction.ClearSelection -> {
                mutable.update { it.copy(selection = null) }
            }

            PageViewerAction.OpenEditor -> {
                mutable.update { current ->
                    val result = current.result ?: return@update current
                    current.copy(editing = OcrText.of(result))
                }
            }

            PageViewerAction.CloseEditor -> {
                mutable.update { it.copy(editing = null) }
            }

            is PageViewerAction.SaveText -> {
                viewModelScope.launchSafely("PageViewerViewModel.onAction") { save(action.text) }
            }

            PageViewerAction.ToggleProofreading -> {
                mutable.update { it.copy(proofreading = !it.proofreading, checking = null, candidates = emptyList()) }
            }

            is PageViewerAction.Tap -> {
                val current = mutable.value
                val result = current.result ?: return
                if (!current.proofreading) return
                val hit = OcrSelection.wordAt(result, action.x, action.y) ?: return
                open(hit)
            }

            PageViewerAction.NextDoubtful -> {
                val current = mutable.value
                val list = current.doubtful
                if (list.isEmpty()) return
                val at = current.checking?.let { list.indexOf(it) } ?: -1
                open(list[(at + 1) % list.size])
            }

            PageViewerAction.CloseWord -> {
                mutable.update { it.copy(checking = null, candidates = emptyList(), rereading = false) }
            }

            PageViewerAction.ReReadWord -> {
                viewModelScope.launchSafely("PageViewerViewModel.onAction") { reRead() }
            }

            PageViewerAction.JoinWithNext -> {
                viewModelScope.launchSafely("PageViewerViewModel.onAction") { changeWord(OcrEdit::joinWithNext) }
            }

            is PageViewerAction.ApplyWord -> {
                viewModelScope.launchSafely("PageViewerViewModel.onAction") { applyWord(action.text) }
            }

            PageViewerAction.UndoEdit -> {
                viewModelScope.launchSafely("PageViewerViewModel.onAction") { undoEdit() }
            }
        }
    }

    /**
     * Puts back the recognised text the last correction replaced, on the page it was made on, and keeps it as the person's own
     * (the store has no other way to write a text, and a text written back is one the person chose to keep).
     */
    private suspend fun undoEdit() {
        edits.withLock {
            val undo = mutable.value.undo ?: return
            val page = mutable.value.pages.firstOrNull { it.id == undo.page } ?: return
            ocr.markEdited(page, undo.before)
            mutable.update {
                it.copy(
                    results = it.results + (page.id to undo.before),
                    highlights = it.highlights + (page.id to OcrHighlights.matching(undo.before, terms)),
                    undo = null,
                )
            }
        }
    }

    private fun open(ref: OcrSelection.WordRef) {
        mutable.update { current ->
            val word = current.result?.lines?.getOrNull(ref.line)?.words?.getOrNull(ref.word)
            current.copy(
                checking = ref,
                candidates = word?.alternatives?.filter { it != word.text }.orEmpty(),
                rereading = false,
            )
        }
    }

    /** Asks the recogniser for the part of the page the word sits on, and adds what it reads to the candidates. */
    private suspend fun reRead() {
        val current = mutable.value
        val page = current.page ?: return
        val word = current.checkingWord ?: return
        val box = word.bounds
        val pad = REGION_PAD
        val region = OcrRegion(
            (box[0] - pad).coerceAtLeast(0f),
            (box[1] - pad).coerceAtLeast(0f),
            (box[2] + pad).coerceAtMost(1f),
            (box[3] + pad).coerceAtMost(1f),
        )
        mutable.update { it.copy(rereading = true) }
        val read = ocr.readRegion(page, region).getOrNull()
        // The word of the new read nearest the old one's middle: a region can catch a letter of the neighbour.
        val centre = floatArrayOf((box[0] + box[2]) / 2f, (box[1] + box[3]) / 2f)
        val found = read?.words
            ?.filter { it.hasUsableBox }
            ?.minByOrNull { w ->
                val b = w.bounds
                abs((b[0] + b[2]) / 2f - centre[0]) + abs((b[1] + b[3]) / 2f - centre[1])
            }
        mutable.update { now ->
            if (now.checking == null || now.checkingWord?.text != word.text) {
                now.copy(rereading = false)
            } else {
                val more = listOfNotNull(found?.text) + found?.alternatives.orEmpty()
                now.copy(
                    rereading = false,
                    candidates = (more + now.candidates).filter { it != word.text }.distinct().take(MAX_CANDIDATES),
                )
            }
        }
    }

    private suspend fun applyWord(text: String) = changeWord { result, ref -> OcrEdit.replaceWord(result, ref, text) }

    /**
     * The text is read inside [edits], after any correction still being stored: a correction started while another was being
     * written would otherwise be computed from the text before that one, and the first would be lost from storage.
     */
    private suspend fun changeWord(change: (OcrPageResult, OcrSelection.WordRef) -> OcrPageResult) {
        edits.withLock {
            val current = mutable.value
            val page = current.page ?: return
            val result = current.result ?: return
            val ref = current.checking ?: return
            val edited = change(result, ref)
            if (edited == result) {
                mutable.update { it.copy(checking = null, candidates = emptyList()) }
                return
            }
            ocr.markEdited(page, edited)
            val undo = EditUndo(++editSerial, page.id, result)
            mutable.update {
                it.copy(
                    results = it.results + (page.id to edited),
                    highlights = it.highlights + (page.id to OcrHighlights.matching(edited, terms)),
                    checking = null,
                    candidates = emptyList(),
                    selection = null,
                    undo = undo,
                )
            }
        }
    }

    /**
     * Starts reading the text of the page at [index], unless this screen already has it or is already reading it. Swiping over
     * a page several times used to start one read, and so one full recognition, per swipe.
     */
    private fun startRead(index: Int) {
        val page = mutable.value.pages.getOrNull(index) ?: return
        if (page.id in mutable.value.results) return
        if (reads[page.id]?.isActive == true) return
        reads[page.id] = viewModelScope.launchSafely("PageViewerViewModel.startRead") { read(page) }
    }

    /**
     * Cancels the reads of the pages the person has swiped away from, so a swipe over many pages reads only the one on screen.
     * A cancelled read records nothing here, and a page shown again is read again; OCR that finished anyway is kept in the
     * page's recorded result by [OcrJob], so that later read is cheap.
     */
    private fun cancelReadsExcept(keep: PageId?) {
        val stale = reads.entries.filter { (id, job) -> id != keep && job.isActive }
        if (stale.isEmpty()) return
        stale.forEach { (id, job) ->
            job.cancel()
            reads.remove(id)
        }
        mutable.update { it.copy(reading = false) }
    }

    private suspend fun read(page: Page) {
        mutable.update { it.copy(reading = true) }
        val recorded = ocr.readRecorded(page) ?: ocr.recognize(page).getOrNull()
        // The text of a page the person has already left is not shown: the reading flag belongs to the page on screen.
        if (mutable.value.page?.id != page.id) return
        // A page that could not be read is not remembered as read: it is tried again the next time it is shown.
        if (recorded == null) {
            mutable.update { it.copy(reading = false) }
            return
        }
        val marked = if (terms.isEmpty()) emptyList() else OcrHighlights.matching(recorded, terms)
        mutable.update {
            it.copy(
                results = it.results + (page.id to recorded),
                highlights = it.highlights + (page.id to marked),
                reading = false,
            )
        }
    }

    private suspend fun save(text: String) {
        // The page the correction was typed on. The lock can wait for a write to that page, and the person can turn the page while
        // it does: the text is then not written onto the page it was not typed for.
        val typedOn = mutable.value.page?.id ?: return
        edits.withLock {
            val page = mutable.value.page?.takeIf { it.id == typedOn } ?: return
            val result = mutable.value.result ?: return
            val edited = OcrEdit.apply(result, text)
            ocr.markEdited(page, edited)
            // A save that changes nothing is not a correction, so there is nothing to undo for it.
            val undo = if (edited == result) null else EditUndo(++editSerial, page.id, result)
            mutable.update {
                it.copy(
                    results = it.results + (page.id to edited),
                    highlights = it.highlights + (page.id to OcrHighlights.matching(edited, terms)),
                    editing = null,
                    selection = null,
                    undo = undo ?: it.undo,
                )
            }
        }
    }
}
