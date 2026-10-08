// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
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

/**
 * The library's ViewModel, and the first one the app's graph creates (1.1-19 step 5).
 *
 * `@ContributesIntoMap` + `@ViewModelKey` is what makes this reachable by `ViewModelProvider` with
 * nothing in `app` listing it: the compiler aggregates it into the graph's map, and
 * `OpenScannerViewModelFactory` looks it up by class at runtime. `ViewModelFactoryTest` proves that
 * chain end to end rather than assuming it.
 *
 * **`binding<ViewModel>()` is required, not decoration.** Without it `@ContributesIntoMap` binds a
 * ViewModel under its *immediate* parent type, so one with an intermediate base class is registered
 * under that base and `create(MyViewModel::class)` finds nothing.
 *
 * **The shape below — `@Inject` on its own line, and the body indented eight spaces — is forced by two
 * tools that disagree, and it is not a style choice.** Metro's documented form is
 * `class X @Inject constructor(`, and ktlint's `annotation` rule rejects it twice over:
 * `Expected newline before annotation` and `Expected newline after last annotation`. Putting `@Inject`
 * on its own line satisfies that, and *then* makes the class header multi-line, which ktlint's `indent`
 * rule indents by **eight** rather than four. ktlint exposes no editorconfig option for the `annotation`
 * rule, so this is the only shape both tools accept. The `EntryInstaller` implementations met the same
 * conflict for the same reason; do not "fix" it back into a failure.
 *
 * **Moving `@Inject` to the class does not help, and was tried.** Metro suggested it
 * (`There is only one @Inject-annotated constructor. Consider moving the annotation to the class
 * instead.`), the compiler accepted it, and ktlint then reported nine `indent` violations because the
 * body was still written at the constructor form's depth — so it is the same reindentation, not an
 * escape from it.
 */
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
@ViewModelKey(LibraryViewModel::class)
class LibraryViewModel
    @Inject
    constructor(
        private val repository: DocumentRepository,
        private val actions: DocumentActions,
    ) : ViewModel() {
        private val lastTrashed = MutableStateFlow<Document?>(null)

        /** The parts of the state that are not the document list (combine takes five flows at most). */
        private data class Chrome(
            val trashCount: Int,
            val libraryBytes: Long,
            val draft: Document?,
            val justTrashed: Document?,
        )

        private val chrome = combine(
            repository.observeTrash(),
            repository.observeLibraryBytes(),
            repository.observeDrafts(),
            lastTrashed,
        ) { trash, totalBytes, drafts, justTrashed ->
            Chrome(
                trashCount = trash.size,
                libraryBytes = totalBytes,
                draft = drafts.firstOrNull(),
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
