// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderContents
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.pdf.ExternalPdfRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.domain.organize.OrganizeUndo
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ExternalPdf
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.SortKey
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The grid of stacks or the list of rows (FR-LIB-003). */
enum class LibraryLayout { GRID, LIST }

/** A sheet the library is showing. Held in state, so the ViewModel can be driven and checked without a screen. */
sealed interface LibrarySheet {
    /** Sort and filter, in one sheet. */
    data object Filter : LibrarySheet

    /** Tags for the selection: which to add and which to take off. */
    data object Tags : LibrarySheet

    /** Where the selection goes. */
    data object MoveSelection : LibrarySheet

    /** A new folder inside the folder being shown. */
    data object NewFolder : LibrarySheet

    data class RenameFolder(val folder: Folder) : LibrarySheet

    /** Where a folder goes: the folder picker, with the folder and everything in it left out (A9a-D02). */
    data class MoveFolder(val folder: Folder) : LibrarySheet

    /** Deleting a folder asks what happens to what is in it. */
    data class DeleteFolder(val folder: Folder) : LibrarySheet

    /** The colour label for the selection: one of the five, or none. */
    data object Colour : LibrarySheet

    /** The library's menu: storage, Import, Trash, From other apps, folders, Select and the list toggle (Milestone R, R.5). */
    data object Menu : LibrarySheet

    /** The files opened from other apps, to open again or take off the list (Milestone R, R.5). */
    data object Outside : LibrarySheet
}

/** What the last bulk action did, for the undo snackbar. The screen shows it and passes the token back to undo it. */
data class LibraryNotice(
    val kind: NoticeKind,
    val count: Int,
    val token: Long,
    val undoable: Boolean,
)

enum class NoticeKind {
    MOVED,
    TAGGED,
    UNTAGGED,
    PINNED,
    UNPINNED,
    COLORED,
    SHARED,
    RENAMED,
    FOLDER_DELETED,
    FOLDER_CREATED,
    FOLDER_MOVED,
    TAG_DELETED,
    FAILED,
}

data class LibraryUiState(
    val loading: Boolean = true,
    /** The grid's window: the first documents the sort and filter give, not the whole library. */
    val documents: List<Document> = emptyList(),
    /** The pinned documents the filter lets through, shown in their own row above the grid. */
    val pinned: List<Document> = emptyList(),
    /** How many unpinned documents the filter lets through in all; the grid asks for more while there are more. */
    val total: Int = 0,
    val trashCount: Int = 0,
    val libraryBytes: Long = 0,
    /** Every live document in the library, in every folder: the count beside [libraryBytes] at the top level. */
    val libraryCount: Int = 0,
    /** A capture session that survived process death, offered for recovery (FR-CAP-011). */
    val recoverableDraft: Document? = null,
    /** The document the undo snackbar would restore, if one was just trashed. */
    val lastTrashed: Document? = null,
    /** How many documents the last trash took, for the snackbar's words. */
    val lastTrashedCount: Int = 0,
    /** The documents the last trash took, which the snackbar's Undo restores. */
    val lastTrashedIds: List<DocumentId> = emptyList(),
    /** The unfinished scan just discarded to Trash, for its snackbar ("Scan of 4 pages in Trash", Undo); null otherwise. */
    val discardedScan: Document? = null,
    /** The documents chosen by a long press, in the order they were chosen (M1 1.18-03). */
    val selected: List<DocumentId> = emptyList(),
    /** How many documents were just merged into one, for the undo snackbar; null when none were. */
    val justMerged: Int? = null,
    /**
     * The selection that holds a PDF, in the order chosen, for the merge screen to read and merge (DF1-014); null otherwise. The screen
     * takes it once, with [LibraryAction.PdfMergeOpened].
     */
    val pdfMerge: List<DocumentId>? = null,
    /** The folder being shown; null is the top level. */
    val folder: FolderId? = null,
    /** The folders from the top level down to [folder], for the breadcrumb. */
    val breadcrumb: List<Folder> = emptyList(),
    /** The folders directly inside [folder], shown as tiles above the documents. */
    val subfolders: List<Folder> = emptyList(),
    /** Every folder, flat, for the folder picker, which indents them by depth. */
    val folders: List<Folder> = emptyList(),
    /** Every tag, for the filter sheet and the tag picker. */
    val tags: List<Tag> = emptyList(),
    /** For each tag, how many of the selected documents carry it. */
    val selectedTagCounts: Map<TagId, Int> = emptyMap(),
    val filter: LibraryFilter = LibraryFilter.None,
    val sort: LibrarySort = LibrarySort(),
    val layout: LibraryLayout = LibraryLayout.GRID,
    val sheet: LibrarySheet? = null,
    val notice: LibraryNotice? = null,
    /** How many documents of each type are in the library, for the type chips (Milestone R, R.5). */
    val typeCounts: Map<DocumentType, Int> = emptyMap(),
    /** How many suggestions are waiting for a look, for the strip above the documents (Milestone R, N2). */
    val pendingSuggestions: Int = 0,
    /** The titles more than one listed document shares, with how many, for the same-name rule (Milestone R, R.5). */
    val sharedNames: Map<String, Int> = emptyMap(),
    /** True from "Select" in the library menu until the selection is cleared, even before anything is chosen. */
    val choosing: Boolean = false,
    /** The newest camera scan in the library, listed or not, for the Continue button: a pinned or an older scan still gets one. */
    val newestCameraScan: Document? = null,
) {
    /** True while a selection is being made: something is chosen, or the person chose to choose (Select in the menu). */
    val selecting: Boolean get() = selected.isNotEmpty() || choosing

    /** True when a tag, colour or type is chosen, so the list covers every folder. */
    val filtering: Boolean get() = filter.isFiltering

    /** More documents are waiting than the grid has loaded. */
    val hasMore: Boolean get() = documents.size < total

    val isEmpty: Boolean
        get() = !loading && documents.isEmpty() && pinned.isEmpty() && subfolders.isEmpty() &&
            recoverableDraft == null && !filtering && folder == null && total == 0
}

sealed interface LibraryAction {
    data class TrashDocument(val id: DocumentId) : LibraryAction

    /** Adds a document to the selection, or takes it out (M1 1.18-03). */
    data class ToggleSelected(val id: DocumentId) : LibraryAction
    data object ClearSelection : LibraryAction

    /** Moves every selected document to the trash, with one undo. */
    data object TrashSelected : LibraryAction

    /** Puts the pages of every selected document, in the order they were chosen, into the first one chosen. */
    data object MergeSelected : LibraryAction
    data object UndoMerge : LibraryAction
    data object DismissMerge : LibraryAction

    /** The screen has taken [LibraryUiState.pdfMerge] and opened the merge with it. */
    data object PdfMergeOpened : LibraryAction

    /**
     * Restores [ids]. The snackbar carries them: it outlives the state that showed it (the screen dismisses that state as soon as
     * the snackbar is up), so an undo that read the state back would find nothing to restore.
     */
    data class UndoTrash(val ids: List<DocumentId>) : LibraryAction
    data object DismissUndo : LibraryAction
    data class DiscardDraft(val id: DocumentId) : LibraryAction

    /** Runs the render, thumbnail and text steps again for a document whose last run failed (FR-LIB-008). */
    data class Retry(val id: DocumentId) : LibraryAction

    /** Shows [folder] (null for the top level). Clears the selection. */
    data class OpenFolder(val folder: FolderId?) : LibraryAction

    /** Replaces the filter. The folder in it is kept, so clearing a tag returns to the folder that was open. */
    data class ChangeFilter(val filter: LibraryFilter) : LibraryAction

    /** Replaces the order, and keeps it for the next launch. */
    data class ChangeSort(val sort: LibrarySort) : LibraryAction

    /** Switches between the grid and the list, and keeps the choice for the next launch (FR-LIB-003). */
    data class ChangeLayout(val layout: LibraryLayout) : LibraryAction

    /** The grid reached its end: ask for the next window. */
    data object LoadMore : LibraryAction

    data class OpenSheet(val sheet: LibrarySheet) : LibraryAction
    data object DismissSheet : LibraryAction

    /** Adds [add] and takes [remove] off every selected document, with one undo (FR-LIB-004). */
    data class TagSelection(val add: List<TagId>, val remove: List<TagId>) : LibraryAction

    /** Makes a tag, for the tag picker's "New tag" field. */
    data class CreateTag(val name: String) : LibraryAction

    /** Moves every selected document into [folder] (null for the top level), with one undo. */
    data class MoveSelection(val folder: FolderId?) : LibraryAction

    /** Pins or unpins every selected document, with one undo. */
    data class PinSelection(val pinned: Boolean) : LibraryAction

    /** Gives every selected document a colour label, or clears it for null, with one undo (FR-LIB-002). */
    data class ColorSelection(val color: DocumentColor?) : LibraryAction

    /** Makes a folder in the folder being shown. */
    data class CreateFolder(val name: String) : LibraryAction
    data class RenameFolder(val id: FolderId, val name: String) : LibraryAction

    /** Moves a folder under [parent] (null for the top level). Undo puts it back under the folder it was in (A9a-D02). */
    data class MoveFolder(val id: FolderId, val parent: FolderId?) : LibraryAction

    /** Deletes a folder; [contents] says what happens to what is in it. */
    data class DeleteFolder(val id: FolderId, val contents: FolderContents) : LibraryAction

    data class DeleteTag(val id: TagId) : LibraryAction

    /** Takes back the bulk action the notice with [token] reports. */
    data class UndoNotice(val token: Long) : LibraryAction
    data object DismissNotice : LibraryAction

    /** Starts choosing documents from the library menu's Select, before any is chosen (Milestone R, R.5). */
    data object BeginChoosing : LibraryAction

    /**
     * Renames each listed document that shares [title] to its first line of text, as one action with one undo (Milestone R, R.5).
     * A document with no first line, or a sensitive one, keeps its name.
     */
    data class RenameShared(val title: String) : LibraryAction
}

/**
 * The library's ViewModel, and the shape every injected ViewModel in this app follows (1.1-19 step 5).
 *
 * **Its dependencies come from the graph, not from the screen.** `@Inject` + `@ViewModelKey` +
 * `@ContributesIntoMap` is what makes `osViewModel<LibraryViewModel>()` work with no lambda and no
 * parameters: the compiler aggregates this class into the graph's ViewModel map, and
 * `OpenScannerViewModelFactory` looks it up by class. `ViewModelFactoryTest` proves that chain end to end
 * rather than assuming it.
 *
 * **`binding<ViewModel>()` is required, not decoration.** Without it `@ContributesIntoMap` binds a
 * ViewModel under its *immediate* parent type, so one with an intermediate base class is registered
 * under that base and `create(MyViewModel::class)` finds nothing.
 *
 * ## The listing is a window, not the library (FR-LIB-003)
 *
 * The grid asks the database for [LibraryUiState.documents] by sort and filter, and a count of rows; it grows that count when the
 * person reaches the end ([LibraryAction.LoadMore]). A 1,000-document library reads a screenful at a time, and a change anywhere
 * in the database re-reads only the window on screen.
 *
 * ## Why `@Inject` is at class level here, and was not on the constructor
 *
 * Metro's examples write `class X @Inject constructor(...)`, and **ktlint rejects that form twice** —
 * `Expected newline before annotation` and `Expected newline after last annotation`. ViewModels with
 * parameters keep the eight-space shape the rest of the app uses; see `DocumentViewModel`.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class LibraryViewModel(
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val moves: PageMoves,
    private val folders: FolderRepository,
    private val tags: TagRepository,
    private val organize: OrganizeActions,
    private val viewSettings: TypedSettingsStore<LibraryViewSettings>,
    private val outside: ExternalPdfRepository,
    /** The one Trash (Milestone R D3): the Trash chip counts everything in it, not only documents. */
    private val trash: TrashRepository,
    /** The suggestions waiting for a look: the library's strip reads their count (Milestone R, N2). */
    private val suggestions: SuggestionRepository,
) : ViewModel() {
    private val lastTrashed = MutableStateFlow<List<Document>>(emptyList())

    /** The unfinished scan just discarded to Trash, which the snackbar's Undo puts back as the Continue card. */
    private val discardedScan = MutableStateFlow<Document?>(null)

    /**
     * The PDFs other apps shared with OpenScanner to be read, most recent first (M3 3.2, FR-VWR-008). Shown under the documents, so
     * a file opened from Gmail or the Files app is one tap away the next time.
     */
    val recentOutside: StateFlow<List<ExternalPdf>> = outside.observeRecent().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    /** Takes [uri] off the list of PDFs opened from outside. Nothing in the library or the file is touched. */
    fun forgetOutside(uri: String) {
        launchGuarded { outside.forget(uri) }
    }

    /** The selection and the merge just made: what the screen is doing rather than what the library holds. */
    private data class Selection(
        val selected: List<DocumentId> = emptyList(),
        val merged: Int? = null,
        /** A selection with a PDF in it, waiting for the merge screen (DF1-014). */
        val pdfMerge: List<DocumentId>? = null,
        /** Select was chosen in the menu: the selection bar shows before anything is chosen. */
        val choosing: Boolean = false,
    )

    private val selection = MutableStateFlow(Selection())
    private var mergeUndo: (suspend () -> Unit)? = null

    /** The transient parts of the screen: the sheet and the notice. */
    private data class Transient(
        val sheet: LibrarySheet? = null,
        val notice: LibraryNotice? = null,
    )

    private val transient = MutableStateFlow(Transient())

    /** The undo of the last bulk action, kept until the next one replaces it. Only the latest notice can be undone. */
    private var pendingUndo: OrganizeUndo? = null
    private var noticeToken = 0L

    /** Where the listing is: its folder and filter, its order, and how many rows the grid has asked for. */
    private data class Nav(
        val filter: LibraryFilter = LibraryFilter.None,
        val sort: LibrarySort = LibrarySort(),
        val window: Int = INITIAL_WINDOW,
    )

    private val nav = MutableStateFlow(Nav())
    private val layout = MutableStateFlow(LibraryLayout.GRID)

    init {
        // The stored choices are read once and again whenever they change; this ViewModel is the only writer while it lives.
        viewModelScope.launchSafely("LibraryViewModel.init") {
            viewSettings.flow.collect { stored ->
                layout.value = if (stored.layout == LibraryViewSettings.LAYOUT_LIST) LibraryLayout.LIST else LibraryLayout.GRID
                nav.update { it.copy(sort = stored.toSort()) }
            }
        }
        // A library read before first lines existed gets them in batches, when it opens (Milestone R, R.5). The count is bounded, so
        // a library that is still changing cannot keep this running; the rest is picked up the next time the library opens.
        viewModelScope.launchSafely("LibraryViewModel.init") {
            repeat(FIRST_LINE_ROUNDS) {
                if (repository.backfillFirstLines() == 0) return@launchSafely
            }
        }
    }

    /** The pinned row and the grid's window, re-read whenever the navigation or the database changes. */
    private val listing: Flow<Listing> = nav.flatMapLatest { n ->
        combine(
            repository.observeLibraryPinned(n.sort, n.filter),
            repository.observeLibraryWindow(n.sort, n.filter, n.window, offset = 0),
            repository.observeLibraryCount(n.filter),
        ) { pinned, window, total -> Listing(pinned, window, total) }
    }

    /** The library's totals, which the menu, the chips and the strip read: storage, counts by type, and the suggestions waiting. */
    private val header: Flow<Header> = combine(
        repository.observeLibraryBytes(),
        repository.observeLiveCount(),
        repository.observeTypeCounts(),
        suggestions.observePendingCount(),
        // The newest camera scan whatever the sort or the window, so the Continue button never depends on what the grid loaded.
        repository.observeNewestCameraScan(),
    ) { bytes, count, types, pending, newestScan -> Header(bytes, count, types, pending, newestScan) }

    /** The parts of the state that are not the document list. */
    private val places: Flow<Places> = combine(
        // Counted by the database, not by merging every trashed row on each library change (A9-X04).
        trash.observeTotalCount(),
        header,
        repository.observeDrafts(),
        combine(lastTrashed, discardedScan) { justTrashed, scan -> justTrashed to scan },
        folders.observeAll(),
    ) { inTrash, totals, drafts, (justTrashed, scan), all ->
        Places(
            trashCount = inTrash,
            libraryBytes = totals.bytes,
            libraryCount = totals.count,
            typeCounts = totals.types,
            pendingSuggestions = totals.pending,
            newestCameraScan = totals.newestScan,
            // A session that took no pages (the camera opened and closed) is not a scan to resume: offering
            // "0 pages · keep going" was the card's only content in that case.
            draft = drafts.firstOrNull { it.pageCount > 0 },
            justTrashed = justTrashed,
            discardedScan = scan,
            folders = all,
        )
    }

    /** The selection, the transient screen state and the layout, with the selection's tag counts. */
    private val chosen: Flow<Chosen> = combine(
        selection,
        transient,
        layout,
        selection.map { it.selected }.distinctUntilChanged().flatMapLatest { ids ->
            flow { emit(tags.countsOf(ids)) }
        },
    ) { chosenSelection, t, view, counts -> Chosen(chosenSelection, t, view, counts) }

    val state: StateFlow<LibraryUiState> = combine(
        nav,
        listing,
        places,
        chosen,
        tags.observeAll(),
    ) { n, listed, place, now, tagRows ->
        val folderNow = n.filter.folder
        LibraryUiState(
            loading = false,
            documents = listed.window,
            pinned = listed.pinned,
            total = listed.total,
            trashCount = place.trashCount,
            libraryBytes = place.libraryBytes,
            libraryCount = place.libraryCount,
            typeCounts = place.typeCounts,
            pendingSuggestions = place.pendingSuggestions,
            newestCameraScan = place.newestCameraScan,
            sharedNames = sharedTitles(listed.pinned + listed.window),
            choosing = now.selection.choosing,
            recoverableDraft = place.draft,
            lastTrashed = place.justTrashed.firstOrNull(),
            lastTrashedCount = place.justTrashed.size,
            lastTrashedIds = place.justTrashed.map { it.id },
            discardedScan = place.discardedScan,
            // The selection is cleared by every action that changes what is listed (folder, filter, a bulk action), so it never
            // refers to a row the screen cannot show.
            selected = now.selection.selected,
            justMerged = now.selection.merged,
            pdfMerge = now.selection.pdfMerge,
            folder = folderNow,
            breadcrumb = breadcrumbOf(folderNow, place.folders),
            subfolders = place.folders.filter { it.parentId == folderNow },
            folders = place.folders,
            tags = tagRows,
            selectedTagCounts = now.counts,
            filter = n.filter,
            sort = n.sort,
            layout = now.layout,
            sheet = now.transient.sheet,
            notice = now.transient.notice,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(),
    )

    fun onAction(action: LibraryAction) {
        launchGuarded {
            when (action) {
                is LibraryAction.TrashDocument -> {
                    val document = repository.document(action.id)
                    // A trash that failed is not offered for Undo: the snackbar would restore a document that never left the library.
                    val trashed = actions.trash(action.id).isSuccess
                    // A chosen document that went to Trash is no longer chosen: a bulk action would otherwise reach it from the selection,
                    // since a card's own Trash works while documents are chosen.
                    if (trashed) selection.update { it.copy(selected = it.selected - action.id) }
                    lastTrashed.value = if (trashed) listOfNotNull(document) else emptyList()
                    if (!trashed) notify(NoticeKind.FAILED, 0, undo = null)
                }

                is LibraryAction.UndoTrash -> {
                    // A document that does not come back is said, rather than left in Trash after its Undo went quietly.
                    val restored = action.ids.count { id -> actions.restore(id).isSuccess }
                    if (restored < action.ids.size) notify(NoticeKind.FAILED, 0, undo = null)
                }

                LibraryAction.DismissUndo -> {
                    lastTrashed.value = emptyList()
                    discardedScan.value = null
                }

                is LibraryAction.ToggleSelected -> {
                    selection.update {
                        val chosenIds = if (action.id in it.selected) it.selected - action.id else it.selected + action.id
                        it.copy(selected = chosenIds)
                    }
                }

                LibraryAction.ClearSelection -> {
                    selection.update { it.copy(selected = emptyList(), choosing = false) }
                }

                LibraryAction.TrashSelected -> {
                    val ids = selection.value.selected
                    val documents = ids.mapNotNull { repository.document(it) }
                    // Only the documents whose trash succeeded are offered for Undo; one that failed is still in the library.
                    val trashed = ids.filter { actions.trash(it).isSuccess }.toSet()
                    selection.update { it.copy(selected = emptyList(), choosing = false) }
                    lastTrashed.value = documents.filter { it.id in trashed }
                    if (trashed.isEmpty() && ids.isNotEmpty()) notify(NoticeKind.FAILED, 0, undo = null)
                }

                LibraryAction.MergeSelected -> {
                    val ids = selection.value.selected
                    val target = ids.firstOrNull() ?: return@launchGuarded
                    // Moving pages only takes scan pages, so a selection that holds a PDF goes to the merge screen, which reads each
                    // document in the order chosen (DF1-014).
                    val chosen = ids.mapNotNull { repository.document(it) }
                    if (chosen.any { it.kind == DocumentKind.PDF }) {
                        selection.update { Selection(pdfMerge = ids) }
                        return@launchGuarded
                    }
                    // Each source is merged in turn, so the pages land in the order the documents were chosen; the undo
                    // takes them back in reverse.
                    val undos = ids.drop(1).mapNotNull { source -> moves.merge(source, target).getOrNull()?.undo }
                    mergeUndo = if (undos.isEmpty()) null else suspend { undos.asReversed().forEach { it() } }
                    if (undos.isEmpty()) {
                        // Nothing was merged, so there is nothing to undo: say so, rather than clear the selection with no notice.
                        selection.update { Selection() }
                        notify(NoticeKind.FAILED, 0, undo = null)
                    } else {
                        selection.update { Selection(merged = undos.size + 1) }
                    }
                }

                LibraryAction.UndoMerge -> {
                    mergeUndo?.invoke()
                    mergeUndo = null
                    selection.update { it.copy(merged = null) }
                }

                LibraryAction.DismissMerge -> {
                    // Only the notice goes: the snackbar is still up, and its Undo runs the merge's undo, kept until the next merge.
                    selection.update { it.copy(merged = null) }
                }

                LibraryAction.PdfMergeOpened -> {
                    selection.update { it.copy(pdfMerge = null) }
                }

                is LibraryAction.Retry -> {
                    actions.reprocess(action.id)
                }

                is LibraryAction.DiscardDraft -> {
                    // To Trash, not purged (Y1 + Y2): the scan leaves the Continue card at once, and Undo, or Put back for 30
                    // days, makes it the unfinished scan again. Its files never move.
                    val draft = repository.document(action.id)
                    // A discard that failed leaves the scan on the desk, so it is not offered for Undo as if it were in Trash.
                    if (actions.trash(action.id).isSuccess) {
                        discardedScan.value = draft
                    } else {
                        notify(NoticeKind.FAILED, 0, undo = null)
                    }
                }

                is LibraryAction.OpenFolder -> {
                    selection.update { it.copy(selected = emptyList(), choosing = false) }
                    nav.update { it.copy(filter = it.filter.copy(folder = action.folder), window = INITIAL_WINDOW) }
                }

                is LibraryAction.ChangeFilter -> {
                    selection.update { it.copy(selected = emptyList(), choosing = false) }
                    nav.update { it.copy(filter = action.filter, window = INITIAL_WINDOW) }
                }

                is LibraryAction.ChangeSort -> {
                    // The order decides which documents the window shows, so a chosen document it moves out of the window is not left
                    // chosen where the screen cannot show it (as a filter change does).
                    selection.update { it.copy(selected = emptyList(), choosing = false) }
                    nav.update { it.copy(sort = action.sort) }
                    viewSettings.update { it.copy(sortKey = action.sort.key.name, descending = action.sort.descending) }
                }

                is LibraryAction.ChangeLayout -> {
                    layout.value = action.layout
                    viewSettings.update {
                        it.copy(
                            layout = if (action.layout == LibraryLayout.LIST) {
                                LibraryViewSettings.LAYOUT_LIST
                            } else {
                                LibraryViewSettings.LAYOUT_GRID
                            },
                        )
                    }
                }

                LibraryAction.LoadMore -> {
                    nav.update { it.copy(window = it.window + PAGE) }
                }

                is LibraryAction.OpenSheet -> {
                    transient.update { it.copy(sheet = action.sheet) }
                }

                LibraryAction.DismissSheet -> {
                    transient.update { it.copy(sheet = null) }
                }

                is LibraryAction.TagSelection -> {
                    tagSelection(action.add, action.remove)
                }

                is LibraryAction.CreateTag -> {
                    // The picker's field is cleared as soon as Add is tapped, so a tag that could not be made is said here, not left silent.
                    if (!organize.createTag(action.name).isSuccess) notify(NoticeKind.FAILED, 0, undo = null)
                }

                is LibraryAction.MoveSelection -> {
                    moveSelection(action.folder)
                }

                is LibraryAction.PinSelection -> {
                    pinSelection(action.pinned)
                }

                is LibraryAction.ColorSelection -> {
                    colorSelection(action.color)
                }

                is LibraryAction.CreateFolder -> {
                    val result = organize.createFolder(action.name, nav.value.filter.folder)
                    if (result.isSuccess) {
                        transient.update { it.copy(sheet = null) }
                        notify(NoticeKind.FOLDER_CREATED, 0, undo = null)
                    } else {
                        notify(NoticeKind.FAILED, 0, undo = null)
                    }
                }

                is LibraryAction.RenameFolder -> {
                    val result = organize.renameFolder(action.id, action.name)
                    if (result.isSuccess) transient.update { it.copy(sheet = null) } else notify(NoticeKind.FAILED, 0, undo = null)
                }

                is LibraryAction.DeleteFolder -> {
                    deleteFolder(action.id, action.contents)
                }

                is LibraryAction.MoveFolder -> {
                    moveFolder(action.id, action.parent)
                }

                is LibraryAction.DeleteTag -> {
                    val undo = organize.deleteTag(action.id).getOrNull()
                    if (undo != null) notify(NoticeKind.TAG_DELETED, 0, undo) else notify(NoticeKind.FAILED, 0, undo = null)
                }

                is LibraryAction.UndoNotice -> {
                    if (action.token == noticeToken) {
                        pendingUndo?.undo()
                        pendingUndo = null
                        transient.update { it.copy(notice = null) }
                    }
                }

                LibraryAction.DismissNotice -> {
                    transient.update { it.copy(notice = null) }
                }

                LibraryAction.BeginChoosing -> {
                    selection.update { it.copy(choosing = true) }
                }

                is LibraryAction.RenameShared -> {
                    renameShared(action.title)
                }
            }
        }
    }

    /**
     * Runs one library action on the view model's scope. A write that throws (a database read that fails, a settings file the disk
     * refuses for a reason other than an IO error) is said as a failed notice; it is not left to end the app (A9c-X03). Cancellation
     * is passed on, so a view model that is cleared still stops its work.
     */
    private fun launchGuarded(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                notify(NoticeKind.FAILED, 0, undo = null)
            }
        }
    }

    // ---------------------------------------------------------------- bulk actions (FR-LIB-004)

    /** Closes the sheet that asked for a bulk action which had nothing to act on, so it does not stay open after a pick. */
    private fun closeSheet() {
        transient.update { it.copy(sheet = null) }
    }

    private suspend fun tagSelection(add: List<TagId>, remove: List<TagId>) {
        val ids = selection.value.selected
        if (ids.isEmpty()) {
            closeSheet()
            return
        }
        // Apply with nothing added or taken off has nothing to report: the sheet closes without a notice.
        if (add.isEmpty() && remove.isEmpty()) {
            closeSheet()
            return
        }
        val parts = listOfNotNull(
            if (add.isNotEmpty()) organize.tagDocuments(ids, add).getOrNull() else null,
            if (remove.isNotEmpty()) organize.untagDocuments(ids, remove).getOrNull() else null,
        )
        selection.update { it.copy(selected = emptyList(), choosing = false) }
        transient.update { it.copy(sheet = null) }
        if (parts.isEmpty()) {
            notify(NoticeKind.FAILED, 0, undo = null)
        } else {
            val kind = if (add.isNotEmpty()) NoticeKind.TAGGED else NoticeKind.UNTAGGED
            notify(kind, ids.size, OrganizeUndo.combined(parts, ids.size))
        }
    }

    private suspend fun moveSelection(folder: FolderId?) {
        val ids = selection.value.selected
        if (ids.isEmpty()) {
            closeSheet()
            return
        }
        val undo = organize.moveDocuments(ids, folder).getOrNull()
        selection.update { it.copy(selected = emptyList(), choosing = false) }
        transient.update { it.copy(sheet = null) }
        if (undo != null) notify(NoticeKind.MOVED, ids.size, undo) else notify(NoticeKind.FAILED, 0, undo = null)
    }

    private suspend fun pinSelection(pinned: Boolean) {
        val ids = selection.value.selected
        if (ids.isEmpty()) return
        val undo = organize.setPinned(ids, pinned).getOrNull()
        selection.update { it.copy(selected = emptyList(), choosing = false) }
        if (undo != null) {
            notify(if (pinned) NoticeKind.PINNED else NoticeKind.UNPINNED, ids.size, undo)
        } else {
            notify(NoticeKind.FAILED, 0, undo = null)
        }
    }

    private suspend fun colorSelection(color: DocumentColor?) {
        val ids = selection.value.selected
        if (ids.isEmpty()) return
        val undo = organize.setColor(ids, color).getOrNull()
        selection.update { it.copy(selected = emptyList(), choosing = false) }
        transient.update { it.copy(sheet = null) }
        if (undo != null) notify(NoticeKind.COLORED, ids.size, undo) else notify(NoticeKind.FAILED, 0, undo = null)
    }

    private suspend fun moveFolder(id: FolderId, parent: FolderId?) {
        // Read before the folder moves: the undo puts it back under the folder it was in.
        val before = state.value.folders.firstOrNull { it.id == id }?.parentId
        // The domain refuses a folder inside itself or one of its own subfolders, and a name the new parent already has.
        val result = organize.moveFolder(id, parent)
        transient.update { it.copy(sheet = null) }
        if (result.isSuccess) {
            notify(NoticeKind.FOLDER_MOVED, 0, OrganizeUndo(0) { organize.moveFolder(id, before) })
        } else {
            notify(NoticeKind.FAILED, 0, undo = null)
        }
    }

    private suspend fun deleteFolder(id: FolderId, contents: FolderContents) {
        // Read before the folder goes: its parent is where the contents of a kept folder now are, so the list moves there, not to the top.
        val parent = state.value.folders.firstOrNull { it.id == id }?.parentId
        val undo = organize.deleteFolder(id, contents).getOrNull()
        transient.update { it.copy(sheet = null) }
        if (undo != null) {
            notify(NoticeKind.FOLDER_DELETED, undo.documentCount, undo)
        } else {
            notify(NoticeKind.FAILED, 0, undo = null)
        }
        // The folder being shown is gone: the list goes up one level, to the folder it sat in (the top level for a top-level folder).
        if (nav.value.filter.folder == id) {
            nav.update { it.copy(filter = it.filter.copy(folder = parent)) }
        }
    }

    /**
     * Renames every listed document called [title] to its first line of text (Milestone R, R.5, the same-name rule), as one action
     * with one undo that puts each old name back. A document with no first line, or a sensitive one, keeps its name, and so does one
     * whose first line is the name already.
     */
    private suspend fun renameShared(title: String) {
        val listed = state.value
        val renames = (listed.pinned + listed.documents)
            .filter { it.title.trim() == title && !it.sensitive }
            .mapNotNull { document -> visibleFirstLine(document)?.let { line -> document to line } }
            .filter { (document, line) -> line != document.title }
        if (renames.isEmpty()) return
        val previous = mutableListOf<Pair<DocumentId, String>>()
        renames.forEach { (document, line) ->
            if (repository.rename(document.id, line).isSuccess) previous += document.id to document.title
        }
        if (previous.isEmpty()) {
            notify(NoticeKind.FAILED, 0, undo = null)
            return
        }
        val undo = OrganizeUndo(previous.size) {
            previous.forEach { (id, name) -> repository.rename(id, name) }
        }
        notify(NoticeKind.RENAMED, previous.size, undo)
    }

    /** Records the notice the snackbar shows, and keeps [undo] as the one a tap on Undo runs. */
    private fun notify(kind: NoticeKind, count: Int, undo: OrganizeUndo?) {
        pendingUndo = undo
        noticeToken++
        transient.update { it.copy(notice = LibraryNotice(kind, count, noticeToken, undoable = undo != null)) }
    }

    private companion object {
        /** How many documents the grid loads to begin with, and how many more each time the end is reached. */
        const val INITIAL_WINDOW = 120
        const val PAGE = 120

        /** How many batches of first lines the library reads when it opens: 50 batches of 200 documents is a 10,000-document library. */
        const val FIRST_LINE_ROUNDS = 50
    }

    /** The listing as the database gave it: the pinned row, the window of the grid, and the count behind it. */
    private data class Listing(val pinned: List<Document>, val window: List<Document>, val total: Int)

    private data class Header(
        val bytes: Long,
        val count: Int,
        val types: Map<DocumentType, Int>,
        val pending: Int,
        val newestScan: Document?,
    )

    private data class Places(
        val trashCount: Int,
        val libraryBytes: Long,
        val libraryCount: Int,
        val typeCounts: Map<DocumentType, Int>,
        val pendingSuggestions: Int,
        val newestCameraScan: Document?,
        val draft: Document?,
        val justTrashed: List<Document>,
        val discardedScan: Document?,
        val folders: List<Folder>,
    )

    private data class Chosen(
        val selection: Selection,
        val transient: Transient,
        val layout: LibraryLayout,
        val counts: Map<TagId, Int>,
    )
}

/** The folders from the top level down to [folder], inclusive; empty for the top level. Walks [all] in memory, so a rename shows at once. */
internal fun breadcrumbOf(folder: FolderId?, all: List<Folder>): List<Folder> {
    if (folder == null) return emptyList()
    val byId = all.associateBy { it.id }
    val chain = ArrayList<Folder>()
    var cursor = byId[folder]
    while (cursor != null && chain.size < MAX_BREADCRUMB) {
        chain += cursor
        cursor = cursor.parentId?.let(byId::get)
    }
    return chain.asReversed().toList()
}

/** Bounds the walk up the tree, so a corrupt one cannot loop; a real tree is never this deep. */
private const val MAX_BREADCRUMB = 64

/** The order the settings hold, as the model's type; an unknown key from a newer build falls back to the default. */
internal fun LibraryViewSettings.toSort(): LibrarySort = LibrarySort(
    key = runCatching { SortKey.valueOf(sortKey) }.getOrDefault(SortKey.MODIFIED),
    descending = descending,
)
