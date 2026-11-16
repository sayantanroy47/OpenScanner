// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.pdf.AutoBookmarkProposal
import app.openscanner.core.domain.pdf.PdfStructureActions
import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.domain.pdf.SidecarFormat
import app.openscanner.core.domain.pdf.StructureResult
import app.openscanner.core.domain.pdf.UndoOutcome
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.structure.AutoBookmarks
import app.openscanner.engine.pdf.structure.Outline
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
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
    /** The file is there but the viewer cannot open it, for example because it is damaged. */
    val unreadable: Boolean = false,
    /** The file needs a password to open, and none has opened it yet (R10c-011): the screen asks for it. */
    val passwordRequired: Boolean = false,
    /** The password last given does not open the file. */
    val wrongPassword: Boolean = false,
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
    /** The label ranges the file holds, so a change not yet saved is visible as [labelsDirty] (R4: kept across process death). */
    val savedLabelRanges: List<PageLabelRange> = emptyList(),
    val message: PdfStructureMessage? = null,
) {
    /** True when the label ranges on the screen differ from the file's, so leaving or dying would lose them. */
    val labelsDirty: Boolean get() = labelRanges != savedLabelRanges
}

/** A short result of the last action, which the screen words. */
enum class PdfStructureMessage {
    SAVED,
    UNDONE,
    NOTHING_TO_UNDO,
    FAILED,
    NOT_ELIGIBLE,
    NO_PAGE,
    /** The person stopped a read; the file was not replaced. */
    STOPPED,
    /** No text recogniser is installed, so a text layer cannot be made (the read is not even tried). */
    NO_OCR,
    /** A label range's first number is not 1 or more. */
    BAD_NUMBER,

    /** The file changed after the last edit (a page edit, say), so undoing it would lose that change; Versions has the copies. */
    CHANGED_SINCE_EDIT,

    /** Reading every page again would write the file without its password, so it was not done; the other modes keep it. */
    ENCRYPTED_REWRITE,
}

/** What the person can ask the structure tools to do. */
sealed interface PdfStructureAction {
    data class SelectSection(val section: PdfStructureSection) : PdfStructureAction

    /** Opens a password-protected file with [password], held in memory only while this screen is open (R10c-011). */
    data class Unlock(val password: String) : PdfStructureAction

    data class SetMode(val mode: SearchableMode) : PdfStructureAction

    data class ToggleSidecar(val format: SidecarFormat) : PdfStructureAction

    data object StartSearchable : PdfStructureAction

    /** Stops the read that is running. The file is left as it was: the read only replaces it once every page is done. */
    data object StopSearchable : PdfStructureAction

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

    /**
     * Puts back edits the screen kept before the process was killed (R4). Applied at once when the document is loaded, or once it
     * is: a restored bookmark or label list is an unsaved change, so it is not lost again and can still be saved or discarded.
     */
    data class RestoreDraft(val bookmarks: List<OutlineEntry>?, val labels: List<PageLabelRange>?) : PdfStructureAction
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
        private const val TAG = "PdfStructureViewModel"
    }

    private val _state = MutableStateFlow(PdfStructureUiState(section = initialSection))
    val state: StateFlow<PdfStructureUiState> = _state.asStateFlow()

    /**
     * Every action that reads or writes the file runs under this lock, one at a time. Each one works on the file's backup and its
     * working copy, which are shared, so two of them in turn (a second save before the first has finished) would overwrite the backup
     * with an already-edited file and lose the undo.
     */
    private val fileLock = Mutex()

    /** The read running now, so Stop can cancel it (R4). */
    private var searchableRun: Job? = null

    /** A restored draft that arrived before the document had loaded; applied once it has (R4). */
    private var pendingDraft: PdfStructureAction.RestoreDraft? = null

    /**
     * The password that opened the file, for every read and write of this screen (R10c-011). In memory only: never saved, logged or put
     * into the state the screen keeps across process death, so after one the person is asked again.
     */
    private var password: String? = null

    init {
        viewModelScope.launch { load() }
    }

    fun onAction(action: PdfStructureAction) {
        when (action) {
            is PdfStructureAction.SelectSection -> _state.update { it.copy(section = action.section, message = null) }

            is PdfStructureAction.Unlock -> unlock(action.password)

            is PdfStructureAction.SetMode -> _state.update { it.copy(mode = action.mode) }

            is PdfStructureAction.ToggleSidecar -> _state.update {
                val next = if (action.format in it.sidecars) it.sidecars - action.format else it.sidecars + action.format
                it.copy(sidecars = next)
            }

            PdfStructureAction.StartSearchable -> startSearchable()

            PdfStructureAction.StopSearchable -> stopSearchable()

            PdfStructureAction.UndoLastChange -> launchWithFile { file ->
                val outcome = actions.undoLastEditOutcome(file)
                val undone = outcome == UndoOutcome.RESTORED
                // An undone read no longer has its text layer, so its result card goes with the undo (R4: it still claimed one). A file
                // changed since the edit is said so, rather than as nothing to undo (R10a-018).
                _state.update {
                    it.copy(
                        message = when (outcome) {
                            UndoOutcome.RESTORED -> PdfStructureMessage.UNDONE
                            UndoOutcome.NOTHING_TO_UNDO -> PdfStructureMessage.NOTHING_TO_UNDO
                            UndoOutcome.CHANGED_SINCE_EDIT -> PdfStructureMessage.CHANGED_SINCE_EDIT
                            UndoOutcome.FAILED -> PdfStructureMessage.FAILED
                        },
                        undoable = false,
                        searchable = if (undone) null else it.searchable,
                    )
                }
                if (undone) {
                    reloadBookmarks(file)
                    reloadLabels(file)
                    fileChanged()
                }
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
                val result = actions.saveOutline(file, _state.value.bookmarks, password)
                reportEdit(result, undoable = true)
                if (result is StructureResult.Saved) {
                    reloadBookmarks(file)
                    fileChanged()
                }
            }

            is PdfStructureAction.AddLabelRange -> addLabelRange(action)

            is PdfStructureAction.RemoveLabelRange -> _state.update { state ->
                state.copy(labelRanges = state.labelRanges.filterIndexed { i, _ -> i != action.index })
            }

            PdfStructureAction.SaveLabels -> launchWithFile { file ->
                val ranges = _state.value.labelRanges
                val result = actions.savePageLabels(file, ranges, password)
                reportEdit(result, undoable = true)
                if (result is StructureResult.Saved) {
                    _state.update { it.copy(savedLabelRanges = ranges) }
                    fileChanged()
                }
            }

            is PdfStructureAction.RestoreDraft -> restoreDraft(action)
        }
    }

    /** Applies a restored draft now when the document has loaded, or keeps it until it has (R4). */
    private fun restoreDraft(draft: PdfStructureAction.RestoreDraft) {
        if (_state.value.loading) {
            pendingDraft = draft
        } else {
            applyDraft(draft)
        }
    }

    private fun applyDraft(draft: PdfStructureAction.RestoreDraft) {
        _state.update { state ->
            state.copy(
                bookmarks = draft.bookmarks?.let { Outline.normalise(it) } ?: state.bookmarks,
                bookmarksDirty = state.bookmarksDirty || draft.bookmarks != null,
                labelRanges = draft.labels?.sortedBy { it.startPage } ?: state.labelRanges,
            )
        }
    }

    /** Tells the library the file changed, so its row shows the new size (R10a-010). A failure here does not undo the saved edit. */
    private suspend fun fileChanged() {
        try {
            documents.fileChanged(documentId, _state.value.pageCount)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w(TAG, "the library could not record the new size (${failure::class.simpleName})")
        }
    }

    private suspend fun load() {
        // A library that cannot give the file is not the file being missing: it is said to be unreadable, and nothing is thrown past here (R4).
        val file = try {
            documents.pdfFile(documentId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            _state.update { it.copy(loading = false, unreadable = true) }
            return
        }
        if (file == null) {
            _state.update { it.copy(loading = false, pdfMissing = true) }
            return
        }
        try {
            // The page count is read without any page text, so a long document shows its bookmarks at once (R10a-018).
            val given = password
            val (pages, outline, labels) = fileLock.withLock {
                Triple(actions.pageCount(file, given), actions.outline(file, given), actions.pageLabels(file, given))
            }
            _state.update {
                it.copy(
                    loading = false,
                    passwordRequired = false,
                    wrongPassword = false,
                    pageCount = pages,
                    bookmarks = outline.entries,
                    unmappedBookmarks = outline.unmapped,
                    autoBookmarksOffered = AutoBookmarks.eligible(pages),
                    labelRanges = labels,
                    savedLabelRanges = labels,
                )
            }
            // A draft that arrived while the file was loading is applied now, on top of what the file holds (R4).
            pendingDraft?.let {
                pendingDraft = null
                applyDraft(it)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (locked: PdfOpenException) {
            // A protected file asks for its password, as Split and Protect do (R10c-011); a damaged one is said to be unreadable.
            when (locked.reason) {
                PdfOpenFailure.PASSWORD_REQUIRED, PdfOpenFailure.WRONG_PASSWORD -> {
                    val tried = password != null
                    password = null
                    _state.update { it.copy(loading = false, passwordRequired = true, wrongPassword = tried) }
                }

                else -> {
                    _state.update { it.copy(loading = false, unreadable = true) }
                }
            }
        } catch (failure: Exception) {
            // A damaged file, or a page the engine cannot read, is said so on the screen, not thrown past it.
            _state.update { it.copy(loading = false, unreadable = true) }
        }
    }

    /** Tries [given] on the file and reads it again with it (R10c-011). A wrong one asks again; it is never kept anywhere but here. */
    private fun unlock(given: String) {
        if (given.isEmpty()) return
        password = given
        _state.update { it.copy(loading = true, passwordRequired = false) }
        viewModelScope.launch { load() }
    }

    private fun startSearchable() {
        if (_state.value.progress != null) return
        // The run is marked before it starts, so a second tap sees it and does not start another run over the same file.
        _state.update { it.copy(progress = 0 to 0, searchable = null, undoable = false) }
        searchableRun = launchWithFile { file ->
            val state = _state.value
            val result = try {
                actions.makeSearchable(
                    file = file,
                    mode = state.mode,
                    languageTags = listOf(Locale.getDefault().toLanguageTag()),
                    sidecars = state.sidecars,
                    password = password,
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
                    // A run that failed for want of a recogniser says so, rather than "could not be done" (R4).
                    message = (result as? SearchableResult.Failed)?.let { failed ->
                        when (failed.reasonKey) {
                            "ocr_unavailable" -> PdfStructureMessage.NO_OCR
                            PdfStructureActions.REASON_ENCRYPTED_REWRITE -> PdfStructureMessage.ENCRYPTED_REWRITE
                            else -> PdfStructureMessage.FAILED
                        }
                    },
                )
            }
            // A read that replaced the file changed its size, which the library row shows (R10a-010).
            if (result is SearchableResult.Done) fileChanged()
        }
    }

    /**
     * Stops the read that is running (R4). Only a read still running is stopped: one that has finished keeps its result. The read is
     * cancelled before it replaces the file, so the file is left as it was.
     */
    private fun stopSearchable() {
        val run = searchableRun
        if (run == null || !run.isActive) return
        searchableRun = null
        run.cancel()
        _state.update { it.copy(progress = null, searchable = null, message = PdfStructureMessage.STOPPED) }
    }

    private fun generateBookmarks() = launchWithFile { file ->
        val proposal: AutoBookmarkProposal = actions.autoBookmarks(file, password)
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
        if (action.startPage !in 0 until state.pageCount) {
            _state.update { it.copy(message = PdfStructureMessage.NO_PAGE) }
            return
        }
        // A first number that is not 1 or more is named as such, not as a page that is not in the document (R4).
        if (action.firstNumber < 1) {
            _state.update { it.copy(message = PdfStructureMessage.BAD_NUMBER) }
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

    private suspend fun reloadLabels(file: File) {
        val labels = actions.pageLabels(file, password)
        _state.update { it.copy(labelRanges = labels, savedLabelRanges = labels) }
    }

    private suspend fun reloadBookmarks(file: File) {
        val outline = actions.outline(file, password)
        // What the file holds is what the screen shows now, so nothing is unsaved (A5-015).
        _state.update { it.copy(bookmarks = outline.entries, unmappedBookmarks = outline.unmapped, bookmarksDirty = false) }
    }

    /**
     * Runs [block] with the document's file, one action at a time, or reports that the file is missing. The file lookup is inside the
     * same try as the action, so a library that throws does not end the app from this scope (R4).
     */
    private fun launchWithFile(block: suspend (File) -> Unit): Job = viewModelScope.launch {
        fileLock.withLock {
            try {
                val file = documents.pdfFile(documentId)
                if (file == null) {
                    _state.update { it.copy(pdfMissing = true, progress = null, message = PdfStructureMessage.FAILED) }
                } else {
                    block(file)
                }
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
