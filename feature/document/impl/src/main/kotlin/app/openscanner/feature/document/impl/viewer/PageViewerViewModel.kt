// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.search.FtsQuery
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.ocr.OcrEdit
import app.openscanner.engine.ocr.OcrHighlights
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrSelection
import app.openscanner.engine.ocr.OcrText
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
) {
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

    data object SelectAll : PageViewerAction
    data object ClearSelection : PageViewerAction
    data object OpenEditor : PageViewerAction
    data object CloseEditor : PageViewerAction

    /** Keeps the person's corrected text, re-indexes it, and closes the editor. */
    data class SaveText(val text: String) : PageViewerAction
}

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
    }

    private val terms = FtsQuery.termsOf(query)

    private val mutable = MutableStateFlow(PageViewerState())
    val state: StateFlow<PageViewerState> = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            val pages = repository.pages(documentId)
            val start = startPageId?.let { id -> pages.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
            mutable.update { it.copy(loading = false, pages = pages, index = start) }
            read(start)
        }
    }

    fun onAction(action: PageViewerAction) {
        when (action) {
            is PageViewerAction.Show -> {
                mutable.update { it.copy(index = action.index, selection = null) }
                viewModelScope.launch { read(action.index) }
            }

            is PageViewerAction.Press -> {
                mutable.update { current ->
                    val result = current.result ?: return@update current
                    current.copy(selection = OcrSelection.press(result, current.selection, action.x, action.y))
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
                viewModelScope.launch { save(action.text) }
            }
        }
    }

    /** Reads page [index]'s text unless this screen already has it. */
    private suspend fun read(index: Int) {
        val page = mutable.value.pages.getOrNull(index) ?: return
        if (page.id in mutable.value.results) return
        mutable.update { it.copy(reading = true) }
        val recorded = ocr.readRecorded(page) ?: ocr.recognize(page).getOrNull()
        val marked = if (recorded == null || terms.isEmpty()) emptyList() else OcrHighlights.matching(recorded, terms)
        mutable.update {
            it.copy(
                results = it.results + (page.id to recorded),
                highlights = it.highlights + (page.id to marked),
                reading = false,
            )
        }
    }

    private suspend fun save(text: String) {
        val page = mutable.value.page ?: return
        val result = mutable.value.result ?: return
        val edited = OcrEdit.apply(result, text)
        ocr.markEdited(page, edited)
        mutable.update {
            it.copy(
                results = it.results + (page.id to edited),
                highlights = it.highlights + (page.id to OcrHighlights.matching(edited, terms)),
                editing = null,
                selection = null,
            )
        }
    }
}
