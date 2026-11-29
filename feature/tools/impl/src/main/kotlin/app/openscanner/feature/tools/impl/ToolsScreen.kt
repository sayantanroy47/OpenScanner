// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.designsystem.layout.scrolledTopFade
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.AllToolsRoute
import app.openscanner.core.navigation.AutomationsRoute
import app.openscanner.core.navigation.InboxRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel

/**
 * The Tools stop (R.6, T2): six jobs that start from nothing, search over every tool, Recent, Money and records, Suggestions, and
 * All tools. Tools for one document live on that document (its "Do more" sheet), so no document is asked for here until a tool
 * that needs one is opened.
 *
 * The stop is a top-level dock destination, so it has no back arrow (R.4, R.6 fix).
 *
 * The screen sends the route up through [onOpen] and never navigates itself.
 */
@Composable
fun ToolsScreen(
    onOpen: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<ToolsViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.route) {
        state.route?.let { route ->
            onOpen(route)
            viewModel.onAction(ToolsAction.RouteConsumed)
        }
    }
    ToolsContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = null,
        onOpenRoute = onOpen,
        modifier = modifier,
    )
}

/**
 * The Tools stop with its state given. Filtering by the query happens here, because a tool's words are its strings, and the strings
 * come from the context this composable has. [onBack] is null for the stop itself, which is a top-level destination with no back arrow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsContent(
    state: ToolsUiState,
    onAction: (ToolsAction) -> Unit,
    onBack: (() -> Unit)?,
    onOpenRoute: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val searching = state.query.isNotBlank()
    val matching = remember(state.everything, state.query, context) {
        state.everything.filter { toolMatches(context, it, state.query) }
    }
    // The stop's link rows that are not tools: the search finds them by their words too, so "auto" finds Automations (R.6 fix).
    val links = listOf(
        StopLink(
            title = stringResource(R.string.os_feature_tools_impl_automations_title),
            subtitle = stringResource(R.string.os_feature_tools_impl_automations_subtitle),
            icon = OsIcons.Sliders,
            onClick = { onOpenRoute(AutomationsRoute()) },
        ),
        StopLink(
            title = stringResource(R.string.os_feature_tools_impl_suggestions_title),
            subtitle = stringResource(R.string.os_feature_tools_impl_suggestions_subtitle),
            icon = OsIcons.Check,
            onClick = { onOpenRoute(InboxRoute) },
        ),
    )
    val matchingLinks = links.filter { ToolsCatalog.matches(state.query, listOf(it.title, it.subtitle)) }
    val money = state.sections.firstOrNull { it.group == ToolGroup.RECORDS }
    val dockClearance = LocalDockClearance.current

    Column(modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        ScreenHeader(
            title = stringResource(R.string.os_feature_tools_impl_stop_title),
            subtitle = stringResource(R.string.os_feature_tools_impl_stop_subtitle),
            onBack = onBack,
        )
        ToolsSearchField(
            query = state.query,
            placeholder = pluralStringResource(R.plurals.os_feature_tools_impl_search_all, state.everything.size, state.everything.size),
            onQuery = { onAction(ToolsAction.Query(it)) },
        )

        if (searching) {
            if (matching.isEmpty() && matchingLinks.isEmpty()) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_tools_impl_no_results_title),
                    message = stringResource(R.string.os_feature_tools_impl_no_results_message),
                    scene = EmptyScene.SEARCH,
                    modifier = Modifier.padding(top = 32.dp),
                )
            } else {
                // The dock and the work chip stand over the bottom of the list. With the keyboard up the list is short, so its rows sit in
                // that band, and a tap on a result there landed on the chip (DT5-B4). The room is taken from the list's own bottom edge.
                val results = rememberLazyListState()
                LazyColumn(
                    state = results,
                    modifier = Modifier.fillMaxSize().padding(bottom = dockClearance).scrolledTopFade { results.canScrollBackward },
                ) {
                    item(key = "results") {
                        OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_results_heading)) {
                            ToolRows(matching) { onAction(ToolsAction.Open(it)) }
                            matchingLinks.forEachIndexed { index, link ->
                                if (index > 0 || matching.isNotEmpty()) OsDivider()
                                LinkRow(title = link.title, subtitle = link.subtitle, icon = link.icon, onClick = link.onClick)
                            }
                        }
                    }
                }
            }
        } else {
            // The title and the search field stay while the list scrolls: its rows fade out under them rather than being cut (round 4).
            val list = rememberLazyListState()
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().scrolledTopFade { list.canScrollBackward },
                contentPadding = PaddingValues(bottom = dockClearance),
            ) {
                item(key = "jobs") {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_jobs_heading)) {
                        ToolRows(state.jobs) { onAction(ToolsAction.Open(it)) }
                    }
                }
                if (state.recent.isNotEmpty()) {
                    item(key = "recent") {
                        OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_recent)) {
                            ToolRows(state.recent) { onAction(ToolsAction.Open(it)) }
                        }
                    }
                }
                item(key = "automations") {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_automations_heading)) {
                        LinkRow(
                            title = stringResource(R.string.os_feature_tools_impl_automations_title),
                            subtitle = stringResource(R.string.os_feature_tools_impl_automations_subtitle),
                            icon = OsIcons.Sliders,
                            onClick = { onOpenRoute(AutomationsRoute()) },
                        )
                    }
                }
                if (money != null && money.tools.isNotEmpty()) {
                    item(key = "money") {
                        // The same heading as the other sections of this stop: no picture beside it (R.6 fix).
                        OsSettingsSectionFrame(title = stringResource(groupTitleRes(ToolGroup.RECORDS))) {
                            ToolRows(money.tools) { onAction(ToolsAction.Open(it)) }
                        }
                    }
                }
                item(key = "more") {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_more_heading)) {
                        LinkRow(
                            title = stringResource(R.string.os_feature_tools_impl_suggestions_title),
                            subtitle = stringResource(R.string.os_feature_tools_impl_suggestions_subtitle),
                            icon = OsIcons.Check,
                            onClick = { onOpenRoute(InboxRoute) },
                        )
                        OsDivider()
                        LinkRow(
                            title = stringResource(R.string.os_feature_tools_impl_all_title),
                            subtitle = pluralStringResource(
                                R.plurals.os_feature_tools_impl_all_stop_subtitle,
                                state.everything.size,
                                state.everything.size,
                            ),
                            icon = OsIcons.Grid,
                            onClick = { onOpenRoute(AllToolsRoute(documentId = null)) },
                        )
                    }
                }
            }
        }
    }

    state.choosing?.let { tool ->
        DocumentChooser(
            tool = tool,
            documents = state.documents,
            loading = state.loadingDocuments,
            failed = state.documentsFailed,
            onRetry = { onAction(ToolsAction.RetryChooser) },
            onChoose = { onAction(ToolsAction.ChooseDocument(it)) },
            onDismiss = { onAction(ToolsAction.DismissChooser) },
        )
    }
}

/**
 * All tools (R.6): every listed tool in T1's six groups, each with its folded tools, and Advanced last. Opened from the Tools stop
 * with no document, or from a document's "Do more" sheet with [documentId], so the tools that need a document open on it. [openToolId]
 * is a tool Find named: it opens at once, asking for its document first when it needs one (R.6 fix).
 */
@Composable
fun AllToolsScreen(
    documentId: String?,
    onBack: () -> Unit,
    onOpen: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
    openToolId: String? = null,
) {
    val viewModel = osViewModel<ToolsViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.route) {
        state.route?.let { route ->
            onOpen(route)
            viewModel.onAction(ToolsAction.RouteConsumed)
        }
    }
    // The sheet lists the tools that apply to the document it was opened from (A12c-405).
    LaunchedEffect(documentId) {
        documentId?.let { viewModel.onAction(ToolsAction.ForDocument(it)) }
    }
    AllToolsContent(
        state = state,
        documentId = documentId,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
        openToolId = openToolId,
    )
}

/** All tools with its state given. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllToolsContent(
    state: ToolsUiState,
    documentId: String?,
    onAction: (ToolsAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    openToolId: String? = null,
) {
    // The tool Find named opens once: a screen that comes back into view after the tool does not open it again.
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openToolId) {
        if (opened || openToolId == null) return@LaunchedEffect
        opened = true
        state.everything.firstOrNull { it.id == openToolId }?.let { onAction(ToolsAction.Open(it, documentId)) }
    }
    // With a document, a tool that does not apply to it is not listed (A12c-405); with none, every tool is.
    val listed: (ToolDescriptor) -> Boolean = { tool -> state.forDocument?.let { tool.appliesTo(it) } ?: true }
    val dockClearance = LocalDockClearance.current
    Column(modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        ScreenHeader(
            title = stringResource(R.string.os_feature_tools_impl_all_title),
            subtitle = stringResource(R.string.os_feature_tools_impl_all_subtitle),
            onBack = onBack,
        )
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = dockClearance)) {
            state.sections.forEach { section ->
                val shown = (section.tools + section.folded).filter(listed)
                // A group with no tool for this document is not drawn: its heading would stand over nothing.
                if (shown.isNotEmpty()) {
                    item(key = "group-${section.group.name}") {
                        OsSettingsSectionFrame(
                            title = stringResource(groupTitleRes(section.group)),
                            art = groupArt(section.group),
                        ) {
                            ToolRows(shown) { onAction(ToolsAction.Open(it, documentId)) }
                        }
                    }
                }
            }
            val advanced = state.advanced.filter(listed)
            if (advanced.isNotEmpty()) {
                item(key = "advanced") {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_advanced_heading)) {
                        ToolRows(advanced) { onAction(ToolsAction.Open(it, documentId)) }
                    }
                }
            }
        }
    }

    state.choosing?.let { tool ->
        DocumentChooser(
            tool = tool,
            documents = state.documents,
            loading = state.loadingDocuments,
            failed = state.documentsFailed,
            onRetry = { onAction(ToolsAction.RetryChooser) },
            onChoose = { onAction(ToolsAction.ChooseDocument(it)) },
            onDismiss = { onAction(ToolsAction.DismissChooser) },
        )
    }
}

/** Whether [tool] matches [query]: its name, its line and its group's name must contain every word of it. */
private fun toolMatches(context: android.content.Context, tool: ToolDescriptor, query: String): Boolean = ToolsCatalog.matches(
    query,
    listOf(
        context.getString(tool.titleRes),
        context.getString(tool.subtitleRes),
        context.getString(groupTitleRes(tool.group)),
    ),
)

/**
 * A title bar: the heading and its line, with a back arrow when the screen is pushed. A top-level stop passes no [onBack] and draws
 * no arrow, so its heading lines up with its line.
 */
@Composable
private fun ScreenHeader(title: String, subtitle: String, onBack: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = if (onBack != null) 6.dp else 24.dp, end = 18.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_tools_impl_cd_back),
                onClick = onBack,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
    }
    Text(
        text = subtitle,
        color = OsTheme.colors.inkFaint,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
    )
}

/** A link row of the stop that is not a tool (Automations, Suggestions): its words, its icon and where it opens. */
private class StopLink(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

/** A row that opens a screen that is not a tool (Suggestions, All tools). Each row is a whole tap target. */
@Composable
private fun LinkRow(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    OsListRow(
        title = title,
        subtitle = subtitle,
        leading = icon,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The rows of one list: a tool's icon, its name and its line. Each row is a whole tap target. */
@Composable
private fun ToolRows(tools: List<ToolDescriptor>, onOpen: (ToolDescriptor) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        tools.forEachIndexed { index, tool ->
            if (index > 0) OsDivider()
            OsListRow(
                title = stringResource(tool.titleRes),
                subtitle = stringResource(tool.subtitleRes),
                leading = tool.icon,
                onClick = { onOpen(tool) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The search field from the library and search screens: a soft field with the icon, the words typed and a clear. */
@Composable
private fun ToolsSearchField(query: String, placeholder: String, onQuery: (String) -> Unit) {
    val clear = stringResource(R.string.os_feature_tools_impl_cd_clear)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            // A minimum, not a height: at a large font the words grow and a fixed 48 dp would clip them (R4).
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = OsIcons.Search,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = OsTheme.colors.ink),
                cursorBrush = SolidColor(OsTheme.colors.accent),
                decorationBox = { innerTextField -> NamedFieldDecoration(placeholder, innerTextField) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = clear,
                onClick = { onQuery("") },
                tint = OsTheme.colors.inkFaint,
            )
        }
    }
}

/**
 * The library the document tool works on, offered as a sheet. Choosing a document opens the tool on it; dismissing the
 * sheet opens nothing.
 *
 * The sheet opens fully and its list scrolls under the heading. It used to open half-way with a list that did not scroll, so in
 * three-button navigation the rows past the first ran under the back and home buttons and could not be reached (device pass
 * D5-004); Material's sheet keeps the list's end above the bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocumentChooser(
    tool: ToolDescriptor,
    documents: List<Document>,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    onChoose: (Document) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp)) {
            Text(
                text = stringResource(R.string.os_feature_tools_impl_chooser_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(tool.titleRes),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            // A library that could not be read says so and offers a retry; it is not shown as an empty library (A12b-D03).
            // Nothing says "empty" while the list is still being read, and a PDF-only tool names PDFs, not all documents.
            if (failed) {
                Text(
                    text = stringResource(R.string.os_feature_tools_impl_chooser_failed),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                OsTextButton(text = stringResource(R.string.os_feature_tools_impl_chooser_retry), onClick = onRetry)
            } else if (loading) {
                // A line and a bar while the library is read, so the sheet is never blank (R4).
                Text(
                    text = stringResource(R.string.os_feature_tools_impl_chooser_loading),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
            } else if (documents.isEmpty()) {
                // The empty words name what the tool needs: a check needs an evidence scan, not "no documents" (R4).
                Text(
                    text = stringResource(
                        when {
                            tool.id == VERIFY_TOOL_ID -> R.string.os_feature_tools_impl_chooser_empty_evidence
                            tool.pdfOnly -> R.string.os_feature_tools_impl_chooser_empty_pdf
                            else -> R.string.os_feature_tools_impl_chooser_empty
                        },
                    ),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                // No taller than the room under the heading, and no taller than the list: a short library keeps a short sheet.
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    documents.forEachIndexed { index, document ->
                        if (index > 0) OsDivider()
                        OsListRow(
                            title = document.title,
                            subtitle = pluralStringResource(
                                R.plurals.os_feature_tools_impl_chooser_pages,
                                document.pageCount,
                                document.pageCount,
                            ),
                            onClick = { onChoose(document) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/** The heading of a group (T1's six groups). Each group's name is a string of this module. */
internal fun groupTitleRes(group: ToolGroup): Int = when (group) {
    ToolGroup.SCAN -> R.string.os_feature_tools_impl_group_scan
    ToolGroup.START -> R.string.os_feature_tools_impl_group_start
    ToolGroup.PAGES -> R.string.os_feature_tools_impl_group_pages
    ToolGroup.SHARE -> R.string.os_feature_tools_impl_group_share
    ToolGroup.PROTECT -> R.string.os_feature_tools_impl_group_protect
    ToolGroup.RECORDS -> R.string.os_feature_tools_impl_group_records
}

/** The paper-cut picture beside a group's heading (idea board 04). */
private fun groupArt(group: ToolGroup): PaperCutArt = when (group) {
    ToolGroup.SCAN -> PaperCutArt.CAMERA
    ToolGroup.START -> PaperCutArt.LIBRARY
    ToolGroup.PAGES -> PaperCutArt.PAGE
    ToolGroup.SHARE -> PaperCutArt.TEXT
    ToolGroup.PROTECT -> PaperCutArt.PRIVACY
    ToolGroup.RECORDS -> PaperCutArt.APPEARANCE
}
