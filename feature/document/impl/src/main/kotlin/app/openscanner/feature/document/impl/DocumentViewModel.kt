// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
) {
    val selectionMode: Boolean get() = selected.isNotEmpty()
}

sealed interface DocumentAction {
    data object ToggleDetails : DocumentAction
    data object DismissDetails : DocumentAction
    data object ShowRename : DocumentAction
    data object DismissRename : DocumentAction
    data class Rename(val title: String) : DocumentAction
    data class ToggleSelection(val pageId: PageId) : DocumentAction
    data object ClearSelection : DocumentAction
    data object SelectAll : DocumentAction
    data object DeleteSelected : DocumentAction
    data class DuplicateSelected(val pageIds: List<PageId>) : DocumentAction
    data class MovePage(val pageId: PageId, val delta: Int) : DocumentAction
    data class RotatePage(val pageId: PageId, val degrees: Int) : DocumentAction
    data class ResetPage(val pageId: PageId) : DocumentAction
    data class GoToPage(val index: Int) : DocumentAction
    data object UndoDelete : DocumentAction
    data object TrashDocument : DocumentAction
}

class DocumentViewModel(
    private val documentId: DocumentId,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
) : ViewModel() {
    private val screen = MutableStateFlow(DocumentUiState())

    /** Pages removed by the last delete, kept so one undo can put them all back (FR-UX-005). */
    private var lastDeleted: List<Page> = emptyList()

    val state: StateFlow<DocumentUiState> = combine(
        repository.observeDocument(documentId),
        repository.observePages(documentId),
        screen,
    ) { document, pages, local ->
        local.copy(
            loading = false,
            document = document,
            pages = pages,
            selected = local.selected.filterTo(mutableSetOf()) { id -> pages.any { it.id == id } },
            currentPageIndex = local.currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0)),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DocumentUiState(),
    )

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
                viewModelScope.launch {
                    actions.rename(documentId, action.title)
                    screen.update { it.copy(renameVisible = false) }
                }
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

            DocumentAction.DeleteSelected -> {
                viewModelScope.launch {
                    val ids = screen.value.selected.toList()
                    if (ids.isEmpty()) return@launch
                    lastDeleted = actions.deletePages(ids).getOrNull().orEmpty()
                    screen.update { it.copy(selected = emptySet()) }
                }
            }

            is DocumentAction.DuplicateSelected -> {
                viewModelScope.launch {
                    action.pageIds.forEach { actions.duplicatePage(it) }
                    screen.update { it.copy(selected = emptySet()) }
                }
            }

            is DocumentAction.MovePage -> {
                viewModelScope.launch {
                    actions.movePage(documentId, action.pageId, action.delta)
                }
            }

            is DocumentAction.RotatePage -> {
                viewModelScope.launch {
                    actions.rotatePage(action.pageId, action.degrees)
                }
            }

            is DocumentAction.ResetPage -> {
                viewModelScope.launch { actions.resetPage(action.pageId) }
            }

            is DocumentAction.GoToPage -> {
                screen.update { it.copy(currentPageIndex = action.index) }
            }

            DocumentAction.UndoDelete -> {
                viewModelScope.launch {
                    val removed = lastDeleted
                    lastDeleted = emptyList()
                    if (removed.isNotEmpty()) actions.restorePages(removed)
                }
            }

            DocumentAction.TrashDocument -> {
                viewModelScope.launch { actions.trash(documentId) }
            }
        }
    }

    /** How many pages the last delete removed, for the snackbar's label. */
    fun lastDeletedCount(): Int = lastDeleted.size
}

private inline fun MutableStateFlow<DocumentUiState>.update(
    transform: (DocumentUiState) -> DocumentUiState,
) {
    value = transform(value)
}
