// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SearchSource
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The search screen's state (FR-SRCH-001).
 *
 * Search is the one place in the app where a result can come from two different mechanisms, so the state
 * says which one found each hit: a "matched in the title" badge means the word index ranked it there, and
 * a "contains" result means the substring pass reached pages the word index could not. Showing them
 * without saying which is which would make the ordering look arbitrary, because between the two passes it
 * is.
 */
data class SearchUiState(
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    /** True once a query has run, so the empty state can tell "no results" from "nothing typed". */
    val hasSearched: Boolean = false,
    val indexedPages: Int = 0,
    val messageKey: String? = null,
) {
    /** True when the query has content but produced nothing, which is what the empty state renders. */
    val isEmptyResult: Boolean get() = hasSearched && results.isEmpty() && query.isNotBlank()

    /** True when the library has nothing indexed at all, which is a different message again. */
    val isIndexEmpty: Boolean get() = indexedPages == 0

    /** True when the query is blank, which is the state a fresh screen is in. */
    val isPrompt: Boolean get() = query.isBlank() && !hasSearched

    val canSearch: Boolean get() = query.isNotBlank() && !searching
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
}

/**
 * Searching the library.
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
 */
@OptIn(FlowPreview::class)
class SearchViewModel(
    private val searchProvider: SearchProvider,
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
    }

    fun onAction(action: SearchAction) {
        when (action) {
            is SearchAction.SetQuery -> {
                state.value = state.value.copy(query = action.query, messageKey = null)
                queryFlow.value = action.query
            }

            SearchAction.Clear -> {
                state.value = SearchUiState(indexedPages = state.value.indexedPages)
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
        }
    }

    /** Runs one query and publishes its results. */
    private suspend fun run(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            state.value = state.value.copy(
                results = emptyList(),
                searching = false,
                hasSearched = false,
                messageKey = null,
            )
            return
        }

        state.value = state.value.copy(searching = true)
        // The previous results stay on screen while this runs: blanking the list on every keystroke makes
        // the screen flicker and loses the user's place.
        val outcome = searchProvider.search(trimmed, limit = RESULT_LIMIT)
        state.value = if (outcome.isSuccess) {
            state.value.copy(
                results = outcome.getOrNull().orEmpty(),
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
