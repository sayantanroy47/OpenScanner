// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The library's state (FR-LIB-001, FR-LIB-005, FR-CAP-011).
 *
 * One immutable StateFlow and an onAction; the ViewModel never does long work itself and never
 * touches storage directly (ARD 6). Its dependencies arrive through the constructor, so a test
 * builds it with a fake repository.
 */
data class LibraryUiState(
    val loading: Boolean = true,
    val documents: List<Document> = emptyList(),
    val trashCount: Int = 0,
    val libraryBytes: Long = 0,
    /** A capture session that survived process death, offered for recovery (FR-CAP-011). */
    val recoverableDraft: Document? = null,
    /** The document the undo snackbar would restore, if one was just trashed. */
    val lastTrashed: Document? = null,
    /** How many documents the last trash took, for the snackbar's words. */
    val lastTrashedCount: Int = 0,
    /** The documents the last trash took, which the snackbar's Undo restores. */
    val lastTrashedIds: List<DocumentId> = emptyList(),
    /** The documents chosen by a long press, in the order they were chosen (M1 1.18-03). */
    val selected: List<DocumentId> = emptyList(),
    /** How many documents were just merged into one, for the undo snackbar; null when none were. */
    val justMerged: Int? = null,
) {
    val selecting: Boolean get() = selected.isNotEmpty()

    val isEmpty: Boolean get() = !loading && documents.isEmpty() && recoverableDraft == null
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
    /**
     * Restores [ids]. The snackbar carries them: it outlives the state that showed it (the screen dismisses that state as soon as
     * the snackbar is up), so an undo that read the state back would find nothing to restore.
     */
    data class UndoTrash(val ids: List<DocumentId>) : LibraryAction
    data object DismissUndo : LibraryAction
    data class DiscardDraft(val id: DocumentId) : LibraryAction

    /** Runs the render, thumbnail and text steps again for a document whose last run failed (FR-LIB-008). */
    data class Retry(val id: DocumentId) : LibraryAction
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
 * ## Why `@Inject` is at class level here, and was not on the constructor
 *
 * Metro's examples write `class X @Inject constructor(...)`, and **ktlint rejects that form twice** —
 * `Expected newline before annotation` and `Expected newline after last annotation`. Putting `@Inject` on
 * its own line satisfies ktlint and then trips `indent`, which indents a class body with a multi-line
 * header by eight rather than four. A *parameterless* ViewModel like this one has neither problem: with
 * no constructor parameter list there is no multi-line header, so the class-level form is clean and the
 * body keeps its normal indentation. ViewModels **with** parameters still need the eight-space shape —
 * `DocumentViewModel` has it, and the reasoning is repeated there.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class LibraryViewModel(
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val moves: PageMoves,
) : ViewModel() {
    private val lastTrashed = MutableStateFlow<List<Document>>(emptyList())

    /** The selection and the merge just made: what the screen is doing rather than what the library holds. */
    private data class Selection(val selected: List<DocumentId> = emptyList(), val merged: Int? = null)

    private val selection = MutableStateFlow(Selection())
    private var mergeUndo: (suspend () -> Unit)? = null

    /** The parts of the state that are not the document list (combine takes five flows at most). */
    private data class Chrome(
        val trashCount: Int,
        val libraryBytes: Long,
        val draft: Document?,
        val justTrashed: List<Document>,
        val selection: Selection,
    )

    private val chrome = combine(
        repository.observeTrash(),
        repository.observeLibraryBytes(),
        repository.observeDrafts(),
        lastTrashed,
        selection,
    ) { trash, totalBytes, drafts, justTrashed, chosen ->
        Chrome(
            trashCount = trash.size,
            libraryBytes = totalBytes,
            // A session that took no pages (the camera opened and closed) is not a scan to resume: offering
            // "0 pages · keep going" was the card's only content in that case.
            draft = drafts.firstOrNull { it.pageCount > 0 },
            justTrashed = justTrashed,
            selection = chosen,
        )
    }

    val state: StateFlow<LibraryUiState> = combine(
        repository.observeRecent(LIBRARY_LIMIT),
        chrome,
    ) { documents, chromeState ->
        LibraryUiState(
            loading = false,
            documents = documents,
            trashCount = chromeState.trashCount,
            libraryBytes = chromeState.libraryBytes,
            recoverableDraft = chromeState.draft,
            lastTrashed = chromeState.justTrashed.firstOrNull(),
            lastTrashedCount = chromeState.justTrashed.size,
            lastTrashedIds = chromeState.justTrashed.map { it.id },
            // A document that left the library (trashed elsewhere, merged) leaves the selection too.
            selected = chromeState.selection.selected.filter { id -> documents.any { it.id == id } },
            justMerged = chromeState.selection.merged,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(),
    )

    fun onAction(action: LibraryAction) {
        viewModelScope.launch {
            when (action) {
                is LibraryAction.TrashDocument -> {
                    val document = repository.document(action.id)
                    actions.trash(action.id)
                    lastTrashed.value = listOfNotNull(document)
                }

                is LibraryAction.UndoTrash -> {
                    action.ids.forEach { id -> actions.restore(id) }
                }

                LibraryAction.DismissUndo -> {
                    lastTrashed.value = emptyList()
                }

                is LibraryAction.ToggleSelected -> {
                    selection.update {
                        val chosen = if (action.id in it.selected) it.selected - action.id else it.selected + action.id
                        it.copy(selected = chosen)
                    }
                }

                LibraryAction.ClearSelection -> {
                    selection.update { it.copy(selected = emptyList()) }
                }

                LibraryAction.TrashSelected -> {
                    val ids = selection.value.selected
                    val documents = ids.mapNotNull { repository.document(it) }
                    ids.forEach { actions.trash(it) }
                    selection.update { it.copy(selected = emptyList()) }
                    lastTrashed.value = documents
                }

                LibraryAction.MergeSelected -> {
                    val ids = selection.value.selected
                    val target = ids.firstOrNull() ?: return@launch
                    // Each source is merged in turn, so the pages land in the order the documents were chosen; the undo
                    // takes them back in reverse.
                    val undos = ids.drop(1).mapNotNull { source -> moves.merge(source, target).getOrNull()?.undo }
                    mergeUndo = if (undos.isEmpty()) null else suspend { undos.asReversed().forEach { it() } }
                    selection.update { Selection(merged = if (undos.isEmpty()) null else undos.size + 1) }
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

                is LibraryAction.Retry -> {
                    actions.reprocess(action.id)
                }

                is LibraryAction.DiscardDraft -> {
                    actions.purge(action.id)
                }
            }
        }
    }

    private companion object {
        /** The library shows the most recent documents; search covers the rest from Phase 10. */
        const val LIBRARY_LIMIT = 200
    }
}
