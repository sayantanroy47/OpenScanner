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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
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
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel

/**
 * The Tools hub (FR-LIB-009): every working tool, grouped, searchable, with Recent and Recommended rows.
 *
 * Opened from the library's Tools action, so every tool is one tap from the hub and two from Home. The screen sends the
 * tool's route up through [onOpen] and never navigates itself.
 */
@Composable
fun ToolsScreen(
    onBack: () -> Unit,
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
        onBack = onBack,
        modifier = modifier,
    )
}

/**
 * The hub with its state given. Filtering by the query happens here, because a tool's words are its strings, and the
 * strings come from the context this composable has.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsContent(
    state: ToolsUiState,
    onAction: (ToolsAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val searching = state.query.isNotBlank()

    // A tool matches when its name, its line and its group's name all contain every word of the query.
    fun matches(tool: ToolDescriptor): Boolean = ToolsCatalog.matches(
        state.query,
        listOf(
            context.getString(tool.titleRes),
            context.getString(tool.subtitleRes),
            context.getString(groupTitleRes(tool.group)),
        ),
    )

    val sections = remember(state.sections, state.query) {
        state.sections.mapNotNull { section ->
            val shown = section.tools.filter { matches(it) }
            if (shown.isEmpty()) null else ToolSection(section.group, shown)
        }
    }
    val recent = if (searching) emptyList() else state.recent
    val recommended = if (searching) state.recommended.filter { matches(it) } else state.recommended

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 6.dp, end = 18.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_tools_impl_cd_back),
                onClick = onBack,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.os_feature_tools_impl_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        Text(
            text = stringResource(R.string.os_feature_tools_impl_subtitle),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
        )

        ToolsSearchField(query = state.query, onQuery = { onAction(ToolsAction.Query(it)) })

        if (searching && sections.isEmpty() && recommended.isEmpty()) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_tools_impl_no_results_title),
                message = stringResource(R.string.os_feature_tools_impl_no_results_message),
                scene = EmptyScene.SEARCH,
                modifier = Modifier.padding(top = 32.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 148.dp),
            ) {
                if (recent.isNotEmpty()) {
                    item(key = "recent") {
                        OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_recent)) {
                            ToolRows(recent) { onAction(ToolsAction.Open(it)) }
                        }
                    }
                }
                if (recommended.isNotEmpty()) {
                    item(key = "recommended") {
                        OsSettingsSectionFrame(title = stringResource(R.string.os_feature_tools_impl_recommended)) {
                            ToolRows(recommended) { onAction(ToolsAction.Open(it)) }
                        }
                    }
                }
                sections.forEach { section ->
                    item(key = "group-${section.group.name}") {
                        OsSettingsSectionFrame(
                            title = stringResource(groupTitleRes(section.group)),
                            art = groupArt(section.group),
                        ) {
                            ToolRows(section.tools) { onAction(ToolsAction.Open(it)) }
                        }
                    }
                }
            }
        }
    }

    state.choosing?.let { tool ->
        DocumentChooser(
            tool = tool,
            documents = state.documents,
            onChoose = { onAction(ToolsAction.ChooseDocument(it)) },
            onDismiss = { onAction(ToolsAction.DismissChooser) },
        )
    }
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
private fun ToolsSearchField(query: String, onQuery: (String) -> Unit) {
    val placeholder = stringResource(R.string.os_feature_tools_impl_search_placeholder)
    val clear = stringResource(R.string.os_feature_tools_impl_cd_clear)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .height(48.dp)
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
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            )
        }
        if (query.isNotEmpty()) {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = clear,
                onClick = { onQuery("") },
                size = 40.dp,
                tint = OsTheme.colors.inkFaint,
            )
        }
    }
}

/**
 * The library the document tool works on, offered as a sheet. Choosing a document opens the tool on it; dismissing the
 * sheet opens nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocumentChooser(
    tool: ToolDescriptor,
    documents: List<Document>,
    onChoose: (Document) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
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
            if (documents.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_tools_impl_chooser_empty),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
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

/** The heading of a group. Each group's name is a string of this module, so a new group needs one here. */
internal fun groupTitleRes(group: ToolGroup): Int = when (group) {
    ToolGroup.SCAN -> R.string.os_feature_tools_impl_group_scan
    ToolGroup.ORGANIZE -> R.string.os_feature_tools_impl_group_organize
    ToolGroup.OPTIMIZE -> R.string.os_feature_tools_impl_group_optimize
    ToolGroup.CONVERT -> R.string.os_feature_tools_impl_group_convert
    ToolGroup.EDIT -> R.string.os_feature_tools_impl_group_edit
    ToolGroup.SIGN -> R.string.os_feature_tools_impl_group_sign
    ToolGroup.SECURE -> R.string.os_feature_tools_impl_group_secure
    ToolGroup.AI -> R.string.os_feature_tools_impl_group_ai
}

/** The paper-cut picture beside a group's heading (idea board 04). */
private fun groupArt(group: ToolGroup): PaperCutArt = when (group) {
    ToolGroup.SCAN -> PaperCutArt.CAMERA
    ToolGroup.ORGANIZE -> PaperCutArt.LIBRARY
    ToolGroup.OPTIMIZE -> PaperCutArt.SPEED
    ToolGroup.CONVERT -> PaperCutArt.PAGE
    ToolGroup.EDIT -> PaperCutArt.TEXT
    ToolGroup.SIGN -> PaperCutArt.APPEARANCE
    ToolGroup.SECURE -> PaperCutArt.PRIVACY
    ToolGroup.AI -> PaperCutArt.ABOUT
}
