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
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * A smart folder as the search screen shows it: its name and the number of documents its query finds now. The count is null
 * when it could not be read, so the chip shows the name alone rather than a count that is wrong. [capped] is set when the count stopped at
 * the count cap, so the chip says "500+" rather than the exact figure (A9d-021).
 */
data class SmartFolderRow(
    val folder: SmartFolder,
    val count: Int?,
    val capped: Boolean = false,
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
    /** The tags and folders a search can be narrowed to (FR-LIB-007). */
    val tags: List<Tag> = emptyList(),
    val folders: List<Folder> = emptyList(),
    /** The chosen narrowing, or null for the whole library. A folder covers the folders inside it too. */
    val tagFilter: TagId? = null,
    val folderFilter: FolderId? = null,
    /** How the last question was read, so the screen can show the filters it found. Null before any question. */
    val parsed: ParsedQuery? = null,
    /** The direct answer and its citations to the last question, when it had words to answer with. */
    val answer: AnswerComposer.Answer? = null,
    /** The smart folders (saved queries), oldest first, each with its current count. */
    val smartFolders: List<SmartFolderRow> = emptyList(),
    /** The smart folder whose query is on screen, or null when the person typed the query. */
    val openSmartFolderId: String? = null,
    /** How many results the question asks for: [SearchViewModel.RESULT_LIMIT], more after "Show more" (A9-D04). */
    val limit: Int = SearchViewModel.RESULT_LIMIT,
    /** What the person probably meant, when the question found nothing and the index knows a close word (A9-D05). */
    val suggestion: String? = null,
    /**
     * The question that produced [results], trimmed; empty when there are none. A result is opened and recorded under this question,
     * not under the text typed since (R09b-014).
     */
    val answeredQuery: String = "",
    /** True when the last question could not run. The screen offers Retry ([SearchAction.Retry]) rather than "nothing found" (R09c-013). */
    val searchFailed: Boolean = false,
    /**
     * The document a delete from a result has just put in Trash, set only once the trash has succeeded, so the screen offers Undo
     * ([SearchAction.Restore]) for a document that really is in Trash. Cleared by [SearchAction.DismissTrashed] or by a restore.
     */
    val lastTrashed: String? = null,
) {
    val filtering: Boolean get() = tagFilter != null || folderFilter != null

    /** True when the query has content but produced nothing, which is what the empty state renders. */
    val isEmptyResult: Boolean get() = hasSearched && results.isEmpty() && query.isNotBlank()

    /** True when the library has nothing indexed at all, which is a different message again. */
    val isIndexEmpty: Boolean get() = indexedPages == 0

    /** True when the search stopped at [limit]: at least that many results match, and not all are listed. */
    val capped: Boolean get() = results.size >= limit

    /** True when the query is blank, which is the state a fresh screen is in. */
    val isPrompt: Boolean get() = query.isBlank() && !hasSearched

    val canSearch: Boolean get() = query.isNotBlank() && !searching

    /** True when the query on screen is a smart folder's, so removing the folder is what the screen offers. */
    val isSavedQuery: Boolean get() = openSmartFolderId != null

    /** True when the typed question can be kept as a smart folder: it has results and is not one already saved. */
    val canSave: Boolean get() = hasSearched && query.isNotBlank() && !searching && openSmartFolderId == null
}

sealed interface SearchAction {
    data class SetQuery(val query: String) : SearchAction
    data object Clear : SearchAction
    data object Retry : SearchAction

    /** Opens a result on the page that matched, with the query so the page can show where. */
    data class Open(val documentId: String, val pageId: String) : SearchAction

    /** Moves a result's document to the trash. The screen asks first; the trash is the way back. */
    data class Delete(val documentId: String) : SearchAction

    /**
     * Takes a document deleted from a result back out of Trash: the Undo of [Delete] (Milestone R, R.fix1). The question is searched
     * again at once, so the document is listed where it ranks, not only after the next keystroke.
     */
    data class Restore(val documentId: String) : SearchAction

    data object DismissMessage : SearchAction

    /** The screen has offered Undo for [SearchUiState.lastTrashed] (or let it go): the offer is not made again. */
    data object DismissTrashed : SearchAction

    /** Narrows the search to documents carrying [tag], or to every document for null (FR-LIB-007). */
    data class SetTagFilter(val tag: TagId?) : SearchAction

    /** Narrows the search to documents in [folder] and the folders inside it, or to every folder for null (FR-LIB-007). */
    data class SetFolderFilter(val folder: FolderId?) : SearchAction

    /** Keeps the question on screen as a smart folder, named by its own words. */
    data object SaveFolder : SearchAction

    /** Shows a smart folder's query and what it finds now. */
    data class OpenFolder(val id: String) : SearchAction

    /** Removes the smart folder whose query is on screen. The results stay on screen as a plain query. */
    data object RemoveFolder : SearchAction

    /** Lists the next [SearchViewModel.RESULT_LIMIT] results of the question on screen (A9-D04). */
    data object ShowMore : SearchAction
}

/** The tags and folders a search can be narrowed to, as the library keeps them. */
data class SearchCatalog(val tags: List<Tag>, val folders: List<Folder>) {
    companion object {
        val Empty = SearchCatalog(emptyList(), emptyList())
    }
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
    /** The saved folders (smart folders: saved queries), as they change. */
    private val smartFolders: Flow<List<SmartFolder>>,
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
    /**
     * Takes a document back out of Trash: the Undo of [onDelete]. A function for the same reason as [onDelete]; the list searches again
     * once it succeeds, so the document comes back at once (Milestone R, R.fix1).
     */
    private val onRestore: suspend (DocumentId) -> OsResult<Unit>,
    /** Called when a result is opened, so the screen can navigate without the view model knowing routes. */
    private val onOpen: (documentId: String, pageId: String, query: String) -> Unit,
    /** The tags and folders the filter chips offer; kept current by the library's data. */
    private val catalog: Flow<SearchCatalog> = flowOf(SearchCatalog.Empty),
    /**
     * The documents a narrowed search is limited to: in one of [folders] when that is not null, carrying [tag] when that is not
     * null. Read from the database, so a filter is answered by the same rows the library lists.
     */
    private val documentsIn: suspend (folders: List<FolderId>?, tag: TagId?) -> List<DocumentId> = { _, _ -> emptyList() },
    /** A folder and every folder inside it, which is the set a folder filter covers. */
    private val folderAndDescendants: suspend (FolderId) -> List<FolderId> = { listOf(it) },
    /**
     * The ids of the live documents (not trashed, not drafts). When the library changes, a result whose document is not in this set is
     * dropped from the list, in place: the other hits keep their order. Null leaves the list as it was (R09c-007).
     */
    private val liveDocumentIds: (suspend () -> Set<String>)? = null,
) : ViewModel() {
    private val state = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = state.asStateFlow()

    private val queryFlow = MutableStateFlow("")

    /** The question in flight. A newer question cancels it, so an older answer cannot land after the newer one. */
    private var runJob: Job? = null

    init {
        viewModelScope.launch {
            // No distinctUntilChanged here: after a Clear, retyping the same words is a new question and must search again. The
            // flow itself already drops a value equal to the one before it, so typing does not run a search twice (R09c-010).
            queryFlow
                .debounce(DEBOUNCE_MS)
                .collect { query -> run(query) }
        }
        viewModelScope.launch { refreshIndexCount() }
        viewModelScope.launch {
            catalog.collect { known -> state.value = state.value.copy(tags = known.tags, folders = known.folders) }
        }
        viewModelScope.launch {
            // The smart folders' counts are read again when the folders change and when the library does. onStart makes the
            // first count appear without waiting for the library to change. A burst of library writes (a scan saves a page at a
            // time) is counted once after it settles, and a newer count cancels the one it overtakes (library-organise #11).
            smartFolders.distinctUntilChanged()
                .combine(libraryChanges.debounce(SMART_COUNT_DEBOUNCE_MS).onStart { emit(Unit) }) { list, _ -> list }
                .collectLatest { list -> refreshSmartFolders(list) }
        }
        viewModelScope.launch {
            libraryChanges.collect {
                // The indexed-page count drives the "nothing scanned yet" message, so a first scan that lands while this screen is open
                // must clear it without a Retry (A9b-003).
                refreshIndexCount()
                // A document trashed or deleted since the results were read leaves the list, in place (R09c-007). A failed read keeps
                // the list as it is: the next library change tries again.
                liveDocumentIds?.let { live ->
                    val ids = try {
                        live()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        null
                    }
                    if (ids != null) state.value = state.value.keepingHits { it.documentId in ids }
                }
                val query = state.value.query.trim()
                if (state.value.isSavedQuery && query.isNotEmpty()) run(query)
            }
        }
    }

    fun onAction(action: SearchAction) {
        when (action) {
            is SearchAction.SetQuery -> {
                // A new question starts at the first page of results again.
                state.value = state.value.copy(
                    query = action.query,
                    messageKey = null,
                    openSmartFolderId = null,
                    limit = SearchViewModel.RESULT_LIMIT,
                    suggestion = null,
                    searchFailed = false,
                )
                queryFlow.value = action.query
            }

            SearchAction.Clear -> {
                // The library's tags, folders and the smart folders are kept: they are not the query, and their flows emit only on change.
                val current = state.value
                state.value = SearchUiState(
                    indexedPages = current.indexedPages,
                    tags = current.tags,
                    folders = current.folders,
                    smartFolders = current.smartFolders,
                )
                queryFlow.value = ""
            }

            SearchAction.Retry -> {
                viewModelScope.launch { refreshIndexCount() }
                // Run now: the query flow would drop the same text as no change, so a retry of an unchanged question never ran.
                run(state.value.query)
            }

            is SearchAction.Open -> {
                // The question that found the hit, not the text typed since: the page is marked with those words (R09b-014).
                onOpen(action.documentId, action.pageId, state.value.answeredQuery)
            }

            is SearchAction.Delete -> {
                viewModelScope.launch {
                    val result = onDelete(DocumentId(action.documentId))
                    if (result.errorOrNull() != null) {
                        state.value = state.value.copy(messageKey = "error_delete_failed")
                        return@launch
                    }
                    // The result is removed from the list rather than re-searched: a re-search would move
                    // every other hit under the user's finger, which is worse than a stale count. The trash is published only now that it
                    // has worked, so the Undo offered for it is true (R09b-015).
                    state.value = state.value.keepingHits { it.documentId != action.documentId }
                        .copy(lastTrashed = action.documentId)
                }
            }

            is SearchAction.Restore -> {
                viewModelScope.launch {
                    val result = onRestore(DocumentId(action.documentId))
                    if (result.errorOrNull() != null) {
                        state.value = state.value.copy(messageKey = "error_restore_failed")
                        return@launch
                    }
                    state.value = state.value.copy(lastTrashed = null)
                    // Searched again rather than put back by hand: the document returns where the question ranks it, and the list the
                    // person sees is the one the library would give now.
                    run(state.value.query.trim())
                }
            }

            SearchAction.DismissMessage -> {
                state.value = state.value.copy(messageKey = null)
            }

            SearchAction.DismissTrashed -> {
                state.value = state.value.copy(lastTrashed = null)
            }

            is SearchAction.SetTagFilter -> {
                state.value = state.value.copy(tagFilter = action.tag)
                run(state.value.query)
            }

            is SearchAction.SetFolderFilter -> {
                state.value = state.value.copy(folderFilter = action.folder)
                run(state.value.query)
            }

            SearchAction.SaveFolder -> {
                val query = state.value.query.trim()
                if (query.isEmpty()) return
                viewModelScope.launch {
                    val saved = onSaveFolder(query.take(SmartFolders.MAX_NAME), query)
                    state.value = saved.getOrNull()?.let { folder ->
                        state.value.copy(openSmartFolderId = folder.id, messageKey = null)
                    } ?: state.value.copy(messageKey = saved.errorOrNull()?.messageKey ?: "error_smart_folder_invalid")
                }
            }

            is SearchAction.OpenFolder -> {
                val row = state.value.smartFolders.firstOrNull { it.folder.id == action.id } ?: return
                // A saved query runs as it was saved, over the whole library, because its chip counts it that way: a tag or folder chosen
                // for some other question must not narrow its list. The question runs here too, since the query flow does not emit a
                // question equal to the one already on screen, which would leave the narrowed results up.
                state.value = state.value.copy(
                    query = row.folder.query,
                    openSmartFolderId = row.folder.id,
                    messageKey = null,
                    limit = SearchViewModel.RESULT_LIMIT,
                    suggestion = null,
                    tagFilter = null,
                    folderFilter = null,
                )
                queryFlow.value = row.folder.query
                run(row.folder.query)
            }

            SearchAction.ShowMore -> {
                state.value = state.value.copy(limit = state.value.limit + SearchViewModel.RESULT_LIMIT)
                run(state.value.query.trim())
            }

            SearchAction.RemoveFolder -> {
                val id = state.value.openSmartFolderId ?: return
                viewModelScope.launch {
                    val removed = onRemoveFolder(id)
                    state.value = if (removed.isSuccess) {
                        state.value.copy(openSmartFolderId = null)
                    } else {
                        state.value.copy(messageKey = removed.errorOrNull()?.messageKey ?: "error_search_failed")
                    }
                }
            }
        }
    }

    /** Starts one question, cancelling the one still running: its answer would be for a question the person has moved on from. */
    private fun run(query: String) {
        runJob?.cancel()
        runJob = viewModelScope.launch { runQuestion(query) }
    }

    /** Runs one question and publishes its results, filters and answer. */
    private suspend fun runQuestion(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            state.value = state.value.copy(
                results = emptyList(),
                searching = false,
                hasSearched = false,
                messageKey = null,
                parsed = null,
                answer = null,
                suggestion = null,
                answeredQuery = "",
                searchFailed = false,
            )
            return
        }

        state.value = state.value.copy(searching = true)
        // The previous results stay on screen while this runs: blanking the list on every keystroke makes
        // the screen flicker and loses the user's place.
        val outcome = search.ask(trimmed, limit = state.value.limit, within = scopeOf(state.value))
        // The person may have typed on while this ran. Its answer is for text no longer in the box, so it is not shown; the question
        // they typed is already on its way.
        if (state.value.query.trim() != trimmed) return
        state.value = if (outcome.isSuccess) {
            val results = outcome.getOrNull()!!
            // Only a question that found nothing is given a suggestion: a search with results does not need one (A9-D05).
            val suggestion = if (results.hits.isEmpty()) searchProvider.spellingSuggestion(trimmed) else null
            state.value.copy(
                results = results.hits,
                parsed = results.parsed,
                answer = results.answer,
                searching = false,
                hasSearched = true,
                messageKey = null,
                suggestion = suggestion,
                answeredQuery = trimmed,
                searchFailed = false,
            )
        } else {
            // A question that failed shows no results: the ones still on screen answer the question before this one, under its words. It is
            // not "searched" either, so the empty state does not say "Nothing found" for a search that never ran; the snackbar says it failed.
            state.value.copy(
                results = emptyList(),
                parsed = null,
                answer = null,
                suggestion = null,
                searching = false,
                hasSearched = false,
                searchFailed = true,
                answeredQuery = "",
                messageKey = outcome.errorOrNull()?.messageKey ?: "error_search_failed",
            )
        }
    }

    /**
     * The results that [keep] keeps, in their order and not re-ranked. When that removes hits and none is left, the question is not
     * "searched" any more, so the empty state does not say that nothing matched (R09c-009).
     */
    private fun SearchUiState.keepingHits(keep: (SearchHit) -> Boolean): SearchUiState {
        val kept = results.filter(keep)
        if (kept.size == results.size) return this
        return copy(results = kept, hasSearched = hasSearched && kept.isNotEmpty())
    }

    /** Reads every smart folder's count against the library as it is now. A folder whose query fails shows no count. */
    private suspend fun refreshSmartFolders(list: List<SmartFolder>) {
        val rows = list.map { folder ->
            val count = search.ask(folder.query, limit = COUNT_CAP).getOrNull()?.hits?.size
            // The search stops at COUNT_CAP, so a count at the cap is "that many or more", not an exact figure.
            SmartFolderRow(folder, count, capped = count != null && count >= COUNT_CAP)
        }
        state.value = state.value.copy(smartFolders = rows)
    }

    private suspend fun refreshIndexCount() {
        state.value = state.value.copy(indexedPages = searchProvider.indexedPageCount())
    }

    /**
     * The documents a search is limited to by the chosen tag and folder, or null when neither is chosen and the whole library is
     * searched. A folder covers the folders inside it.
     */
    private suspend fun scopeOf(current: SearchUiState): List<DocumentId>? {
        if (!current.filtering) return null
        val folders = current.folderFilter?.let { folderAndDescendants(it) }
        return documentsIn(folders, current.tagFilter)
    }

    /** The headings the list uses, so the screen does not decide them. */
    fun headingFor(hit: SearchHit): SearchHeading = when {
        hit.matchedInTitle -> SearchHeading.TITLE_MATCH

        hit.source == SearchSource.WORD -> SearchHeading.BODY_MATCH

        hit.source == SearchSource.TRIGRAM || hit.source == SearchSource.SCAN -> SearchHeading.CONTAINS

        // A passage found by its meaning, or a document found by its filters alone, does not contain the words: it must not say so.
        hit.source == SearchSource.VECTOR -> SearchHeading.MEANING

        else -> SearchHeading.FILTER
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

        /** How long the library must stay still before the smart folders are counted again. */
        internal const val SMART_COUNT_DEBOUNCE_MS = 400L

        /** How many results one page of a question lists; "Show more" adds this many (A9-D04). */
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

    /** The page contains the query as a literal run of characters, found by the substring pass or the short-query scan. */
    CONTAINS,

    /** The passage is close in meaning to the question, and may share none of its words. */
    MEANING,

    /** The document matched the question's filters alone; there were no words to find. */
    FILTER,
}
