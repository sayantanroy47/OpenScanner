// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.domain.pdf.SidecarFormat
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.structure.PageLabels

/**
 * The PDF structure tools for one document (M3 5.2): making it searchable, its bookmarks, and its page labels. The three are
 * tabs of one screen, opened from the Tools hub or from the document's actions.
 */
@Composable
fun PdfStructureScreen(
    documentId: DocumentId,
    section: PdfStructureSection,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<PdfStructureViewModel>(
        extras = extrasOf(documentId, section),
        key = "pdf-structure-${documentId.value}-${section.name}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    PdfStructureContent(state = state, onAction = viewModel::onAction, onBack = onBack, modifier = modifier)
}

private fun extrasOf(documentId: DocumentId, section: PdfStructureSection): CreationExtras = MutableCreationExtras().apply {
    set(PdfStructureViewModel.DOCUMENT_ID, documentId)
    set(PdfStructureViewModel.SECTION, section)
}

/** The screen given its state. Stateless apart from the text the person is typing, so a screenshot can draw any state. */
@Composable
fun PdfStructureContent(
    state: PdfStructureUiState,
    onAction: (PdfStructureAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Clear of the navigation bar: the app gives screens no insets, and the save button sat under the system's buttons.
    Column(modifier.fillMaxSize().navigationBarsPadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 6.dp, end = 18.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_pdfstructure_impl_cd_back),
                onClick = onBack,
            )
            Text(
                text = stringResource(sectionTitle(state.section)),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            PdfStructureSection.entries.forEach { section ->
                OsChip(
                    text = stringResource(sectionTitle(section)),
                    selected = state.section == section,
                    onClick = { onAction(PdfStructureAction.SelectSection(section)) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }

        if (state.pdfMissing) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_pdfstructure_impl_missing_title),
                message = stringResource(R.string.os_feature_pdfstructure_impl_missing_message),
                modifier = Modifier.padding(24.dp),
            )
            return@Column
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            state.message?.let { message ->
                Text(
                    text = stringResource(messageText(message)),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            when (state.section) {
                PdfStructureSection.SEARCHABLE -> SearchableSection(state, onAction)
                PdfStructureSection.BOOKMARKS -> BookmarksSection(state, onAction)
                PdfStructureSection.LABELS -> LabelsSection(state, onAction)
            }
        }
    }
}

@Composable
private fun SearchableSection(state: PdfStructureUiState, onAction: (PdfStructureAction) -> Unit) {
    val running = state.progress != null
    OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_searchable_mode))
    SearchableMode.entries.forEach { mode ->
        OsChip(
            text = stringResource(modeText(mode)),
            selected = state.mode == mode,
            enabled = !running,
            onClick = { onAction(PdfStructureAction.SetMode(mode)) },
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }
    OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_sidecars))
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        SidecarFormat.entries.forEach { format ->
            OsChip(
                text = stringResource(sidecarText(format)),
                selected = format in state.sidecars,
                enabled = !running,
                onClick = { onAction(PdfStructureAction.ToggleSidecar(format)) },
                modifier = Modifier.padding(end = 8.dp),
            )
        }
    }
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_pdfstructure_impl_searchable_start),
        onClick = { onAction(PdfStructureAction.StartSearchable) },
        enabled = !running && state.pageCount > 0 && !state.loading,
        modifier = Modifier.padding(top = 16.dp),
    )
    state.progress?.let { (done, total) ->
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_searchable_running, done + 1, total),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    when (val result = state.searchable) {
        is SearchableResult.Done -> {
            Text(
                text = stringResource(
                    R.string.os_feature_pdfstructure_impl_searchable_done,
                    result.pagesRead.size,
                    result.pagesKept,
                ),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
            if (result.garbledPages.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.os_feature_pdfstructure_impl_searchable_garbled,
                        result.garbledPages.map { it + 1 }.joinToString(", "),
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (result.failedPages.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.os_feature_pdfstructure_impl_searchable_failed_pages,
                        result.failedPages.map { it + 1 }.joinToString(", "),
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        SearchableResult.NothingToDo -> Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_searchable_nothing),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        is SearchableResult.Failed, null -> Unit
    }
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pdfstructure_impl_undo),
        onClick = { onAction(PdfStructureAction.UndoLastChange) },
        enabled = state.undoable && !running,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun BookmarksSection(state: PdfStructureUiState, onAction: (PdfStructureAction) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf("1") }
    var renaming by rememberSaveable { mutableStateOf<Int?>(null) }

    OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_add))
    OsTextField(
        value = title,
        onValueChange = { title = it },
        label = stringResource(R.string.os_feature_pdfstructure_impl_bookmark_title),
        modifier = Modifier.fillMaxWidth(),
    )
    OsTextField(
        value = page,
        onValueChange = { page = it.filter(Char::isDigit) },
        label = stringResource(R.string.os_feature_pdfstructure_impl_bookmark_page),
        modifier = Modifier.fillMaxWidth(),
    )
    val pageIndex = (page.toIntOrNull() ?: 0) - 1
    OsSecondaryButton(
        text = stringResource(
            if (renaming == null) R.string.os_feature_pdfstructure_impl_bookmark_add_action else R.string.os_feature_pdfstructure_impl_bookmark_rename_action,
        ),
        onClick = {
            val index = renaming
            if (index == null) {
                onAction(PdfStructureAction.AddBookmark(title, pageIndex))
            } else {
                onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Rename(index, title)))
                renaming = null
            }
            title = ""
        },
        enabled = title.isNotBlank() && !state.loading,
        modifier = Modifier.padding(top = 8.dp),
    )

    OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_list))
    if (state.bookmarks.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_empty),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    state.bookmarks.forEachIndexed { index, entry ->
        BookmarkRow(
            entry = entry,
            index = index,
            onAction = onAction,
            onRename = {
                renaming = index
                title = entry.title
            },
        )
    }
    if (state.unmappedBookmarks > 0) {
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_unmapped, state.unmappedBookmarks),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 12.dp)) {
        if (state.autoBookmarksOffered) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_generate),
                onClick = { onAction(PdfStructureAction.GenerateBookmarks) },
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_save),
            onClick = { onAction(PdfStructureAction.SaveBookmarks) },
            enabled = !state.loading,
        )
    }
    OsTextButton(
        text = stringResource(R.string.os_feature_pdfstructure_impl_undo),
        onClick = { onAction(PdfStructureAction.UndoLastChange) },
        enabled = state.undoable,
        modifier = Modifier.padding(top = 4.dp),
    )

    state.proposal?.let { proposal ->
        OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_preview))
        proposal.forEach { entry ->
            OsListRow(
                title = "${"    ".repeat(entry.depth)}${entry.title}",
                subtitle = stringResource(R.string.os_feature_pdfstructure_impl_page_number, entry.pageIndex + 1),
            )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp)) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_use),
                onClick = { onAction(PdfStructureAction.UseProposal) },
                modifier = Modifier.padding(end = 8.dp),
            )
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_discard),
                onClick = { onAction(PdfStructureAction.DiscardProposal) },
            )
        }
    }
}

@Composable
private fun BookmarkRow(
    entry: OutlineEntry,
    index: Int,
    onAction: (PdfStructureAction) -> Unit,
    onRename: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        OsListRow(
            title = "${"    ".repeat(entry.depth)}${entry.title}",
            subtitle = stringResource(R.string.os_feature_pdfstructure_impl_page_number, entry.pageIndex + 1),
            onClick = onRename,
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp)) {
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_nest) { onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Nest(index))) }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_outdent) { onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Outdent(index))) }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_up) { onAction(PdfStructureAction.EditBookmark(BookmarkEdit.MoveUp(index))) }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_down) { onAction(PdfStructureAction.EditBookmark(BookmarkEdit.MoveDown(index))) }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_delete) { onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Delete(index))) }
        }
    }
}

@Composable
private fun BookmarkChip(text: Int, onClick: () -> Unit) {
    OsChip(text = stringResource(text), onClick = onClick, modifier = Modifier.padding(end = 6.dp))
}

@Composable
private fun LabelsSection(state: PdfStructureUiState, onAction: (PdfStructureAction) -> Unit) {
    var startText by rememberSaveable { mutableStateOf("1") }
    var prefix by rememberSaveable { mutableStateOf("") }
    var firstText by rememberSaveable { mutableStateOf("1") }
    var style by rememberSaveable { mutableStateOf(PageLabelStyle.DECIMAL) }

    OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_labels_add))
    OsTextField(
        value = startText,
        onValueChange = { startText = it.filter(Char::isDigit) },
        label = stringResource(R.string.os_feature_pdfstructure_impl_label_start_page),
        modifier = Modifier.fillMaxWidth(),
    )
    OsTextField(
        value = prefix,
        onValueChange = { prefix = it },
        label = stringResource(R.string.os_feature_pdfstructure_impl_label_prefix),
        modifier = Modifier.fillMaxWidth(),
    )
    OsTextField(
        value = firstText,
        onValueChange = { firstText = it.filter(Char::isDigit) },
        label = stringResource(R.string.os_feature_pdfstructure_impl_label_first_number),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp)) {
        PageLabelStyle.entries.forEach { option ->
            OsChip(
                text = stringResource(styleText(option)),
                selected = style == option,
                onClick = { style = option },
                modifier = Modifier.padding(end = 8.dp),
            )
        }
    }
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pdfstructure_impl_label_add_action),
        onClick = {
            onAction(
                PdfStructureAction.AddLabelRange(
                    startPage = (startText.toIntOrNull() ?: 0) - 1,
                    style = style,
                    prefix = prefix,
                    firstNumber = firstText.toIntOrNull() ?: 1,
                ),
            )
        },
        enabled = startText.isNotBlank() && !state.loading,
        modifier = Modifier.padding(top = 8.dp),
    )

    OsSectionHeader(text = stringResource(R.string.os_feature_pdfstructure_impl_labels_list))
    if (state.labelRanges.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_labels_empty),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    state.labelRanges.forEachIndexed { index, range ->
        OsListRow(
            title = stringResource(R.string.os_feature_pdfstructure_impl_label_range, range.startPage + 1),
            subtitle = "${range.prefix}${PageLabels.format(range.style, range.firstNumber)}",
            trailing = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_pdfstructure_impl_label_remove),
                    onClick = { onAction(PdfStructureAction.RemoveLabelRange(index)) },
                )
            },
        )
    }
    if (state.pageCount > 0) {
        val preview = PageLabels.labels(state.pageCount, state.labelRanges).take(PREVIEW_LABELS).joinToString(", ")
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_labels_preview, preview),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_pdfstructure_impl_labels_save),
        onClick = { onAction(PdfStructureAction.SaveLabels) },
        enabled = !state.loading,
        modifier = Modifier.padding(top = 12.dp),
    )
}

private fun sectionTitle(section: PdfStructureSection): Int = when (section) {
    PdfStructureSection.SEARCHABLE -> R.string.os_feature_pdfstructure_impl_tool_searchable_title
    PdfStructureSection.BOOKMARKS -> R.string.os_feature_pdfstructure_impl_tool_bookmarks_title
    PdfStructureSection.LABELS -> R.string.os_feature_pdfstructure_impl_tool_labels_title
}

private fun modeText(mode: SearchableMode): Int = when (mode) {
    SearchableMode.SKIP_PAGES_WITH_TEXT -> R.string.os_feature_pdfstructure_impl_mode_skip
    SearchableMode.REDO_BAD_LAYER -> R.string.os_feature_pdfstructure_impl_mode_redo
    SearchableMode.FORCE -> R.string.os_feature_pdfstructure_impl_mode_force
}

private fun sidecarText(format: SidecarFormat): Int = when (format) {
    SidecarFormat.TXT -> R.string.os_feature_pdfstructure_impl_sidecar_txt
    SidecarFormat.HOCR -> R.string.os_feature_pdfstructure_impl_sidecar_hocr
    SidecarFormat.ALTO -> R.string.os_feature_pdfstructure_impl_sidecar_alto
}

private fun styleText(style: PageLabelStyle): Int = when (style) {
    PageLabelStyle.NONE -> R.string.os_feature_pdfstructure_impl_style_none
    PageLabelStyle.DECIMAL -> R.string.os_feature_pdfstructure_impl_style_decimal
    PageLabelStyle.ROMAN_UPPER -> R.string.os_feature_pdfstructure_impl_style_roman_upper
    PageLabelStyle.ROMAN_LOWER -> R.string.os_feature_pdfstructure_impl_style_roman_lower
    PageLabelStyle.ALPHA_UPPER -> R.string.os_feature_pdfstructure_impl_style_alpha_upper
    PageLabelStyle.ALPHA_LOWER -> R.string.os_feature_pdfstructure_impl_style_alpha_lower
}

private fun messageText(message: PdfStructureMessage): Int = when (message) {
    PdfStructureMessage.SAVED -> R.string.os_feature_pdfstructure_impl_message_saved
    PdfStructureMessage.UNDONE -> R.string.os_feature_pdfstructure_impl_message_undone
    PdfStructureMessage.NOTHING_TO_UNDO -> R.string.os_feature_pdfstructure_impl_message_nothing_to_undo
    PdfStructureMessage.FAILED -> R.string.os_feature_pdfstructure_impl_message_failed
    PdfStructureMessage.NOT_ELIGIBLE -> R.string.os_feature_pdfstructure_impl_message_not_eligible
    PdfStructureMessage.NO_PAGE -> R.string.os_feature_pdfstructure_impl_message_no_page
}

/** How many page labels the preview shows: enough to see the numbering change, few enough to fit a phone. */
private const val PREVIEW_LABELS = 12
