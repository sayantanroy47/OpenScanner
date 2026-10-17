// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.search.AnswerComposer
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.ParsedQuery
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SearchSource
import app.openscanner.core.domain.search.SmartFolder
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * A smart folder as the search screen shows it: its name and the number of documents its query finds now. The count is null
 * when it could not be read, so the chip shows the name alone rather than a count that is wrong.
 */
data class SmartFolderRow(
    val folder: SmartFolder,
    val count: Int?,
)

/**
 * The search screen's state (FR-SRCH-001, M6 6.4).
 *
 * Search is the one place in the app where a result can come from more than one mechanism, so the state says which one
 * found each hit: a "matched in the title" badge means the word index ranked it there, and a "contains" result means the
 * substring pass reached pages the word index could not. Showing them without saying which is which would make the
 * ordering look arbitrary, because between the passes it is.
 */
data class SearchUiState(
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    /** True once a query has run, so the empty state can tell "no results" from "nothing typed". */
    val hasSearched: Boolean = false,
    val indexedPages: Int = 0,
    val messageKey: String? = null,
    /** How the last question was read, so the screen can show the filters it found. Null before any question. */
    val parsed: ParsedQuery? = null,
    /** The direct answer and its citations to the last question, when it had words to answer with. */
    val answer: AnswerComposer.Answer? = null,
    /** The smart folders, oldest first, each with its current count. */
    val folders: List<SmartFolderRow> = emptyList(),
    /** The folder whose query is on screen, or null when the person typed the query. */
    val openFolderId: String? = null,
) {
    /** True when the query has content but produced nothing, which is what the empty state renders. */
    val isEmptyResult: Boolean get() = hasSearched && results.isEmpty() && query.isNotBlank()

    /** True when the library has nothing indexed at all, which is a different message again. */
    val isIndexEmpty: Boolean get() = indexedPages == 0

    /** True when the query is blank, which is the state a fresh screen is in. */
    val isPrompt: Boolean get() = query.isBlank() && !hasSearched

    val canSearch: Boolean get() = query.isNotBlank() && !searching

    /** True when the query on screen is a smart folder's, so removing the folder is what the screen offers. */
    val isSavedQuery: Boolean get() = openFolderId != null

    /** True when the typed question can be kept as a smart folder: it has results and is not one already saved. */
    val canSave: Boolean get() = hasSearched && query.isNotBlank() && !searching && openFolderId == null
}

sealed interface SearchAction {
    data class SetQuery(val query: String) : SearchAction
    data object Clear : SearchAction
    data object Retry : SearchAction

    /** Opens a result on the page that matched, with the query so the page can show where. */
    data class Open(val documentId: String, val pageId: String) : SearchAction

    /** Deletes a result's document, with undo handled by the caller. */
    data class Delete(val documentId: String) : SearchAction

    data object DismissMessage : SearchAction

    /** Keeps the question on screen as a smart folder, named by its own words. */
    data object SaveFolder : SearchAction

    /** Shows a smart folder's query and what it finds now. */
    data class OpenFolder(val id: String) : SearchAction

    /** Removes the smart folder whose query is on screen. The results stay on screen as a plain query. */
    data object RemoveFolder : SearchAction
}

/**
 * Searching the library (FR-SRCH-001, M6 6.4).
 *
 * Two things about the shape of this class are deliberate:
 *
 * **The debounce is on the query, not on the search.** A user typing "invoice" produces seven keystrokes,
 * and searching on each one runs seven queries, six of which the user did not ask for. The debounce makes
 * it one - and because the provider's word pass is an index lookup, the seventh query is fast enough that
 * the wait is not felt.
 *
 * **A cancelled search does not clear the results.** When the query changes mid-search, the in-flight
 * result is discarded because it answers a question the user has moved on from; but the *previous* results
 * stay on screen until the new ones arrive, because blanking the list on every keystroke makes the screen
 * flicker and loses the user's place.
 *
 * **Smart folders are live.** Each folder's count is read again whenever the library changes, and an open folder's results
 * are too, so the screen never shows a count the library has already moved past.
 */
@OptIn(FlowPreview::class)
class SearchViewModel(
    /** The word index's own state, for the empty-index message. */
    private val searchProvider: SearchProvider,
    /** Every question, with or without filters, and its answer. */
    private val search: NaturalSearch,
    /** The saved folders, as they change. */
    private val folders: Flow<List<SmartFolder>>,
    /** Emits whenever the library changes, so a folder's count and an open folder's results are read again. */
    private val libraryChanges: Flow<Unit>,
    /**
     * Saves a folder. A function rather than the folder store, for the same reason as [onDelete]: the view model is
     * tested without a database.
     */
    private val onSaveFolder: suspend (name: String, query: String) -> OsResult<SmartFolder>,
    /** Removes a folder. The documents it found are untouched. */
    private val onRemoveFolder: suspend (id: String) -> OsResult<Unit>,
    /**
     * Moves a document to the trash.
     *
     * A function rather than a `DocumentActions`, for the same reason [onOpen] is: this view model reads
     * an index and deletes one document, and depending on the whole actions surface would drag a
     * repository and a file store into every test of a debounce.
     */
    private val onDelete: suspend (DocumentId) -> OsResult<Unit>,
    /** Called when a result is opened, so the screen can navigate without the view model knowing routes. */
    private val onOpen: (documentId: String, pageId: String, query: String) -> Unit,
) : ViewModel() {
    private val state = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = state.asStateFlow()

    private val queryFlow = MutableStateFlow("")

    init {
        viewModelScope.launch {
            queryFlow
                .debounce(DEBOUNCE_MS)
                .distinctUntilChanged()
                .collect { query -> run(query) }
        }
        viewModelScope.launch { refreshIndexCount() }
        viewModelScope.launch {
            // The folders' counts are read again when the folders change and when the library does. onStart makes the
            // first count appear without waiting for the library to change.
            folders.combine(libraryChanges.onStart { emit(Unit) }) { list, _ -> list }
                .collect { list -> refreshFolders(list) }
        }
        viewModelScope.launch {
            libraryChanges.collect {
                val query = state.value.query.trim()
                if (state.value.isSavedQuery && query.isNotEmpty()) run(query)
            }
        }
    }

    fun onAction(action: SearchAction) {
        when (action) {
            is SearchAction.SetQuery -> {
                state.value = state.value.copy(query = action.query, messageKey = null, openFolderId = null)
                queryFlow.value = action.query
            }

            SearchAction.Clear -> {
                state.value = SearchUiState(indexedPages = state.value.indexedPages, folders = state.value.folders)
                queryFlow.value = ""
            }

            SearchAction.Retry -> {
                viewModelScope.launch { refreshIndexCount() }
                queryFlow.value = state.value.query
            }

            is SearchAction.Open -> {
                onOpen(action.documentId, action.pageId, state.value.query.trim())
            }

            is SearchAction.Delete -> {
                viewModelScope.launch {
                    val result = onDelete(DocumentId(action.documentId))
                    if (result.errorOrNull() != null) {
                        state.value = state.value.copy(messageKey = "error_delete_failed")
                        return@launch
                    }
                    // The result is removed from the list rather than re-searched: a re-search would move
                    // every other hit under the user's finger, which is worse than a stale count.
                    state.value = state.value.copy(
                        results = state.value.results.filterNot { it.documentId == action.documentId },
                    )
                }
            }

            SearchAction.DismissMessage -> {
                state.value = state.value.copy(messageKey = null)
            }

            SearchAction.SaveFolder -> {
                val query = state.value.query.trim()
                if (query.isEmpty()) return
                viewModelScope.launch {
                    val saved = onSaveFolder(query.take(SmartFolders.MAX_NAME), query)
                    state.value = saved.getOrNull()?.let { folder ->
                        state.value.copy(openFolderId = folder.id, messageKey = null)
                    } ?: state.value.copy(messageKey = saved.errorOrNull()?.messageKey ?: "error_smart_folder_invalid")
                }
            }

            is SearchAction.OpenFolder -> {
                val row = state.value.folders.firstOrNull { it.folder.id == action.id } ?: return
                state.value = state.value.copy(
                    query = row.folder.query,
                    openFolderId = row.folder.id,
                    messageKey = null,
                )
                queryFlow.value = row.folder.query
            }

            SearchAction.RemoveFolder -> {
                val id = state.value.openFolderId ?: return
                viewModelScope.launch {
                    val removed = onRemoveFolder(id)
                    state.value = if (removed.isSuccess) {
                        state.value.copy(openFolderId = null)
                    } else {
                        state.value.copy(messageKey = removed.errorOrNull()?.messageKey ?: "error_search_failed")
                    }
                }
            }
        }
    }

    /** Runs one question and publishes its results, filters and answer. */
    private suspend fun run(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            state.value = state.value.copy(
                results = emptyList(),
                searching = false,
                hasSearched = false,
                messageKey = null,
                parsed = null,
                answer = null,
            )
            return
        }

        state.value = state.value.copy(searching = true)
        // The previous results stay on screen while this runs: blanking the list on every keystroke makes
        // the screen flicker and loses the user's place.
        val outcome = search.ask(trimmed, limit = RESULT_LIMIT)
        state.value = if (outcome.isSuccess) {
            val results = outcome.getOrNull()!!
            state.value.copy(
                results = results.hits,
                parsed = results.parsed,
                answer = results.answer,
                searching = false,
                hasSearched = true,
                messageKey = null,
            )
        } else {
            state.value.copy(
                searching = false,
                hasSearched = true,
                messageKey = outcome.errorOrNull()?.messageKey ?: "error_search_failed",
            )
        }
    }

    /** Reads every folder's count against the library as it is now. A folder whose query fails shows no count. */
    private suspend fun refreshFolders(list: List<SmartFolder>) {
        val rows = list.map { folder ->
            val count = search.ask(folder.query, limit = COUNT_CAP).getOrNull()?.hits?.size
            SmartFolderRow(folder, count)
        }
        state.value = state.value.copy(folders = rows)
    }

    private suspend fun refreshIndexCount() {
        state.value = state.value.copy(indexedPages = searchProvider.indexedPageCount())
    }

    /** The headings the list uses, so the screen does not decide them. */
    fun headingFor(hit: SearchHit): SearchHeading = when {
        hit.matchedInTitle -> SearchHeading.TITLE_MATCH
        hit.source != SearchSource.WORD -> SearchHeading.CONTAINS
        else -> SearchHeading.BODY_MATCH
    }

    internal companion object {
        /**
         * Long enough that a fast typist produces one query instead of seven, short enough that a slow
         * one does not notice the wait.
         *
         * **`internal`, not private**, because the one test that drives a query has to advance virtual time past
         * it — and a test that hard-coded `220` would silently stop testing the debounce the day the constant
         * changed, which is the kind of drift that turns an assertion into decoration.
         */
        internal const val DEBOUNCE_MS = 220L

        const val RESULT_LIMIT = 60

        /** The most documents a folder's count reads. A count above this is shown as this, which no library reaches soon. */
        const val COUNT_CAP = 500
    }
}

/** How a result is badged, which is what makes the two passes' ordering legible. */
enum class SearchHeading {
    /** The query matched the document's title. */
    TITLE_MATCH,

    /** The query matched the page's recognised text, ranked by the word index. */
    BODY_MATCH,

    /** The page contains the query as a literal run of characters, found by the substring pass. */
    CONTAINS,
}
