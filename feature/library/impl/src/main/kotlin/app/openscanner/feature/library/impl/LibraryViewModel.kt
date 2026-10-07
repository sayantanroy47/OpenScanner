// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.flags.FlagStore
import app.openscanner.core.flags.Flags
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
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
    val sampleCardVisible: Boolean = false,
    /** The document the undo snackbar would restore, if one was just trashed. */
    val lastTrashed: Document? = null,
) {
    val isEmpty: Boolean get() = !loading && documents.isEmpty() && recoverableDraft == null
}

sealed interface LibraryAction {
    data class TrashDocument(val id: DocumentId) : LibraryAction
    data object UndoTrash : LibraryAction
    data object DismissUndo : LibraryAction
    data class ResumeDraft(val id: DocumentId) : LibraryAction
    data class DiscardDraft(val id: DocumentId) : LibraryAction
}

class LibraryViewModel(
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    flagStore: FlagStore,
) : ViewModel() {
    private val lastTrashed = MutableStateFlow<Document?>(null)

    /** The parts of the state that are not the document list (combine takes five flows at most). */
    private data class Chrome(
        val trashCount: Int,
        val libraryBytes: Long,
        val draft: Document?,
        val sampleVisible: Boolean,
        val justTrashed: Document?,
    )

    private val chrome = combine(
        repository.observeTrash(),
        repository.observeLibraryBytes(),
        repository.observeDrafts(),
        flagStore.observe(Flags.SAMPLE.key),
        lastTrashed,
    ) { trash, totalBytes, drafts, sample, justTrashed ->
        Chrome(
            trashCount = trash.size,
            libraryBytes = totalBytes,
            draft = drafts.firstOrNull(),
            sampleVisible = sample,
            justTrashed = justTrashed,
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
            sampleCardVisible = chromeState.sampleVisible,
            lastTrashed = chromeState.justTrashed,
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
                    lastTrashed.value = document
                }

                LibraryAction.UndoTrash -> {
                    lastTrashed.value?.let { document -> actions.restore(document.id) }
                    lastTrashed.value = null
                }

                LibraryAction.DismissUndo -> {
                    lastTrashed.value = null
                }

                is LibraryAction.ResumeDraft -> {
                    actions.finishDraft(action.id)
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
