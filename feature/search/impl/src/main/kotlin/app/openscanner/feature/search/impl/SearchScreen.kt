// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.search.AnswerComposer
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.TimelineMonth
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import app.openscanner.core.model.findAllIn
import app.openscanner.core.ui.OsContextItem
import app.openscanner.core.ui.OsContextMenu
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import java.time.YearMonth

/*
 * Searching the library (FR-SRCH-001, M6 6.4).
 *
 * The field takes focus on entry, because a user who tapped Search has already decided to type - making
 * them tap a second time is the kind of small friction that makes a feature feel unfinished. Everything
 * else is the list: each result carries the document's title, the matched text with the match bracketed,
 * and a badge saying which of the two passes found it.
 *
 * A question in plain words also shows how it was read, and the sentence that answers it with the page it came from. The
 * smart folders and the timeline sit under the field while it is empty.
 */

/**
 * The Home pin of the smart folder the search screen has open (M2 6.6, FR-UX-013): whether it is on Home now, and the toggle that puts it
 * there or takes it off.
 */
data class SmartPin(val pinned: Boolean, val onToggle: () -> Unit)

@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    /** Opens the timeline (FR-LIB-011), from the views under the field. */
    onOpenTimeline: () -> Unit = {},
    /** The page's thumbnail and its number in the document, for a result row; null while it is unknown. */
    pageInfo: suspend (pageId: String) -> PageInfo? = { null },
    /** The smart folder this screen was opened for from a Home tile (M2 6.6). It is run once the folders are known. */
    openSmartFolderId: String? = null,
    /** The Home pin of the open folder, or null when the screen does not offer one (M2 6.6). */
    smartPin: SmartPin? = null,
    /** Find, the top-level tab (Milestone R, N2): no back arrow, the title, and the sections under the field while it is empty. */
    topLevel: Boolean = false,
    /** Opens the cards shelf from Find's "Show a card" row. */
    onOpenShelf: () -> Unit = {},
    /** The months Find offers as tiles, newest first; each tile opens the timeline. */
    months: List<TimelineMonth> = emptyList(),
    /** The recent searches, newest first; a tap runs one again. */
    recentSearches: List<String> = emptyList(),
    onRecentSearch: (String) -> Unit = {},
    onForgetRecent: () -> Unit = {},
    /** The tools and settings the typed words name, each with what opening it does. */
    actionCandidates: List<FindCandidate<() -> Unit>> = emptyList(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The question on screen survives process death (R09b-020): it is saved here, and a view model that starts empty is given it once
    // through the query action. Rotation needs nothing, as the view model keeps the question.
    var savedQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val restoredQuery = androidx.compose.runtime.remember { savedQuery }
    LaunchedEffect(Unit) {
        if (restoredQuery.isNotBlank() && openSmartFolderId == null && state.query.isBlank()) {
            viewModel.onAction(SearchAction.SetQuery(restoredQuery))
        }
    }
    LaunchedEffect(state.query, openSmartFolderId) {
        savedQuery = if (openSmartFolderId == null) state.query else ""
    }
    val undoHost = app.openscanner.core.ui.LocalUndoHost.current
    val trashedMessage = stringResource(R.string.os_feature_search_impl_trashed)
    val searchLabel = stringResource(R.string.os_feature_search_impl_placeholder)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val focusRequester = androidx.compose.runtime.remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // The folder from Home is run once, so closing it does not run it again when the folders next change.
    var openedFromHome by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // The actions the typed words name. Matched here, on the query on screen, so a stale list never answers a new question.
    val actionMatches = androidx.compose.runtime.remember(state.query, actionCandidates) {
        FindMatcher.match(state.query, actionCandidates)
    }

    // Focus on entry, once for this entry. Coming back from a result composes this screen again, and without this flag the keyboard
    // opened over the results the person had just returned to (A9d).
    var focusAsked by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!focusAsked) {
            focusAsked = true
            focusRequester.requestFocus()
        }
    }
    LaunchedEffect(openSmartFolderId, state.smartFolders) {
        val id = openSmartFolderId ?: return@LaunchedEffect
        if (!openedFromHome && state.smartFolders.any { it.folder.id == id }) {
            openedFromHome = true
            viewModel.onAction(SearchAction.OpenFolder(id))
        }
    }
    // Undo is offered for a document that really went to Trash, not at the tap: a failed trash leaves it in the library with nothing
    // to undo (R09a-019). The Undo goes through the view model, which searches again, so the document is listed at once (R.fix1).
    LaunchedEffect(state.lastTrashed) {
        val trashedId = state.lastTrashed ?: return@LaunchedEffect
        undoHost?.showUndo(trashedMessage, undoLabel) { viewModel.onAction(SearchAction.Restore(trashedId)) }
        viewModel.onAction(SearchAction.DismissTrashed)
    }
    // A failed question or change is said once in the snackbar, then cleared: without this a failed search read as "Nothing found".
    val messageText = state.messageKey?.let { key -> stringResource(searchMessageRes(key)) }
    LaunchedEffect(state.messageKey) {
        if (messageText == null) return@LaunchedEffect
        undoHost?.show(messageText)
        viewModel.onAction(SearchAction.DismissMessage)
    }

    // The dock, where one is drawn, stands over the bottom of Find: the empty states and the results stop above it (LocalDockClearance).
    val dockClearance = LocalDockClearance.current
    // The keyboard is up for most of a search: the results stop above it, not under it (N1).
    // The bottom edge is the navigation bar, or the keyboard when it is taller: the larger of the two, never both added (R09b-022).
    Column(modifier.fillMaxSize().statusBarsPadding().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
        // Find is a tab, so it has the title and no back arrow; a search opened from elsewhere keeps its back arrow (N2).
        if (topLevel) {
            Text(
                text = stringResource(R.string.os_feature_search_impl_title_find),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 16.dp).semantics { heading() },
            )
        }
        // The board's search bar: back, and the soft field with the search icon, the query and a clear.
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 18.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (topLevel) {
                Spacer(Modifier.width(16.dp))
            } else {
                OsIconButton(
                    icon = OsIcons.Back,
                    contentDescription = stringResource(R.string.os_feature_search_impl_cd_back),
                    onClick = onBack,
                )
            }
            Row(
                Modifier
                    .weight(1f)
                    // At least 48 dp, so a large font is not clipped inside a fixed height (A9d).
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(OsTheme.colors.field)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    OsIcons.Search,
                    contentDescription = null,
                    tint = OsTheme.colors.inkFaint,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (state.query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.os_feature_search_impl_placeholder),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = { viewModel.onAction(SearchAction.SetQuery(it)) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = OsTheme.colors.ink),
                        cursorBrush = SolidColor(OsTheme.colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            // Dismissing the keyboard is what lets the user read the results on a phone whose keyboard
                            // covers two thirds of the screen.
                            onSearch = { keyboard?.hide() },
                        ),
                        // Named for a screen reader; the placeholder is drawn beside the field and is not part of it (A9d).
                        decorationBox = { innerTextField -> NamedFieldDecoration(searchLabel, innerTextField) },
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
                if (state.query.isNotEmpty()) {
                    OsIconButton(
                        icon = OsIcons.Close,
                        contentDescription = stringResource(R.string.os_feature_search_impl_cd_clear),
                        onClick = { viewModel.onAction(SearchAction.Clear) },
                        size = 48.dp,
                        tint = OsTheme.colors.inkFaint,
                    )
                }
            }
        }

        // The narrowing chips (FR-LIB-007): one tag and one folder at a time, each applied to the next search at once.
        ScopeChips(
            tags = state.tags,
            folders = state.folders,
            tagFilter = state.tagFilter,
            folderFilter = state.folderFilter,
            onTag = { viewModel.onAction(SearchAction.SetTagFilter(it)) },
            onFolder = { viewModel.onAction(SearchAction.SetFolderFilter(it)) },
        )
        // Find's own sections, under an empty field, scroll as one column. At a large font they are taller than the screen, and the fixed
        // column they sat in clipped the rest with no way to reach it.
        val findSections = topLevel && state.query.isBlank()
        if (findSections) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                FindSections(
                    recentSearches = recentSearches,
                    onRecentSearch = onRecentSearch,
                    onForgetRecent = onForgetRecent,
                    months = months,
                    onOpenTimeline = onOpenTimeline,
                    onOpenShelf = onOpenShelf,
                )
                SmartViewsRow(
                    smartFolders = state.smartFolders,
                    onOpenFolder = { viewModel.onAction(SearchAction.OpenFolder(it)) },
                    onOpenTimeline = onOpenTimeline,
                    // Find's month tiles already open the timeline, so the chip for it is not repeated there.
                    showTimeline = false,
                )
            }
        } else if (state.query.isBlank()) {
            SmartViewsRow(
                smartFolders = state.smartFolders,
                onOpenFolder = { viewModel.onAction(SearchAction.OpenFolder(it)) },
                onOpenTimeline = onOpenTimeline,
                showTimeline = !topLevel,
            )
        } else if (state.isSavedQuery || state.canSave) {
            SavedQueryActions(
                isSaved = state.isSavedQuery,
                onSave = { viewModel.onAction(SearchAction.SaveFolder) },
                onRemove = { viewModel.onAction(SearchAction.RemoveFolder) },
                pin = if (state.isSavedQuery) smartPin else null,
            )
        }

        // The tools and settings the typed words name come first, above the documents they sit beside (N2).
        val shownActions = if (state.query.isNotBlank()) actionMatches else emptyList()
        // Whether the result list is drawn below (the last branch of the `when` under it).
        val listShown = !findSections && state.results.isNotEmpty() && !state.isEmptyResult && !state.isIndexEmpty
        // With a result list, the actions are its first rows and scroll with it. They sat in a fixed column above it, and a short
        // word ("a") named so many that the list kept a 200-px strip under the dock that could be neither read nor scrolled (N2 D5-002).
        // Without one, they scroll in their own column, which takes at most half the space so the message under it keeps room.
        if (shownActions.isNotEmpty() && !listShown) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                ActionMatchRows(shownActions, Modifier.padding(horizontal = 22.dp))
            }
        }

        // The results take the rest of the screen; under Find's sections there are no results, so the sections keep the space.
        Box(if (findSections) Modifier else Modifier.weight(1f)) {
            when {
                state.searching && state.results.isEmpty() -> {
                    SearchProgress()
                }

                state.isEmptyResult -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_no_results),
                        scene = EmptyScene.SEARCH,
                        message = stringResource(
                            R.string.os_feature_search_impl_no_results_subtitle,
                            state.query.trim(),
                        ),
                        modifier = Modifier.padding(bottom = dockClearance),
                        // A misspelled word has a one-tap correction, which replaces the question on screen (A9-D05).
                        action = state.suggestion?.let { corrected ->
                            correctionAction(corrected) { viewModel.onAction(SearchAction.SetQuery(corrected)) }
                        },
                    )
                }

                state.isIndexEmpty -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_empty_index),
                        art = PaperCutArt.LIBRARY,
                        message = stringResource(R.string.os_feature_search_impl_empty_index_subtitle),
                        modifier = Modifier.padding(bottom = dockClearance),
                    )
                }

                // Find's own sections fill the space under an empty field; the prompt below them had no room and was cut in half
                // (critique 2026-10-26).
                topLevel && state.query.isBlank() -> {
                    Unit
                }

                // A search that did not finish is not "nothing found": it says so and offers to run again (R09c-013).
                state.searchFailed && state.results.isEmpty() -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_failed_title),
                        message = stringResource(R.string.os_feature_search_impl_failed_message),
                        modifier = Modifier.padding(bottom = dockClearance),
                        action = {
                            app.openscanner.core.designsystem.component.OsPrimaryButton(
                                text = stringResource(R.string.os_feature_search_impl_timeline_retry),
                                onClick = { viewModel.onAction(SearchAction.Retry) },
                            )
                        },
                    )
                }

                state.results.isEmpty() -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_prompt),
                        art = PaperCutArt.TEXT,
                        message = stringResource(R.string.os_feature_search_impl_prompt_subtitle),
                        modifier = Modifier.padding(bottom = dockClearance),
                    )
                }

                else -> {
                    ResultList(
                        state = state,
                        actions = shownActions,
                        pageInfo = pageInfo,
                        onShowMore = { viewModel.onAction(SearchAction.ShowMore) },
                        onOpen = { hit -> viewModel.onAction(SearchAction.Open(hit.documentId, hit.pageId)) },
                        // To Trash at once (Y1): the long press asks nothing. Undo is offered below, once the trash is known to have worked.
                        onDelete = { documentId -> viewModel.onAction(SearchAction.Delete(documentId)) },
                    )
                }
            }
        }
    }
}

/** The one-tap correction under an empty result: "Search for X instead", which the caller runs (A9-D05). */
private fun correctionAction(corrected: String, onUse: () -> Unit): @Composable () -> Unit = {
    OsTextButton(
        text = stringResource(R.string.os_feature_search_impl_did_you_mean, corrected),
        onClick = onUse,
    )
}

/** What a result row shows about its page: the thumbnail and the page's number, or no number for a PDF document's title row. */
data class PageInfo(val thumbPath: String?, val number: Int?)

/** The words a failed question or change says, by the key the view model reports; a key with no words of its own says the generic failure. */
private fun searchMessageRes(key: String): Int = when (key) {
    "error_delete_failed" -> R.string.os_feature_search_impl_error_delete
    "error_restore_failed" -> R.string.os_feature_search_impl_error_restore
    "error_smart_folder_invalid" -> R.string.os_feature_search_impl_error_smart_folder
    else -> R.string.os_feature_search_impl_error_generic
}

/**
 * Which results the list shows.
 *
 * ## Why this is UI state and not a view-model action (M1 task 1.2-07)
 *
 * The artboard's row is `All · Titles · Text`, and every result already carries `matchedInTitle` — so the
 * filter is a *view* of data the screen holds, not a new query.
 */
private enum class ResultFilter { ALL, TITLES, TEXT }

/** The results, grouped the way the board groups them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultList(
    state: SearchUiState,
    actions: List<FindCandidate<() -> Unit>>,
    pageInfo: suspend (String) -> PageInfo?,
    onShowMore: () -> Unit,
    onOpen: (SearchHit) -> Unit,
    onDelete: (String) -> Unit,
) {
    // Kept across Back and rotation, as the list's scroll is: a person who picked "Text" and came back still sees "Text" (A9d).
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(ResultFilter.ALL) }

    // Remembered, so the lists are not sorted again on each recomposition (a keystroke, a finished page read).
    val matches = remember(state.results, filter) {
        when (filter) {
            ResultFilter.ALL -> state.results
            ResultFilter.TITLES -> state.results.filter { it.matchedInTitle }
            ResultFilter.TEXT -> state.results.filter { !it.matchedInTitle }
        }
    }
    // One group per document in each list, so a long document is one place in the list with its pages under it (A9b-D04).
    val titleGroups = remember(matches) { groupByDocument(matches.filter { it.matchedInTitle }) }
    val textGroups = remember(matches) { groupByDocument(matches.filter { !it.matchedInTitle }) }

    // A reading column: on a wide window the results keep to a comfortable measure and sit centred (FR-UX-008).
    val maxWidth = OsWindowLayout.contentMaxWidth(LocalOsWindowSize.current.width)
    // The last result clears the dock where one stands over the bottom of the screen (LocalDockClearance), with air beneath it.
    val dockClearance = LocalDockClearance.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.fillMaxSize().widthIn(max = maxWidth),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = dockClearance + 32.dp),
        ) {
            // The actions the words name lead the list and scroll with it (D5-002).
            if (actions.isNotEmpty()) {
                item(key = "actions") { ActionMatchRows(actions) }
            }
            state.answer?.direct?.let { direct ->
                item(key = "answer") { AnswerCard(direct) }
            }
            state.parsed?.takeIf { it.hasFilters }?.let { parsed ->
                item(key = "understood") {
                    Text(
                        text = stringResource(
                            R.string.os_feature_search_impl_understood,
                            parsed.filters.joinToString(" · ") { it.source },
                        ),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
            item(key = "filters") {
                // A flow, not a row: at a large font the three chips wrap onto a second line instead of running off the right edge.
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OsChip(
                        text = stringResource(R.string.os_feature_search_impl_filter_all),
                        onClick = { filter = ResultFilter.ALL },
                        selected = filter == ResultFilter.ALL,
                    )
                    OsChip(
                        text = stringResource(R.string.os_feature_search_impl_filter_titles),
                        onClick = { filter = ResultFilter.TITLES },
                        selected = filter == ResultFilter.TITLES,
                    )
                    OsChip(
                        text = stringResource(R.string.os_feature_search_impl_filter_text),
                        onClick = { filter = ResultFilter.TEXT },
                        selected = filter == ResultFilter.TEXT,
                    )
                }
                Text(
                    // A search that stopped at its limit says "60 or more": the rows are the first 60, not every match.
                    text = if (state.capped && filter == ResultFilter.ALL) {
                        pluralStringResource(
                            R.plurals.os_feature_search_impl_result_count_capped,
                            matches.size,
                            matches.size,
                        )
                    } else {
                        pluralStringResource(
                            R.plurals.os_feature_search_impl_result_count,
                            matches.size,
                            matches.size,
                        )
                    },
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
                )
            }
            if (titleGroups.isNotEmpty()) {
                item(key = "header-titles") {
                    ResultGroupHeader(stringResource(R.string.os_feature_search_impl_in_titles))
                }
                items(titleGroups, key = { "t" + it.documentId }) { group ->
                    DocumentResultGroup(group = group, pageInfo = pageInfo, onOpen = onOpen, onDelete = onDelete)
                }
            }
            if (textGroups.isNotEmpty()) {
                item(key = "header-text") { ResultGroupHeader(stringResource(R.string.os_feature_search_impl_in_text)) }
                items(textGroups, key = { "x" + it.documentId }) { group ->
                    DocumentResultGroup(group = group, pageInfo = pageInfo, onOpen = onOpen, onDelete = onDelete)
                }
            }
            // The list stopped at its limit: the next page of results is one tap away (A9-D04).
            if (state.capped && filter == ResultFilter.ALL) {
                item(key = "show-more") {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_search_impl_show_more, SearchViewModel.RESULT_LIMIT),
                        onClick = onShowMore,
                        modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                    )
                }
            }
        }
    }
}

/** The board's `In titles` / `In text` label, over a hairline. */
@Composable
private fun ResultGroupHeader(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.inkFaint,
        style = AppType.sectionHeader,
        // A heading, so a screen reader can jump between the groups (A9c-DEF06).
        modifier = Modifier.padding(top = 14.dp, bottom = 8.dp).semantics { heading() },
    )
}

/**
 * One document in a result list (A9b-D04): a header with its first page's thumbnail, its title and how many of its pages match,
 * then up to [PAGES_SHOWN_PER_DOCUMENT] of those pages, and "N more pages" that shows the rest in place. Opening the header opens the
 * best page; a page opens that page. A long press on either asks nothing and moves the document to Trash, with Undo (Y1).
 */
@Composable
private fun DocumentResultGroup(
    group: DocumentResults,
    pageInfo: suspend (String) -> PageInfo?,
    onOpen: (SearchHit) -> Unit,
    onDelete: (String) -> Unit,
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(group.documentId) { mutableStateOf(false) }
    val best = group.hits.first()
    val shown = if (expanded) group.hits else group.hits.take(PAGES_SHOWN_PER_DOCUMENT)
    val more = group.hits.size - shown.size
    val info by androidx.compose.runtime.produceState<PageInfo?>(null, best.pageId) { value = pageInfo(best.pageId) }
    val mark = OsTheme.colors.accent.copy(alpha = 0.3f)
    Column(Modifier.fillMaxWidth()) {
        androidx.compose.material3.HorizontalDivider(color = OsTheme.colors.outline)
        ResultRowFrame(
            thumbPath = info?.thumbPath,
            onOpen = { onOpen(best) },
            onDelete = { onDelete(group.documentId) },
        ) {
            Text(
                text = if (best.matchedInTitle)
                    highlighted(group.title, best.titleHighlights(), mark)
                else
                    AnnotatedString(group.title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    pluralStringResource(
                        R.plurals.os_feature_search_impl_document_matches,
                        group.hits.size,
                        group.hits.size,
                    ),
                    relativeDay(best.updatedAt),
                ).joinToString(" · "),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        shown.forEach { hit ->
            PageResultRow(
                hit = hit,
                pageInfo = pageInfo,
                onOpen = { onOpen(hit) },
                onDelete = { onDelete(hit.documentId) },
            )
        }
        if (more > 0) {
            OsTextButton(
                text = pluralStringResource(R.plurals.os_feature_search_impl_more_pages, more, more),
                onClick = { expanded = true },
                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
            )
        }
    }
}

/** One page of a document's group: its number and day, and the matched text. Opening it opens that page. */
@Composable
private fun PageResultRow(
    hit: SearchHit,
    pageInfo: suspend (String) -> PageInfo?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val info by androidx.compose.runtime.produceState<PageInfo?>(null, hit.pageId) { value = pageInfo(hit.pageId) }
    val mark = OsTheme.colors.accent.copy(alpha = 0.3f)
    ResultRowFrame(
        thumbPath = info?.thumbPath,
        onOpen = onOpen,
        onDelete = onDelete,
        indented = true,
    ) {
        Text(
            text = listOfNotNull(
                info?.number?.let { stringResource(R.string.os_feature_search_impl_page_number, it) },
                relativeDay(hit.updatedAt),
            ).joinToString(" · "),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall.tabular(),
        )
        if (!hit.matchedInTitle && hit.snippet.isNotBlank()) {
            Text(
                // The snippet is one line of plain text already (SearchProvider collapses the scanner's line breaks), so it
                // reads as one sentence in three lines.
                text = highlighted(hit.snippet, hit.highlights, mark),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * The frame of a result row: a thumbnail, then the row's text. A tap opens it. A long press opens the same small menu a library card
 * offers (Open, Delete), so a long press never trashes a document by itself (R09b-018). Delete moves the document to Trash with Undo (Y1).
 * The screen reader's delete action is kept as a custom action. The library's long press selects instead, so this row is not the library's.
 */
@Composable
private fun ResultRowFrame(
    thumbPath: String?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    indented: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val deleteLabel = stringResource(R.string.os_feature_search_impl_cd_delete)
    val openLabel = stringResource(R.string.os_feature_search_impl_open_action)
    val moreLabel = stringResource(R.string.os_feature_search_impl_more_action)
    var menuOpen by remember { mutableStateOf(false) }
    var rowSize by remember { mutableStateOf(IntSize.Zero) }
    // The menu is drawn from the row's own box, so it opens beside the row that was pressed.
    Box(Modifier.fillMaxWidth().onSizeChanged { rowSize = it }) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = moreLabel,
                    onLongClick = { menuOpen = true },
                    onClick = onOpen,
                )
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(deleteLabel) {
                            onDelete()
                            true
                        },
                    )
                }
                .padding(start = if (indented) 16.dp else 0.dp, top = 12.dp, bottom = 12.dp),
        ) {
            PaperStack(pageCount = 1, modifier = Modifier.size(width = 44.dp, height = 58.dp)) {
                PageThumbnail(
                    path = thumbPath,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    alignment = Alignment.TopCenter,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), content = content)
        }
        OsContextMenu(
            offset = if (menuOpen) Offset(rowSize.width / 2f, rowSize.height / 2f) else null,
            onDismiss = { menuOpen = false },
            items = listOf(
                OsContextItem(label = openLabel, onClick = onOpen),
                OsContextItem(label = deleteLabel, onClick = onDelete),
            ),
        )
    }
}

/**
 * Where a title match is in the title: each word the snippet marked is found again in the title, so a title match is
 * highlighted the same way a text match is. The snippet is the title's own text when the title is what matched.
 */
private fun SearchHit.titleHighlights(): List<IntRange> {
    val words = highlights.map { snippet.substring(it.first, it.last + 1) }.filter { it.isNotBlank() }.toSet()
    return words.flatMap { word ->
        Regex(Regex.escape(word), RegexOption.IGNORE_CASE).findAllIn(title).map { it.range }.toList()
    }
}

/** The text with the ranges marked in the board's highlighter: a soft saffron mark behind the matched words. */
private fun highlighted(text: String, ranges: List<IntRange>, mark: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    ranges.forEach { range ->
        if (range.first >= 0 && range.last < text.length) {
            addStyle(SpanStyle(background = mark), range.first, range.last + 1)
        }
    }
}

/** "today", a weekday this week, or the day and month before that, as the board's result rows date a page. */
@Composable
private fun relativeDay(epochMillis: Long): String? {
    // Read through the configuration, so a change of the phone's language recomposes this line.
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    if (epochMillis <= 0) return null
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = java.time.LocalDate.now(zone)
    return when {
        day == today -> {
            stringResource(R.string.os_feature_search_impl_today)
        }

        day.isAfter(today.minusDays(7)) -> {
            OsDates.weekday(day, locale, short = true)
        }

        // The library's own day and month ("Oct 26" or "26 Oct"), not a fixed "d MMM" that puts the day first in every language.
        else -> {
            OsDates.dayMonth(java.time.Instant.ofEpochMilli(epochMillis).atZone(zone), locale)
        }
    }
}

/**
 * The narrowing chips above the results (FR-LIB-007): "Any tag" and each tag, then "Any folder" and each folder. A chip that is
 * chosen again goes back to the whole library for its kind. Nothing is drawn until the library has a tag or a folder to offer.
 */
@Composable
private fun ScopeChips(
    tags: List<Tag>,
    folders: List<Folder>,
    tagFilter: TagId?,
    folderFilter: FolderId?,
    onTag: (TagId?) -> Unit,
    onFolder: (FolderId?) -> Unit,
) {
    if (tags.isEmpty() && folders.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "any-tag") {
            OsChip(
                text = stringResource(R.string.os_feature_search_impl_any_tag),
                selected = tagFilter == null,
                onClick = { onTag(null) },
            )
        }
        items(items = tags, key = { "tag-${it.id.value}" }) { tag ->
            OsChip(
                text = tag.name,
                selected = tagFilter == tag.id,
                onClick = { onTag(if (tagFilter == tag.id) null else tag.id) },
            )
        }
        item(key = "any-folder") {
            OsChip(
                text = stringResource(R.string.os_feature_search_impl_any_folder),
                selected = folderFilter == null,
                onClick = { onFolder(null) },
            )
        }
        items(items = folders, key = { "folder-${it.id.value}" }) { folder ->
            OsChip(
                text = folder.name,
                selected = folderFilter == folder.id,
                onClick = { onFolder(if (folderFilter == folder.id) null else folder.id) },
            )
        }
    }
}

@Composable
private fun SearchProgress() {
    Column(
        Modifier
            .fillMaxSize()
            .padding(top = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
    ) {
        CircularProgressIndicator(color = OsTheme.colors.inkFaint, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
    }
}

/**
 * The answer to a question in plain words: the sentence, and the page it is on. The sentence is the page's own text, so the
 * card says where it came from rather than presenting it as a fact of its own.
 */
@Composable
private fun AnswerCard(direct: AnswerComposer.DirectAnswer) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        ResultGroupHeader(stringResource(R.string.os_feature_search_impl_answer))
        Text(
            text = direct.sentence,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = stringResource(
                R.string.os_feature_search_impl_answer_cite,
                direct.citation.pageNumber,
                direct.citation.title,
            ),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall.tabular(),
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * The views under the empty field: the timeline, then each smart folder with the number of documents it finds now. A folder
 * is a saved question, so its count moves as the library does.
 */
@Composable
private fun SmartViewsRow(
    smartFolders: List<SmartFolderRow>,
    onOpenFolder: (String) -> Unit,
    onOpenTimeline: () -> Unit,
    showTimeline: Boolean = true,
) {
    LazyRow(
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showTimeline) {
            item(key = "timeline") {
                OsChip(
                    text = stringResource(R.string.os_feature_search_impl_timeline),
                    onClick = onOpenTimeline,
                )
            }
        }
        items(smartFolders, key = { it.folder.id }) { row ->
            val label = row.count?.let { count ->
                if (row.capped) {
                    // A folder at the count cap has at least that many documents; the chip says so rather than naming the cap as exact.
                    stringResource(R.string.os_feature_search_impl_folder_chip_capped, row.folder.name, count)
                } else {
                    stringResource(R.string.os_feature_search_impl_folder_chip, row.folder.name, count)
                }
            } ?: row.folder.name
            OsChip(text = label, onClick = { onOpenFolder(row.folder.id) })
        }
    }
}

/**
 * Keeps the question on screen as a smart folder, or removes the folder it came from. Saving names the folder by the question,
 * so there is nothing to type; a folder can be renamed later from the timeline's sheet, which is not in this build.
 */
@Composable
private fun SavedQueryActions(
    isSaved: Boolean,
    onSave: () -> Unit,
    onRemove: () -> Unit,
    pin: SmartPin? = null,
) {
    // A text button carries its own 16 dp inset, so the row starts at the edge and the words sit on the 16 dp margin (R.4 fix).
    Row(
        Modifier.fillMaxWidth().padding(end = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSaved) {
            Text(
                text = stringResource(R.string.os_feature_search_impl_saved_folder),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(start = 16.dp),
            )
            if (pin != null) {
                OsTextButton(
                    text = stringResource(
                        if (pin.pinned) R.string.os_feature_search_impl_unpin_home else R.string.os_feature_search_impl_pin_home,
                    ),
                    onClick = pin.onToggle,
                )
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_search_impl_remove_folder),
                onClick = onRemove,
            )
        } else {
            OsTextButton(
                text = stringResource(R.string.os_feature_search_impl_save_folder),
                onClick = onSave,
            )
        }
    }
}

/**
 * Find's sections under the empty field (Milestone R, N2): the recent searches, Show a card (the cards shelf, a card in two taps) and
 * By month (a tile per month, each opening the timeline). Each is left out when it has nothing to offer.
 */
@Composable
private fun FindSections(
    recentSearches: List<String>,
    onRecentSearch: (String) -> Unit,
    onForgetRecent: () -> Unit,
    months: List<TimelineMonth>,
    onOpenTimeline: () -> Unit,
    onOpenShelf: () -> Unit,
) {
    if (recentSearches.isNotEmpty()) {
        RecentSearchRow(recentSearches, onRecentSearch, onForgetRecent)
    }
    // The headings and the row keep the screen's 22 dp edge, as the field and the month tiles do (they started at the very edge).
    Column(Modifier.padding(horizontal = 22.dp)) {
        ResultGroupHeader(stringResource(R.string.os_feature_search_impl_cards_title))
        FindRow(
            icon = OsIcons.IdCard,
            title = stringResource(R.string.os_feature_search_impl_cards_row),
            subtitle = stringResource(R.string.os_feature_search_impl_cards_subtitle),
            onClick = onOpenShelf,
        )
        if (months.isNotEmpty()) ResultGroupHeader(stringResource(R.string.os_feature_search_impl_months_title))
    }
    if (months.isNotEmpty()) MonthTiles(months, onOpenTimeline)
}

/** The recent searches as chips, with a Remove that empties the list (Remove takes something off a list, the glossary's word). */
@Composable
private fun RecentSearchRow(
    queries: List<String>,
    onPick: (String) -> Unit,
    onForget: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.os_feature_search_impl_recent_title),
            color = OsTheme.colors.inkFaint,
            style = AppType.sectionHeader,
            modifier = Modifier.weight(1f).padding(top = 14.dp, bottom = 8.dp).semantics { heading() },
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_search_impl_recent_remove),
            onClick = onForget,
        )
    }
    LazyRow(
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items = queries, key = { "recent-$it" }) { query ->
            OsChip(text = query, onClick = { onPick(query) })
        }
    }
}

/** The months with documents, as tiles: the month's name and its count. A tile opens the timeline, which lists every month. */
@Composable
private fun MonthTiles(
    months: List<TimelineMonth>,
    onOpen: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val thisYear = YearMonth.now().year
    LazyRow(
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items = months, key = { it.month.toString() }) { entry ->
            val firstDay = entry.month.atDay(1)
            Column(
                Modifier
                    // A minimum height, not a fixed one: at a large font the name and the count are taller than 72 dp (A9d).
                    // At least 124 dp, and wider for a long month name at a large font: a fixed width cut "September" short.
                    .widthIn(min = 124.dp)
                    .heightIn(min = 72.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(OsTheme.colors.field)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (entry.month.year == thisYear) {
                        OsDates.month(firstDay, locale)
                    } else {
                        OsDates.monthYear(firstDay, locale)
                    },
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                )
                Text(
                    text = pluralStringResource(R.plurals.os_feature_search_impl_month_count, entry.count, entry.count),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                )
            }
        }
    }
}

/** The tools and settings the typed words name, above the documents (Milestone R, N2). Each row opens what it names. */
@Composable
private fun ActionMatchRows(matches: List<FindCandidate<() -> Unit>>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        ResultGroupHeader(stringResource(R.string.os_feature_search_impl_actions_title))
        matches.forEach { match ->
            FindRow(
                icon = OsIcons.Sliders,
                title = match.title,
                subtitle = match.subtitle,
                onClick = match.value,
            )
        }
    }
}

/** One row of Find: an icon, a name, a line under it, and a chevron. The whole row is the button. */
@Composable
private fun FindRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = OsTheme.colors.inkMuted,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = OsIcons.ChevronRight,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(20.dp),
        )
    }
}
