// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.launchSafely
import app.openscanner.core.common.safeLaunchHandler
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.data.trash.addPages
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.document.UndoToken
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.fields.CustomFieldValue
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.quality.PageQualities
import app.openscanner.core.domain.stack.SeparatorSplitter
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.TrashItem
import app.openscanner.engine.ocr.UnreadScript
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the page-move sheet is choosing a destination for. */
enum class MoveSheet { PAGES, MERGE }

/**
 * What a move did, for the message that offers to take it back: a [kind] the screen has words for, how many pages it touched,
 * and the way back (M1 1.18-03).
 */
class MoveNotice(val kind: Kind, val pages: Int, val undo: (suspend () -> OsResult<Unit>)?) {
    enum class Kind {
        MOVED,
        SPLIT,
        MERGED,
        STITCHED,
        STITCH_NO_OVERLAP,
        STITCH_AMBIGUOUS,
        STITCH_FAILED,
        FIELD_SAVED,
        FIELD_CLEARED,
        FIELD_REFUSED,

        /** Shots of a print were combined; [pages] is the share of the glare that is gone, in percent (M1 1.20-01). */
        GLARE_FUSED,
        GLARE_NO_MATCH,
        GLARE_FAILED,

        /** The document was cut at its separator sheets into [pages] documents, and is gone (M1 1.16-04). */
        CUT_AT_SEPARATORS,
        NO_SEPARATORS,
        CUT_FAILED,

        /** Pages were not deleted, moved or merged. The message says so, and no undo is offered for it. */
        DELETE_FAILED,
        MOVE_FAILED,
        MERGE_FAILED,

        /** The document's colour label was set or cleared (M2 2.1, FR-LIB-002). */
        COLORED,

        /** Selected pages went to Trash; [pages] is how many, and the undo takes them back from there (FR-UX-005). */
        DELETED,

        /** Selected pages were copied next to themselves; the undo removes the copies. */
        DUPLICATED,
        DUPLICATE_FAILED,

        /** Pages were turned a quarter; the undo turns them back. */
        ROTATED,
        ROTATE_FAILED,

        /** Pages were put back to the crop, filter and clean-up they were captured with; the undo puts their edits back (A8-022). */
        RESET,
        RESET_FAILED,

        /** A page was moved a place within the document; the undo puts it back. */
        PAGE_MOVED,

        /** The name could not be saved, so the document keeps its old one. */
        RENAME_FAILED,
    }
}

/**
 * The document screen's state (FR-EDT-008, FR-LIB-005).
 *
 * Selection, the details sheet and the scrubber are screen state; the pages themselves come from
 * Room, so a change made anywhere (the camera finishing a page, the pipeline writing a render)
 * appears here without a manual refresh.
 */
data class DocumentUiState(
    val loading: Boolean = true,
    val document: Document? = null,
    val pages: List<Page> = emptyList(),
    val selected: Set<PageId> = emptySet(),
    val detailsVisible: Boolean = false,
    val renameVisible: Boolean = false,
    val currentPageIndex: Int = 0,
    /** What was read off a business card or a passport, when this is one and it has been read (M1 1.14). */
    val fields: DocumentFields? = null,
    val fieldsVisible: Boolean = false,
    val fieldsReading: Boolean = false,
    /** The date, issuer and title read from the text, each with the page and box it came from (M1 2.3-02, FR-AI-004). */
    val extractedFields: List<ExtractedField> = emptyList(),
    /** The custom fields the document's type defines, in their order (M6 6.1-05). */
    val customFields: List<CustomFieldDef> = emptyList(),
    /** The values the document holds for them, by field id. */
    val customValues: Map<String, CustomFieldValue> = emptyMap(),
    /** What the page-move sheet is for, or null while it is closed (M1 1.18-03). */
    val moveSheet: MoveSheet? = null,
    /** The documents the pages can go to: every live document but this one. */
    val moveTargets: List<Document> = emptyList(),
    /** What the last move, merge or stitch did, to be said once with its undo and then cleared. */
    val notice: MoveNotice? = null,
    /** True while a stitch is working: it decodes every piece, which takes a moment. */
    val stitching: Boolean = false,
    /** True while shots are being combined to remove glare (M1 1.20-01). */
    val fusing: Boolean = false,
    /** True while the document is being read for separator sheets and cut. */
    val splitting: Boolean = false,
    /** The pages whose text reads badly enough that a retake is worth it, and that the person has not waved off (1.21-01). */
    val retake: Set<PageId> = emptySet(),
    /** How many pages have no recorded reading yet, or null before the first count (A8-013). */
    val pagesWithoutReading: Int? = null,
    /**
     * The pages in a script the recogniser did not read, with what is known of the script (round 4, O2): their Text tab says the page
     * needs another language, and the document is not called searchable.
     */
    val unreadScripts: Map<PageId, UnreadScript> = emptyMap(),
) {
    val selectionMode: Boolean get() = selected.isNotEmpty()

    /** The document's own "Searchable" status: every page has been read (A8-013). Not per page: the chip never flickers while paging. */
    val searchable: Boolean get() = documentSearchable(pagesWithoutReading, pages.size) && unreadScripts.isEmpty()

    /** True when a page of the document is in a language this phone has no reading for (round 4, O2). */
    val needsLanguage: Boolean get() = unreadScripts.isNotEmpty()
}

/**
 * The document-level rule behind the "Searchable" chip (A8-013): a document is searchable when it has pages and every one of them has a
 * recorded reading. Until the count is known ([unread] null), it is not.
 */
internal fun documentSearchable(unread: Int?, pageCount: Int): Boolean = unread == 0 && pageCount > 0

sealed interface DocumentAction {
    data object ToggleDetails : DocumentAction

    /** Cuts the document at its separator sheets (M1 1.16-04); [titleTemplate] names the parts. */
    data class SplitAtSeparators(val titleTemplate: String) : DocumentAction
    data object DismissDetails : DocumentAction

    /** The person typed [value] into the custom field [fieldId] (M6 6.1-05). Refused when the value does not fit the field's kind. */
    data class SaveField(val fieldId: String, val value: String) : DocumentAction

    /** The person cleared the custom field [fieldId] (M6 6.1-05). */
    data class ClearField(val fieldId: String) : DocumentAction
    data object ShowRename : DocumentAction
    data object DismissRename : DocumentAction

    /** Asks the pipeline to read the document's pages again, after a read that failed (the status chip's Try again). */
    data object RetryProcessing : DocumentAction
    data class Rename(val title: String) : DocumentAction
    data class ToggleSelection(val pageId: PageId) : DocumentAction
    data object ClearSelection : DocumentAction
    data object SelectAll : DocumentAction
    /**
     * Deletes the selected pages to Trash (Milestone R D3). [titleFormat] names each page's Trash row from the document's
     * title and the page's number ("Invoice March, page 3"), resolved by the screen from its strings.
     */
    data class DeleteSelected(val titleFormat: String) : DocumentAction
    data class DuplicateSelected(val pageIds: List<PageId>) : DocumentAction
    data class MovePage(val pageId: PageId, val delta: Int) : DocumentAction
    data class RotatePage(val pageId: PageId, val degrees: Int) : DocumentAction

    /** Turns every selected page by [degrees], behind one undo (the selection bar's Rotate). */
    data class RotateSelected(val degrees: Int) : DocumentAction
    data class ResetPages(val pageIds: List<PageId>) : DocumentAction
    data class GoToPage(val index: Int) : DocumentAction
    data object UndoDelete : DocumentAction
    data object ShowFields : DocumentAction
    data object DismissFields : DocumentAction

    /** Reads the card or the passport again from the recognised text. */
    data object ReadFields : DocumentAction

    /** Opens the sheet that picks where the selected pages go (or, with [merge], where this whole document goes). */
    data class ShowMove(val merge: Boolean = false) : DocumentAction

    data object DismissMove : DocumentAction

    /**
     * Moves the selected pages to [target], or into a new document when it is null. [splitTitleFormat] names that new document
     * from the document it was split off, with the title as its one argument.
     */
    data class MoveSelected(val target: DocumentId?, val splitTitleFormat: String) : DocumentAction

    /** Merges this whole document into [target]. */
    data class MergeInto(val target: DocumentId) : DocumentAction

    /** Joins the selected pieces of a long page into one tall page. */
    data object StitchSelected : DocumentAction

    /** Combines the selected shots of one print into a page without glare (M1 1.20-01). */
    data object RemoveGlareSelected : DocumentAction

    /** Gives the document a colour label, or clears it for null (FR-LIB-002). The notice that follows takes it back. */
    data class SetColor(val color: DocumentColor?) : DocumentAction

    data object NoticeShown : DocumentAction
}

/**
 * The document screen's ViewModel (1.1-19 step 5).
 *
 * **The first *assisted* ViewModel in this app.** The repository and the actions come from the graph,
 * but `documentId` cannot: it is a navigation argument, and no graph can supply a value that only exists
 * once a route is being shown. So it is `@Assisted`, it travels in `CreationExtras`, and the
 * `@AssistedFactory` below reads it back out.
 *
 * Three parts, and all three are needed:
 *
 * - `@AssistedInject` + `@Assisted` on the parameter, so the compiler generates a factory that takes it;
 * - `@ViewModelAssistedFactoryKey` + `@ContributesIntoMap`, so `OpenScannerViewModelFactory` can find that
 *   factory by `KClass` — the same map mechanism `LibraryViewModel` uses, with an extra indirection;
 * - `binding<ViewModelAssistedFactory>()` as the contribution type, because the map's *value* type is the
 *   factory and not the ViewModel.
 *
 * **The `KEY` constant is load-bearing and nothing checks it.** The factory writes `documentId` under
 * `KEY` and reads it back under `KEY`, and the two are the same string only because they are the same
 * constant. A second literal that drifted would compile and then throw at runtime, so the key lives here
 * beside the code that uses it rather than being passed in by a caller.
 *
 * `@Assisted` parameters match **by name** since Metro's MEEP-1826, so `documentId` here and `documentId`
 * in `create` must keep the same name; renaming one is a compile error, which is the point.
 */
@AssistedInject
class DocumentViewModel(
    @Assisted private val documentId: DocumentId,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val ocr: OcrJob,
    private val fieldsStage: DocumentFieldsStage,
    private val extracted: ExtractedFieldRepository,
    private val moves: PageMoves,
    private val separators: SeparatorSplitter,
    /** The custom fields of this document's type and their values (M6 6.1-05). */
    private val customFields: CustomFieldRepository,
    /** Records the person's edits of a field, so each is in the history and can be undone (M6 6.1-05). */
    private val suggestionActions: SuggestionActions,
    /** The one Trash (Milestone R D3): a deleted page waits there for 30 days, and Undo puts it back from there. */
    private val trash: TrashRepository,
) : ViewModel() {
    /** The extras key the document id travels under. See this class's KDoc. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(DocumentViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): DocumentViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("DocumentViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): DocumentViewModel
    }

    companion object {
        /**
         * The `CreationExtras` key the document id travels under.
         *
         * A `Key<DocumentId>` is just an identity for the slot, so an `object` expression is the whole of
         * it — the value type is what carries the meaning, and `get`/`set` are extension functions that do
         * the cast. `DocumentId` is a value class, so it is boxed on the way in and unboxed on the way out,
         * which is invisible at the call site.
         */
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        private const val PERCENT = 100
    }

    private val screen = MutableStateFlow(DocumentUiState())

    /** The recognised text of the page the screen is on, or an empty string when it has none (M1 1.8-10). */
    suspend fun currentPageText(): String {
        val pages = state.value.pages
        val page = pages.getOrNull(state.value.currentPageIndex) ?: return ""
        return ocr.textOf(page)
    }

    /** Pages removed by the last delete, kept so one undo can put them all back (FR-UX-005). */
    private var lastDeleted: List<Page> = emptyList()

    /** Their rows in Trash, which the undo puts back: from Trash, so a process death in the window leaves them there. */
    private var lastTrashed: List<TrashItem> = emptyList()

    private val qualities = PageQualities(ocr)

    /**
     * Each page's grade, worked out from its recorded text whenever the pages change (a page read since, a retake). It is not
     * stored: the text is, and the grade follows from it.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val retake: StateFlow<Set<PageId>> = repository.observePages(documentId)
        .mapLatest { pages ->
            pages.filter { !it.qualityDismissed && qualities.of(it)?.retakeSuggested == true }.mapTo(HashSet()) { it.id }
        }
        // Only a change of the set reaches the screen. As a state flow it starts empty, so the grades still being worked out hold
        // back nothing else on the screen; the suggestions appear once they are in.
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /**
     * The notice for a field edit: a refusal, or the edit with the undo that takes it back. Null when the edit changed nothing.
     */
    private fun fieldNotice(result: OsResult<String?>, kind: MoveNotice.Kind): MoveNotice? {
        if (!result.isSuccess) return MoveNotice(MoveNotice.Kind.FIELD_REFUSED, 0, null)
        val change = result.getOrNull() ?: return null
        return MoveNotice(kind, 0, { suggestionActions.undo(change) })
    }

    /** The fields of the document's type and the values the document holds for them, following the document's type (M6 6.1-05). */
    private val customSection: Flow<Pair<List<CustomFieldDef>, Map<String, CustomFieldValue>>> =
        repository.observeDocument(documentId)
            .map { it?.docType?.id.orEmpty() }
            .distinctUntilChanged()
            .flatMapLatest { type ->
                combine(customFields.observeDefs(type), customFields.observeValues(documentId)) { defs, values -> defs to values }
            }

    /**
     * How many pages have no recorded reading, counted again whenever the document or its pages change. The reading writes its record
     * without touching the page rows, so the document row (its processing state) is what says a pass has finished (A8-013). Null until
     * it is first counted, so the screen does not say "Searchable" before it knows.
     */
    private val unreadPages: StateFlow<Int?> = combine(
        repository.observeDocument(documentId),
        repository.observePages(documentId),
    ) { _, _ -> Unit }
        .mapLatest<Unit, Int?> { repository.pagesWithoutReading(documentId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The pages in a script the recogniser did not read (round 4, O2), looked up again whenever the document or its pages change. A
     * page that was tried in other languages than are chosen now is read again on the way, so coming back from adding its language
     * shows the page's text.
     */
    private val unreadScripts: StateFlow<Map<PageId, UnreadScript>> = combine(
        repository.observeDocument(documentId),
        repository.observePages(documentId),
    ) { _, pages -> pages }
        .mapLatest { pages -> ocr.unreadScriptPages(pages) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val state: StateFlow<DocumentUiState> = combine(
        repository.observeDocument(documentId),
        repository.observePages(documentId),
        screen,
        combine(
            fieldsStage.observe(documentId),
            retake,
            extracted.observe(documentId),
            customSection,
        ) { fields, retakeIds, values, custom ->
            Pair(Triple(fields, retakeIds, values), custom)
        },
        combine(unreadPages, unreadScripts) { unread, scripts -> unread to scripts },
    ) { document, pages, local, (triple, custom), (unread, scripts) ->
        val (fields, retakeIds, values) = triple
        local.copy(
            retake = retakeIds,
            loading = false,
            document = document,
            pages = pages,
            fields = fields,
            extractedFields = values.sortedBy { it.field.ordinal },
            customFields = custom.first,
            customValues = custom.second,
            selected = local.selected.filterTo(mutableSetOf()) { id -> pages.any { it.id == id } },
            currentPageIndex = local.currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0)),
            pagesWithoutReading = unread,
            unreadScripts = scripts,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DocumentUiState(),
    )

    /**
     * Takes the document back out of the trash: the undo offered after a delete. That undo outlives this screen (the delete closed
     * it), so this uses no scope of the view model's, only the actions, which belong to the app. A failure is returned, so the
     * snackbar says the undo did not happen rather than that the document is back (A8b-019).
     */
    suspend fun restoreFromTrash(): OsResult<Unit> = actions.restore(documentId)

    fun onAction(action: DocumentAction) {
        // Every entry is braced because most of them need a block. `when-entry-bracing` wants the whole
        // `when` consistent once any entry is, and the consistency earns its keep here: a reader
        // scanning the branches should not have to notice which ones carry statements rather than an
        // expression.
        when (action) {
            DocumentAction.ToggleDetails -> {
                screen.update { it.copy(detailsVisible = !it.detailsVisible) }
            }

            DocumentAction.DismissDetails -> {
                screen.update { it.copy(detailsVisible = false) }
            }

            DocumentAction.ShowRename -> {
                screen.update { it.copy(renameVisible = true) }
            }

            DocumentAction.DismissRename -> {
                screen.update { it.copy(renameVisible = false) }
            }

            is DocumentAction.Rename -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    // A name that could not be saved is said, and the old name stays; the sheet closes either way.
                    val renamed = actions.rename(documentId, action.title).isSuccess
                    screen.update {
                        it.copy(
                            renameVisible = false,
                            notice = if (renamed) it.notice else MoveNotice(MoveNotice.Kind.RENAME_FAILED, 0, null),
                        )
                    }
                }
            }

            DocumentAction.RetryProcessing -> {
                actions.reprocess(documentId)
            }

            is DocumentAction.ToggleSelection -> {
                screen.update { current ->
                    val selected = current.selected.toMutableSet()
                    if (!selected.add(action.pageId)) selected.remove(action.pageId)
                    current.copy(selected = selected)
                }
            }

            DocumentAction.ClearSelection -> {
                screen.update { it.copy(selected = emptySet()) }
            }

            DocumentAction.SelectAll -> {
                screen.update { current ->
                    current.copy(selected = current.pages.map { it.id }.toSet())
                }
            }

            is DocumentAction.DeleteSelected -> {
                // NonCancellable: the two steps below are one change. Leaving the screen between them (the view model is cleared)
                // would leave pages both in Trash and in the document, and their Trash rows would then be put back over them.
                viewModelScope.launch(NonCancellable + safeLaunchHandler("DocumentViewModel.onAction")) {
                    val ids = screen.value.selected.toList()
                    if (ids.isEmpty()) return@launch
                    // Into Trash first, then out of the document: a process death between the two leaves a page in both
                    // places, never in neither. The rows go; the files stay until Trash lets them go.
                    val chosen = repository.pages(documentId).filter { it.id in ids }
                    val title = repository.document(documentId)?.title.orEmpty()
                    val trashed = trash.addPages(chosen) { page -> String.format(action.titleFormat, title, page.index + 1) }
                    val removed = actions.deletePages(ids).getOrNull()
                    if (removed == null) {
                        // The deletion did not finish, so the Trash rows written for it are taken back out: a page whose row is
                        // still there only loses its Trash row, and one whose row went comes back. Undo must not re-insert it.
                        trashed.forEach { item -> trash.putBack(item.id) }
                        lastTrashed = emptyList()
                        lastDeleted = emptyList()
                        screen.update {
                            it.copy(selected = emptySet(), notice = MoveNotice(MoveNotice.Kind.DELETE_FAILED, 0, null))
                        }
                        return@launch
                    }
                    lastTrashed = trashed
                    lastDeleted = removed
                    // The notice is set here, once the pages are out of the document: the undo is offered for what did happen.
                    screen.update {
                        it.copy(
                            selected = emptySet(),
                            notice = MoveNotice(
                                MoveNotice.Kind.DELETED,
                                removed.size,
                                { putBackFromTrash(trashed) },
                            ),
                        )
                    }
                }
            }

            is DocumentAction.DuplicateSelected -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val tokens = action.pageIds.mapNotNull { actions.duplicatePage(it).getOrNull() }
                    screen.update {
                        it.copy(
                            selected = emptySet(),
                            notice = if (tokens.isEmpty()) {
                                MoveNotice(MoveNotice.Kind.DUPLICATE_FAILED, 0, null)
                            } else {
                                MoveNotice(MoveNotice.Kind.DUPLICATED, tokens.size, { undoAll(tokens) })
                            },
                        )
                    }
                }
            }

            is DocumentAction.MovePage -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    // A reorder that changed nothing (already at the end) offers nothing; one that did is taken back from the snackbar.
                    val undo = actions.movePage(documentId, action.pageId, action.delta).getOrNull() ?: return@launchSafely
                    screen.update {
                        it.copy(notice = MoveNotice(MoveNotice.Kind.PAGE_MOVED, 1, { undo.undo() }))
                    }
                }
            }

            is DocumentAction.RotatePage -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") { rotate(listOf(action.pageId), action.degrees) }
            }

            is DocumentAction.RotateSelected -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") { rotate(screen.value.selected.toList(), action.degrees) }
            }

            is DocumentAction.ResetPages -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") { resetPages(action.pageIds) }
            }

            is DocumentAction.GoToPage -> {
                screen.update { it.copy(currentPageIndex = action.index) }
            }

            DocumentAction.UndoDelete -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    // Put back from Trash in page order, so each page lands at its old place among the ones before it.
                    val trashed = lastTrashed
                    lastTrashed = emptyList()
                    lastDeleted = emptyList()
                    trashed.forEach { item -> trash.putBack(item.id) }
                }
            }

            DocumentAction.ShowFields -> {
                screen.update { it.copy(fieldsVisible = true, detailsVisible = false) }
            }

            DocumentAction.DismissFields -> {
                screen.update { it.copy(fieldsVisible = false) }
            }

            is DocumentAction.ShowMove -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val targets = repository.observeLive().first().filter { it.id != documentId }
                    screen.update {
                        it.copy(
                            moveSheet = if (action.merge) MoveSheet.MERGE else MoveSheet.PAGES,
                            moveTargets = targets,
                            detailsVisible = false,
                        )
                    }
                }
            }

            DocumentAction.DismissMove -> {
                screen.update { it.copy(moveSheet = null) }
            }

            is DocumentAction.MoveSelected -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val ids = screen.value.selected.toList()
                    screen.update { it.copy(moveSheet = null, selected = emptySet()) }
                    val target = action.target
                    val result = if (target == null) {
                        val title = repository.document(documentId)?.title.orEmpty()
                        moves.splitOff(ids, String.format(action.splitTitleFormat, title))
                    } else {
                        moves.move(ids, target)
                    }
                    val moved = result.getOrNull()
                    screen.update {
                        it.copy(
                            notice = moved?.let { done ->
                                MoveNotice(
                                    if (target == null) MoveNotice.Kind.SPLIT else MoveNotice.Kind.MOVED,
                                    done.pageCount,
                                    done.undo,
                                )
                            } ?: MoveNotice(MoveNotice.Kind.MOVE_FAILED, 0, null),
                        )
                    }
                }
            }

            is DocumentAction.SplitAtSeparators -> {
                // A cut that is already running is not started again: a second one would read the pages the first is changing.
                if (screen.value.splitting) return
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    screen.update { it.copy(detailsVisible = false, splitting = true) }
                    val result = separators.split(documentId, action.titleTemplate)
                    val cut = result.getOrNull()
                    val made = cut?.documents
                    val notice = when {
                        made == null -> MoveNotice(MoveNotice.Kind.CUT_FAILED, 0, null)

                        made.isEmpty() -> MoveNotice(MoveNotice.Kind.NO_SEPARATORS, 0, null)

                        // Undo puts the parts and the separator sheets back into this one document (1.16-04), and says so if it cannot.
                        else -> MoveNotice(MoveNotice.Kind.CUT_AT_SEPARATORS, made.size, cut.undo)
                    }
                    screen.update { it.copy(splitting = false, notice = notice) }
                }
            }

            is DocumentAction.MergeInto -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    screen.update { it.copy(moveSheet = null) }
                    val moved = moves.merge(documentId, action.target).getOrNull()
                    screen.update {
                        val merged = moved?.let { MoveNotice(MoveNotice.Kind.MERGED, it.pageCount, it.undo) }
                        it.copy(notice = merged ?: MoveNotice(MoveNotice.Kind.MERGE_FAILED, 0, null))
                    }
                }
            }

            DocumentAction.StitchSelected -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val ids = screen.value.selected.toList()
                    screen.update { it.copy(stitching = true) }
                    val result = moves.stitch(ids)
                    val done = result.getOrNull()
                    val kind = when ((result.errorOrNull() as? OsError.Failed)?.messageKey) {
                        "stitch_no_overlap" -> MoveNotice.Kind.STITCH_NO_OVERLAP
                        "stitch_ambiguous" -> MoveNotice.Kind.STITCH_AMBIGUOUS
                        else -> MoveNotice.Kind.STITCH_FAILED
                    }
                    screen.update {
                        it.copy(
                            stitching = false,
                            selected = if (done != null) emptySet() else it.selected,
                            notice = if (done !=
                                null
                            )
                                MoveNotice(MoveNotice.Kind.STITCHED, done.pageCount, done.undo)
                            else
                                MoveNotice(kind, 0, null),
                        )
                    }
                }
            }

            DocumentAction.RemoveGlareSelected -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val ids = screen.value.selected.toList()
                    screen.update { it.copy(fusing = true) }
                    val result = moves.fuseGlare(ids)
                    val done = result.getOrNull()
                    val kind = when ((result.errorOrNull() as? OsError.Failed)?.messageKey) {
                        "glare_no_match", "glare_shapes" -> MoveNotice.Kind.GLARE_NO_MATCH
                        else -> MoveNotice.Kind.GLARE_FAILED
                    }
                    screen.update {
                        it.copy(
                            fusing = false,
                            selected = if (done != null) emptySet() else it.selected,
                            notice = if (done != null) {
                                val percent = ((done.glareReduction ?: 0f) * PERCENT).toInt()
                                MoveNotice(MoveNotice.Kind.GLARE_FUSED, percent, done.undo)
                            } else {
                                MoveNotice(kind, 0, null)
                            },
                        )
                    }
                }
            }

            is DocumentAction.SetColor -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    // The colour it had is read first, so the notice's undo puts exactly that back.
                    val before = repository.document(documentId)?.color
                    if (repository.setColor(documentId, action.color).isSuccess) {
                        screen.update {
                            it.copy(notice = MoveNotice(MoveNotice.Kind.COLORED, 0, { repository.setColor(documentId, before) }))
                        }
                    }
                }
            }

            DocumentAction.NoticeShown -> {
                screen.update { it.copy(notice = null) }
            }

            is DocumentAction.SaveField -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val saved = suggestionActions.setFieldByPerson(documentId, action.fieldId, action.value)
                    screen.update { current -> current.copy(notice = fieldNotice(saved, MoveNotice.Kind.FIELD_SAVED)) }
                }
            }

            is DocumentAction.ClearField -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    val cleared = suggestionActions.clearFieldByPerson(documentId, action.fieldId)
                    screen.update { current -> current.copy(notice = fieldNotice(cleared, MoveNotice.Kind.FIELD_CLEARED)) }
                }
            }

            DocumentAction.ReadFields -> {
                viewModelScope.launchSafely("DocumentViewModel.onAction") {
                    screen.update { it.copy(fieldsReading = true) }
                    try {
                        fieldsStage.run(documentId)
                    } finally {
                        // Cleared even when the read throws: otherwise "Read again" stays disabled behind a spinner that never ends.
                        screen.update { it.copy(fieldsReading = false) }
                    }
                }
            }
        }
    }

    /**
     * Moves the document to Trash, and answers once it has. The screen closes, and says the document is in Trash, only on success.
     * The move is not cut short by the screen going away: the Trash row and the document change together, or not at all (A8b-018).
     */
    suspend fun trashDocument(): OsResult<Unit> = withContext(NonCancellable) { actions.trash(documentId) }

    /** Takes back every token, latest first. The undo failed if any one of them did, and the screen says so (A8b-019). */
    private suspend fun undoAll(tokens: List<UndoToken>): OsResult<Unit> =
        tokens.asReversed().map { it.undo() }.firstOrNull { !it.isSuccess } ?: OsResult.success(Unit)

    /** Puts [items] back from Trash. A row that could not be put back is a failed undo, not a silent one (A8b-019). */
    private suspend fun putBackFromTrash(items: List<TrashItem>): OsResult<Unit> =
        if (items.map { trash.putBack(it.id) }.all { it }) OsResult.success(Unit) else OsResult.failure(OsError.Failed("error_undo_failed"))

    /**
     * Resets every page in [ids] to the edits it was captured with, and offers one undo for all of them. A page that could not be reset
     * is left out of the undo. The reset is reachable from the selection, as the Review's Reset is from its page (A8-022).
     */
    private suspend fun resetPages(ids: List<PageId>) {
        val tokens = ids.mapNotNull { actions.resetPage(it).getOrNull() }
        screen.update {
            it.copy(
                notice = if (tokens.isEmpty()) {
                    MoveNotice(MoveNotice.Kind.RESET_FAILED, 0, null)
                } else {
                    MoveNotice(MoveNotice.Kind.RESET, tokens.size, { undoAll(tokens) })
                },
            )
        }
    }

    /** Turns [ids] by [degrees] and offers one undo for all of them; a page that could not be turned is left out of it. */
    private suspend fun rotate(ids: List<PageId>, degrees: Int) {
        val tokens = ids.mapNotNull { actions.rotatePage(it, degrees).getOrNull() }
        screen.update {
            it.copy(
                notice = if (tokens.isEmpty()) {
                    MoveNotice(MoveNotice.Kind.ROTATE_FAILED, 0, null)
                } else {
                    MoveNotice(MoveNotice.Kind.ROTATED, tokens.size, { undoAll(tokens) })
                },
            )
        }
    }

    /** How many pages the last delete removed, for the snackbar's label. */
    fun lastDeletedCount(): Int = lastDeleted.size
}
