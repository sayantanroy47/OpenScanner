// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.pdf.AutoBookmarkProposal
import app.openscanner.core.domain.pdf.PdfStructureActions
import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.domain.pdf.SidecarFormat
import app.openscanner.core.domain.pdf.StructureResult
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.structure.AutoBookmarks
import app.openscanner.engine.pdf.structure.Outline
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Locale

/** The three tabs of the PDF structure tools. The route carries the name of one of them. */
enum class PdfStructureSection {
    SEARCHABLE,
    BOOKMARKS,
    LABELS,
    ;

    companion object {
        fun fromName(name: String): PdfStructureSection = entries.firstOrNull { it.name == name } ?: SEARCHABLE
    }
}

/** A change to one bookmark, by its index in the list. Applied to the editor's list at once; saved only by [PdfStructureAction.SaveBookmarks]. */
sealed interface BookmarkEdit {
    val index: Int

    data class Rename(override val index: Int, val title: String) : BookmarkEdit

    data class Nest(override val index: Int) : BookmarkEdit

    data class Outdent(override val index: Int) : BookmarkEdit

    data class MoveUp(override val index: Int) : BookmarkEdit

    data class MoveDown(override val index: Int) : BookmarkEdit

    data class Delete(override val index: Int) : BookmarkEdit
}

/** Applies one bookmark edit to a list. Every case is one of the [Outline] operations, which refuse an edit that would break the tree. */
internal fun applyBookmarkEdit(entries: List<OutlineEntry>, edit: BookmarkEdit): List<OutlineEntry> = when (edit) {
    is BookmarkEdit.Rename -> Outline.rename(entries, edit.index, edit.title)
    is BookmarkEdit.Nest -> Outline.nest(entries, edit.index)
    is BookmarkEdit.Outdent -> Outline.outdent(entries, edit.index)
    is BookmarkEdit.MoveUp -> Outline.moveUp(entries, edit.index)
    is BookmarkEdit.MoveDown -> Outline.moveDown(entries, edit.index)
    is BookmarkEdit.Delete -> Outline.delete(entries, edit.index, keepChildren = true)
}

/** What the screen shows. [progress] is non-null while a document is being read. */
data class PdfStructureUiState(
    val section: PdfStructureSection,
    val loading: Boolean = true,
    val pdfMissing: Boolean = false,
    /** The file is there but the viewer cannot open it, for example because it is password-protected or damaged. */
    val unreadable: Boolean = false,
    val pageCount: Int = 0,
    val mode: SearchableMode = SearchableMode.DEFAULT,
    val sidecars: Set<SidecarFormat> = emptySet(),
    val progress: Pair<Int, Int>? = null,
    val searchable: SearchableResult? = null,
    val undoable: Boolean = false,
    val bookmarks: List<OutlineEntry> = emptyList(),
    val unmappedBookmarks: Int = 0,
    val autoBookmarksOffered: Boolean = false,
    val proposal: List<OutlineEntry>? = null,
    /** True when the bookmarks on the screen have been changed and not saved (A5-015): leaving or replacing them asks first. */
    val bookmarksDirty: Boolean = false,
    /** True while the person is asked whether the suggested bookmarks should replace their unsaved edits (A5-015). */
    val confirmProposal: Boolean = false,
    val labelRanges: List<PageLabelRange> = emptyList(),
    val message: PdfStructureMessage? = null,
)

/** A short result of the last action, which the screen words. */
enum class PdfStructureMessage {
    SAVED,
    UNDONE,
    NOTHING_TO_UNDO,
    FAILED,
    NOT_ELIGIBLE,
    NO_PAGE,
}

/** What the person can ask the structure tools to do. */
sealed interface PdfStructureAction {
    data class SelectSection(val section: PdfStructureSection) : PdfStructureAction

    data class SetMode(val mode: SearchableMode) : PdfStructureAction

    data class ToggleSidecar(val format: SidecarFormat) : PdfStructureAction

    data object StartSearchable : PdfStructureAction

    data object UndoLastChange : PdfStructureAction

    data class AddBookmark(val title: String, val page: Int) : PdfStructureAction

    data class EditBookmark(val edit: BookmarkEdit) : PdfStructureAction

    data object GenerateBookmarks : PdfStructureAction

    data object UseProposal : PdfStructureAction

    /** The person confirmed that the suggested bookmarks replace their unsaved edits (A5-015). */
    data object ConfirmProposal : PdfStructureAction

    /** The person kept their unsaved bookmarks; the suggestion is not used (A5-015). */
    data object KeepBookmarks : PdfStructureAction

    data object DiscardProposal : PdfStructureAction

    data object SaveBookmarks : PdfStructureAction

    data class AddLabelRange(val startPage: Int, val style: PageLabelStyle, val prefix: String, val firstNumber: Int) : PdfStructureAction

    data class RemoveLabelRange(val index: Int) : PdfStructureAction

    data object SaveLabels : PdfStructureAction
}

/**
 * The PDF structure tools for one document (M3 5.2): making it searchable, its bookmarks, and its page labels.
 *
 * The ViewModel holds what the person has chosen and what has been done; the file work is [PdfStructureActions]'. Bookmark and
 * label edits are held here until they are saved, so a preview is never written by accident.
 */
@AssistedInject
class PdfStructureViewModel(
    @Assisted private val documentId: DocumentId,
    @Assisted initialSection: PdfStructureSection,
    private val documents: PdfStructureDocuments,
    private val actions: PdfStructureActions,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PdfStructureViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PdfStructureViewModel = create(
            extras.get(DOCUMENT_ID) ?: error("PdfStructureViewModel needs $DOCUMENT_ID"),
            extras.get(SECTION) ?: error("PdfStructureViewModel needs $SECTION"),
        )

        fun create(@Assisted documentId: DocumentId, @Assisted initialSection: PdfStructureSection): PdfStructureViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}
        val SECTION: CreationExtras.Key<PdfStructureSection> = object : CreationExtras.Key<PdfStructureSection> {}
    }

    private val _state = MutableStateFlow(PdfStructureUiState(section = initialSection))
    val state: StateFlow<PdfStructureUiState> = _state.asStateFlow()

    /**
     * Every action that reads or writes the file runs under this lock, one at a time. Each one works on the file's backup and its
     * working copy, which are shared, so two of them in turn (a second save before the first has finished) would overwrite the backup
     * with an already-edited file and lose the undo.
     */
    private val fileLock = Mutex()

    init {
        viewModelScope.launch { load() }
    }

    fun onAction(action: PdfStructureAction) {
        when (action) {
            is PdfStructureAction.SelectSection -> _state.update { it.copy(section = action.section, message = null) }
            is PdfStructureAction.SetMode -> _state.update { it.copy(mode = action.mode) }
            is PdfStructureAction.ToggleSidecar -> _state.update {
                val next = if (action.format in it.sidecars) it.sidecars - action.format else it.sidecars + action.format
                it.copy(sidecars = next)
            }
            PdfStructureAction.StartSearchable -> startSearchable()
            PdfStructureAction.UndoLastChange -> launchWithFile { file ->
                val undone = actions.undoLastEdit(file)
                _state.update { it.copy(message = if (undone) PdfStructureMessage.UNDONE else PdfStructureMessage.NOTHING_TO_UNDO, undoable = false) }
                if (undone) reloadBookmarks(file)
            }
            is PdfStructureAction.AddBookmark -> addBookmark(action.title, action.page)
            is PdfStructureAction.EditBookmark -> _state.update {
                it.copy(bookmarks = applyBookmarkEdit(it.bookmarks, action.edit), message = null, bookmarksDirty = true)
            }
            PdfStructureAction.GenerateBookmarks -> generateBookmarks()
            // Suggested bookmarks replace the ones on the screen; when those have unsaved edits, the person is asked first (A5-015).
            PdfStructureAction.UseProposal -> _state.update { state ->
                if (state.bookmarksDirty) {
                    state.copy(confirmProposal = true)
                } else {
                    state.copy(bookmarks = state.proposal ?: state.bookmarks, proposal = null, bookmarksDirty = true)
                }
            }
            PdfStructureAction.ConfirmProposal -> _state.update { state ->
                state.copy(
                    bookmarks = state.proposal ?: state.bookmarks,
                    proposal = null,
                    bookmarksDirty = true,
                    confirmProposal = false,
                )
            }
            PdfStructureAction.KeepBookmarks -> _state.update { it.copy(confirmProposal = false) }
            PdfStructureAction.DiscardProposal -> _state.update { it.copy(proposal = null) }
            PdfStructureAction.SaveBookmarks -> launchWithFile { file ->
                val result = actions.saveOutline(file, _state.value.bookmarks)
                reportEdit(result, undoable = true)
                if (result is StructureResult.Saved) reloadBookmarks(file)
            }
            is PdfStructureAction.AddLabelRange -> addLabelRange(action)
            is PdfStructureAction.RemoveLabelRange -> _state.update { state ->
                state.copy(labelRanges = state.labelRanges.filterIndexed { i, _ -> i != action.index })
            }
            PdfStructureAction.SaveLabels -> launchWithFile { file ->
                val result = actions.savePageLabels(file, _state.value.labelRanges)
                reportEdit(result, undoable = true)
            }
        }
    }

    private suspend fun load() {
        val file = documents.pdfFile(documentId)
        if (file == null) {
            _state.update { it.copy(loading = false, pdfMissing = true) }
            return
        }
        try {
            val (report, outline, labels) = fileLock.withLock {
                Triple(actions.textReport(file), actions.outline(file), actions.pageLabels(file))
            }
            _state.update {
                it.copy(
                    loading = false,
                    pageCount = report.states.size,
                    bookmarks = outline.entries,
                    unmappedBookmarks = outline.unmapped,
                    autoBookmarksOffered = AutoBookmarks.eligible(report.states.size),
                    labelRanges = labels,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A password-protected or damaged file, or a page the engine cannot read, is said so on the screen, not thrown past it.
            _state.update { it.copy(loading = false, unreadable = true) }
        }
    }

    private fun startSearchable() {
        if (_state.value.progress != null) return
        // The run is marked before it starts, so a second tap sees it and does not start another run over the same file.
        _state.update { it.copy(progress = 0 to 0, searchable = null, undoable = false) }
        launchWithFile { file ->
            val state = _state.value
            val result = try {
                actions.makeSearchable(
                    file = file,
                    mode = state.mode,
                    languageTags = listOf(Locale.getDefault().toLanguageTag()),
                    sidecars = state.sidecars,
                    onPage = { done, total -> _state.update { it.copy(progress = done to total) } },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A page the engine cannot read ends the run as a failure the screen words, rather than crashing the app.
                SearchableResult.Failed("unreadable")
            }
            _state.update {
                it.copy(
                    progress = null,
                    searchable = result,
                    undoable = result is SearchableResult.Done,
                    message = if (result is SearchableResult.Failed) PdfStructureMessage.FAILED else null,
                )
            }
        }
    }

    private fun generateBookmarks() = launchWithFile { file ->
        val proposal: AutoBookmarkProposal = actions.autoBookmarks(file)
        _state.update {
            if (!proposal.eligible) {
                it.copy(message = PdfStructureMessage.NOT_ELIGIBLE)
            } else {
                it.copy(proposal = proposal.entries, message = null)
            }
        }
    }

    private fun addBookmark(title: String, page: Int) {
        val state = _state.value
        if (page !in 0 until state.pageCount) {
            _state.update { it.copy(message = PdfStructureMessage.NO_PAGE) }
            return
        }
        _state.update {
            it.copy(
                bookmarks = Outline.add(it.bookmarks, afterIndex = null, title = title, pageIndex = page),
                message = null,
                bookmarksDirty = true,
            )
        }
    }

    private fun addLabelRange(action: PdfStructureAction.AddLabelRange) {
        val state = _state.value
        if (action.startPage !in 0 until state.pageCount || action.firstNumber < 1) {
            _state.update { it.copy(message = PdfStructureMessage.NO_PAGE) }
            return
        }
        val range = PageLabelRange(action.startPage, action.style, action.prefix.trim(), action.firstNumber)
        _state.update { it.copy(labelRanges = (it.labelRanges + range).sortedBy { r -> r.startPage }, message = null) }
    }

    private fun reportEdit(result: StructureResult, undoable: Boolean) {
        _state.update {
            when (result) {
                StructureResult.Saved -> it.copy(message = PdfStructureMessage.SAVED, undoable = undoable)
                is StructureResult.Failed -> it.copy(message = PdfStructureMessage.FAILED)
            }
        }
    }

    private suspend fun reloadBookmarks(file: File) {
        val outline = actions.outline(file)
        // What the file holds is what the screen shows now, so nothing is unsaved (A5-015).
        _state.update { it.copy(bookmarks = outline.entries, unmappedBookmarks = outline.unmapped, bookmarksDirty = false) }
    }

    /** Runs [block] with the document's file, one action at a time, or reports that the file is missing. */
    private fun launchWithFile(block: suspend (File) -> Unit) {
        viewModelScope.launch {
            fileLock.withLock {
                val file = documents.pdfFile(documentId)
                if (file == null) {
                    _state.update { it.copy(pdfMissing = true, progress = null, message = PdfStructureMessage.FAILED) }
                } else {
                    try {
                        block(file)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        // The action could not finish (the file could not be opened, or a page could not be read), so the screen says
                        // it failed; a run in progress is ended too. The file is left as the action found it.
                        _state.update { it.copy(progress = null, message = PdfStructureMessage.FAILED) }
                    }
                }
            }
        }
    }
}
