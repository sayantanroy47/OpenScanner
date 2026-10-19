// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.search.AnswerComposer
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.adaptive.LocalOsWindowSize

/**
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
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val focusRequester = androidx.compose.runtime.remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // The folder from Home is run once, so closing it does not run it again when the folders next change.
    var openedFromHome by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // The result whose long press asked to delete it, until the person answers.
    var pendingDelete by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        // Focus on entry, once: re-requesting it on every recomposition would fight the user for the
        // caret while they scroll the results.
        focusRequester.requestFocus()
    }
    LaunchedEffect(openSmartFolderId, state.smartFolders) {
        val id = openSmartFolderId ?: return@LaunchedEffect
        if (!openedFromHome && state.smartFolders.any { it.folder.id == id }) {
            openedFromHome = true
            viewModel.onAction(SearchAction.OpenFolder(id))
        }
    }

    Column(modifier.fillMaxSize().statusBarsPadding()) {
        // The board's search bar: back, and the soft field with the search icon, the query and a clear.
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 18.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_search_impl_cd_back),
                onClick = onBack,
            )
            Row(
                Modifier
                    .weight(1f)
                    .height(48.dp)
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
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
                if (state.query.isNotEmpty()) {
                    OsIconButton(
                        icon = OsIcons.Close,
                        contentDescription = stringResource(R.string.os_feature_search_impl_cd_clear),
                        onClick = { viewModel.onAction(SearchAction.Clear) },
                        size = 40.dp,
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
        if (state.query.isBlank()) {
            SmartViewsRow(
                smartFolders = state.smartFolders,
                onOpenFolder = { viewModel.onAction(SearchAction.OpenFolder(it)) },
                onOpenTimeline = onOpenTimeline,
            )
        } else if (state.isSavedQuery || state.canSave) {
            SavedQueryActions(
                isSaved = state.isSavedQuery,
                onSave = { viewModel.onAction(SearchAction.SaveFolder) },
                onRemove = { viewModel.onAction(SearchAction.RemoveFolder) },
                pin = if (state.isSavedQuery) smartPin else null,
            )
        }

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
                )
            }

            state.isIndexEmpty -> {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_search_impl_empty_index),
                    art = PaperCutArt.LIBRARY,
                    message = stringResource(R.string.os_feature_search_impl_empty_index_subtitle),
                )
            }

            state.results.isEmpty() -> {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_search_impl_prompt),
                    art = PaperCutArt.TEXT,
                    message = stringResource(R.string.os_feature_search_impl_prompt_subtitle),
                )
            }

            else -> {
                ResultList(
                    state = state,
                    pageInfo = pageInfo,
                    onOpen = { hit -> viewModel.onAction(SearchAction.Open(hit.documentId, hit.pageId)) },
                    onDelete = { pendingDelete = it },
                )
            }
        }
    }

    // A long press is easy to make by accident while scrolling, so it asks before a document goes to the trash.
    pendingDelete?.let { documentId ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.os_feature_search_impl_delete_title)) },
            text = { Text(stringResource(R.string.os_feature_search_impl_delete_message)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_search_impl_delete_confirm),
                    onClick = {
                        pendingDelete = null
                        viewModel.onAction(SearchAction.Delete(documentId))
                    },
                )
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_search_impl_delete_cancel),
                    onClick = { pendingDelete = null },
                )
            },
        )
    }
}

/** What a result row shows about its page: the thumbnail and the page's number, or no number for a PDF document's title row. */
data class PageInfo(val thumbPath: String?, val number: Int?)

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
@Composable
private fun ResultList(
    state: SearchUiState,
    pageInfo: suspend (String) -> PageInfo?,
    onOpen: (SearchHit) -> Unit,
    onDelete: (String) -> Unit,
) {
    var filter by remember { mutableStateOf(ResultFilter.ALL) }

    val matches = when (filter) {
        ResultFilter.ALL -> state.results
        ResultFilter.TITLES -> state.results.filter { it.matchedInTitle }
        ResultFilter.TEXT -> state.results.filter { !it.matchedInTitle }
    }
    val titleMatches = matches.filter { it.matchedInTitle }
    val textMatches = matches.filter { !it.matchedInTitle }

    // A reading column: on a wide window the results keep to a comfortable measure and sit centred (FR-UX-008).
    val maxWidth = OsWindowLayout.contentMaxWidth(LocalOsWindowSize.current.width)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.fillMaxSize().widthIn(max = maxWidth),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 32.dp),
        ) {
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
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    text = pluralStringResource(
                        R.plurals.os_feature_search_impl_result_count,
                        matches.size,
                        matches.size,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
                )
            }
            if (titleMatches.isNotEmpty()) {
                item(key = "header-titles") {
                    ResultGroupHeader(stringResource(R.string.os_feature_search_impl_in_titles))
                }
                items(titleMatches, key = { "t" + it.pageId + it.documentId }) { hit ->
                    ResultRow(
                        hit = hit,
                        pageInfo = pageInfo,
                        onOpen = { onOpen(hit) },
                        onDelete = { onDelete(hit.documentId) },
                    )
                }
            }
            if (textMatches.isNotEmpty()) {
                item(key = "header-text") { ResultGroupHeader(stringResource(R.string.os_feature_search_impl_in_text)) }
                items(textMatches, key = { "x" + it.pageId + it.documentId }) { hit ->
                    ResultRow(
                        hit = hit,
                        pageInfo = pageInfo,
                        onOpen = { onOpen(hit) },
                        onDelete = { onDelete(hit.documentId) },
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
        modifier = Modifier.padding(top = 14.dp, bottom = 8.dp),
    )
}

/**
  * One result as the board draws it: the page's thumbnail, the document's title, "Page 7 · Mon", and the matched text
  * with the
  * match highlighted. The title is highlighted too when that is where the query matched. Moving the document to the
  * trash is
 * a long press, as in the library.
 */
@Composable
private fun ResultRow(
    hit: SearchHit,
    pageInfo: suspend (String) -> PageInfo?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val info by androidx.compose.runtime.produceState<PageInfo?>(null, hit.pageId) { value = pageInfo(hit.pageId) }
    val mark = OsTheme.colors.accent.copy(alpha = 0.3f)
    val deleteLabel = stringResource(R.string.os_feature_search_impl_cd_delete)
    Column(Modifier.fillMaxWidth()) {
        androidx.compose.material3.HorizontalDivider(color = OsTheme.colors.outline)
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = deleteLabel,
                    onLongClick = onDelete,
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
                .padding(vertical = 12.dp),
        ) {
            PaperStack(pageCount = 1, modifier = Modifier.size(width = 44.dp, height = 58.dp)) {
                PageThumbnail(
                    path = info?.thumbPath,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    alignment = Alignment.TopCenter,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (hit.matchedInTitle)
                        highlighted(
                            hit.snippetFor(hit.title),
                            mark,
                        )
                    else
                        AnnotatedString(hit.title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(
                        info?.number?.let { stringResource(R.string.os_feature_search_impl_page_number, it) },
                        relativeDay(hit.updatedAt),
                    ).joinToString(" · "),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (!hit.matchedInTitle && hit.snippet.isNotBlank()) {
                    Text(
                        // The page's line breaks are the scanner's, not the reader's: one sentence reads better in
                        // three lines.
                        text = highlighted(hit.snippet.replace(Regex("\\s+"), " ").trim(), mark),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

/**
  * The title with the query's words bracketed, so a title match is marked the same way a text match is. The index
  * brackets the
 * snippet, not the title, so the bracketed words of the snippet are found again in the title.
 */
private fun SearchHit.snippetFor(title: String): String {
    val words = Regex("\\[([^\\]]+)]").findAll(snippet).map { it.groupValues[1] }.toSet()
    if (words.isEmpty()) return title
    var out = title
    words.forEach { word -> out = out.replace(Regex(Regex.escape(word), RegexOption.IGNORE_CASE)) { "[${it.value}]" } }
    return out
}

/**
  * The snippet with the index's `[match]` brackets turned into the board's highlighter: a soft saffron mark behind the
  * matched
 * words, and no brackets left in the text.
 */
private fun highlighted(text: String, mark: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    val pattern = Regex("\\[([^\\]]*)]")
    pattern.findAll(text).forEach { match ->
        append(text.substring(i, match.range.first))
        withStyle(SpanStyle(background = mark)) { append(match.groupValues[1]) }
        i = match.range.last + 1
    }
    append(text.substring(i))
}

/** "today", a weekday this week, or "28 Sep" before that, as the board's result rows date a page. */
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
            java.time.format.DateTimeFormatter.ofPattern("EEE", locale).format(day)
        }

        else -> {
            java.time.format.DateTimeFormatter.ofPattern("d MMM", locale).format(day)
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
) {
    LazyRow(
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "timeline") {
            OsChip(
                text = stringResource(R.string.os_feature_search_impl_timeline),
                onClick = onOpenTimeline,
            )
        }
        items(smartFolders, key = { it.folder.id }) { row ->
            val label = row.count?.let { count ->
                stringResource(R.string.os_feature_search_impl_folder_chip, row.folder.name, count)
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
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSaved) {
            Text(
                text = stringResource(R.string.os_feature_search_impl_saved_folder),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(start = 6.dp),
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
