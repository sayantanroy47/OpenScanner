// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.PageRanges
import app.openscanner.core.domain.pdf.PageSelection
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osAssistedViewModel

/**
 * Merges PDF documents into one (FR-PDF-002, R.14a). The documents are the strip on the desk, in the order their pages will follow.
 * The order and the bookmark switch are the everyday choices; each document's pages, its bookmarks and any password sit under
 * Advanced. The primary names the merge: "Merge 3 documents".
 *
 * [initialDocumentId] is the document the merge was started from, when there was one; [initialDocumentIds] are the documents the library
 * sent, in the order they were chosen (DF1-014).
 */
@Composable
fun MergeScreen(
    initialDocumentId: DocumentId?,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the document the merge made, which the finished card offers first (A6b-022). */
    onOpenDocument: (String) -> Unit = {},
    initialDocumentIds: List<DocumentId> = emptyList(),
) {
    val viewModel = osAssistedViewModel<MergeViewModel>(extras = rememberToolExtras())
    val state by viewModel.state.collectAsStateWithLifecycle()
    val defaultTitle = stringResource(R.string.os_feature_pagetools_impl_merge_default_title)
    val startKey = (listOfNotNull(initialDocumentId) + initialDocumentIds).joinToString { it.value }
    LaunchedEffect(startKey) {
        viewModel.onAction(MergeAction.Start(initialDocumentId, defaultTitle, initialDocumentIds))
    }
    MergeContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onDone = onDone,
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

@Composable
private fun MergeContent(
    state: MergeUiState,
    onAction: (MergeAction) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onOpenDocument: (String) -> Unit,
    modifier: Modifier,
) {
    var pickerOpen by remember { mutableStateOf(false) }
    val finished = state.resultDocumentId != null
    val count = state.entries.size
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_merge_working),
        busy = state.busy,
        done = state.progressDone,
        total = state.progressTotal,
        onStop = { onAction(MergeAction.Stop) },
    )
    val job: WorkbenchJob = when {
        finished -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_merge_made),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_merge_done),
            nextStep = stringResource(R.string.os_feature_pagetools_impl_done),
            onNextStep = onDone,
        )

        state.failedWrite -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(MergeAction.Merge) },
        )

        working != null -> working

        else -> WorkbenchJob.Ready
    }
    // The heading counts the pages the merge writes: a typed range takes only its pages, and a locked document has none to count yet.
    val totalPages = state.entries.sumOf { pagesWritten(it) }

    // A merge that is writing is not left: leaving would cancel it part way. Stop ends it.
    BackHandler(enabled = state.busy) { }
    OsWorkbench(
        title = stringResource(R.string.os_feature_pagetools_impl_merge_title),
        onBack = { if (!state.busy) onBack() },
        // Until there are two documents, the one primary action is to add one: a greyed "Merge 0 documents" told nobody what to do
        // (critique 2026-10-26), and "Merge 1 document" was a dead end (DF1-014).
        primaryLabel = when {
            finished -> stringResource(R.string.os_feature_pagetools_impl_workbench_open_result)
            count < 2 -> stringResource(R.string.os_feature_pagetools_impl_merge_add_button)
            else -> pluralStringResource(R.plurals.os_feature_pagetools_impl_merge_run_to, count, count)
        },
        onPrimary = {
            when {
                finished -> state.resultDocumentId?.let(onOpenDocument) ?: onDone()
                count < 2 -> pickerOpen = true
                else -> onAction(MergeAction.Merge)
            }
        },
        primaryEnabled = finished || (count < 2 && !state.busy) || state.canMerge,
        page = { MergeDesk(state = state, modifier = Modifier.fillMaxSize()) },
        options = { MergeOptions(state = state, onAction = onAction, onAddOpen = { pickerOpen = true }) },
        modifier = modifier,
        job = job,
        sheetHeading = if (totalPages >
            0
        )
            pluralStringResource(R.plurals.os_feature_pagetools_impl_merge_pages, totalPages, totalPages)
        else
            null,
        advancedInside = listOf(
            stringResource(R.string.os_feature_pagetools_impl_merge_output_title),
            stringResource(R.string.os_feature_pagetools_impl_merge_advanced_names),
        ),
        advanced = { MergeAdvanced(state = state, onAction = onAction) },
    )

    if (pickerOpen) {
        MergePicker(
            library = state.library,
            // A scan that is in the merge, or whose PDF copy is, is not offered again (A6-010).
            added = state.entries.flatMap { listOfNotNull(it.documentId, it.scanId) },
            onAdd = {
                onAction(MergeAction.Add(it))
                pickerOpen = false
            },
            onDismiss = { pickerOpen = false },
        )
    }
}

/**
 * The desk: the documents as cover pictures, left to right in the order their pages follow. Before any document is added, the desk says
 * what to do; while the first documents open, it is a skeleton.
 */
@Composable
private fun MergeDesk(state: MergeUiState, modifier: Modifier) {
    if (state.entries.isEmpty()) {
        Column(modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.Center) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_merge_empty),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
        return
    }
    Column(modifier, verticalArrangement = Arrangement.Center) {
        LazyRow(
            Modifier.fillMaxWidth().padding(vertical = 24.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(state.entries, key = { _, entry -> entry.documentId.value }) { index, entry ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CoverDesk(
                        thumbPath = entry.thumbPath,
                        description = "${index + 1}. ${entry.title}",
                        modifier = Modifier.width(MERGE_COVER_WIDTH).aspectRatio(A4_ASPECT),
                        badge = if (entry.locked) stringResource(R.string.os_feature_pagetools_impl_merge_badge_locked) else null,
                    )
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = OsTheme.colors.ink,
                        modifier = Modifier.width(MERGE_COVER_WIDTH).padding(top = 6.dp),
                    )
                }
            }
        }
        // One document is not a merge yet: the desk says what the next step is, beside the primary Add button.
        if (state.entries.size == 1) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_merge_add_one_more),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

/** The options sheet: add a document, one bookmark per file, and the order of the documents with its move and remove controls. */
@Composable
private fun ColumnScope.MergeOptions(state: MergeUiState, onAction: (MergeAction) -> Unit, onAddOpen: () -> Unit) {
    // Until a document is in, adding one is the primary action itself, so it is not offered twice.
    if (state.entries.isNotEmpty()) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_merge_add_button),
            onClick = onAddOpen,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    state.copyingTitle?.let { title ->
        Text(
            text = stringResource(R.string.os_feature_pagetools_impl_merge_making_copy, title),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
    }
    // An error is shown before the list, so a document that could not be added says why even when it is the first one.
    if (!state.failedWrite) state.errorKey?.let { PdfErrorLine(it) }
    if (state.entries.isEmpty()) return
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_merge_per_file),
        checked = state.bookmarkEachFile,
        onCheckedChange = { onAction(MergeAction.SetBookmarkEachFile(it)) },
    )
    Text(
        text = stringResource(R.string.os_feature_pagetools_impl_merge_order_header),
        style = MaterialTheme.typography.labelMedium,
        color = OsTheme.colors.inkMuted,
    )
    state.entries.forEachIndexed { index, entry ->
        OrderRow(index = index, count = state.entries.size, entry = entry, onAction = onAction)
    }
}

/** One document in the order: its title and page count, and its move and remove controls, each a 48 dp target. */
@Composable
private fun OrderRow(index: Int, count: Int, entry: MergeEntry, onAction: (MergeAction) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(entry.title, style = MaterialTheme.typography.titleSmall, color = OsTheme.colors.ink)
            Text(
                text = if (entry.locked) {
                    stringResource(R.string.os_feature_pagetools_impl_merge_locked)
                } else {
                    pluralStringResource(R.plurals.os_feature_pagetools_impl_merge_pages, entry.pageCount, entry.pageCount)
                },
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
        OsIconButton(
            icon = OsIcons.NudgeLeft,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_move_up),
            enabled = index > 0,
            onClick = { onAction(MergeAction.Move(index, -1)) },
        )
        OsIconButton(
            icon = OsIcons.NudgeRight,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_move_down),
            enabled = index < count - 1,
            onClick = { onAction(MergeAction.Move(index, 1)) },
        )
        OsIconButton(
            icon = OsIcons.Remove,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_remove_document),
            onClick = { onAction(MergeAction.Remove(index)) },
        )
    }
}

/** Advanced: the output's title, and for each document its page range, its bookmarks, or the password it needs. */
@Composable
private fun ColumnScope.MergeAdvanced(state: MergeUiState, onAction: (MergeAction) -> Unit) {
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_merge_output_header))
    PdfTextField(
        value = state.outputTitle,
        onValueChange = { onAction(MergeAction.SetOutputTitle(it)) },
        label = stringResource(R.string.os_feature_pagetools_impl_merge_output_title),
    )
    state.entries.forEachIndexed { index, entry ->
        Text(
            text = stringResource(R.string.os_feature_pagetools_impl_merge_advanced_each) + ": " + entry.title,
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        if (entry.locked) {
            LockedEntry(index = index, onAction = onAction)
        } else {
            PdfTextField(
                value = entry.range,
                onValueChange = { onAction(MergeAction.SetRange(index, it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_merge_range),
            )
            // A range that does not read says so under its own field, which is where the person has to fix it, not only at the top.
            if (entry.range.isNotBlank()) {
                (PageRanges.parse(entry.range, entry.pageCount) as? PageSelection.Invalid)?.let { PdfErrorLine(it.reasonKey) }
            }
            OsSwitchRow(
                title = stringResource(R.string.os_feature_pagetools_impl_merge_keep_bookmarks),
                checked = entry.keepBookmarks,
                onCheckedChange = { onAction(MergeAction.SetKeepBookmarks(index, it)) },
            )
        }
    }
    if (!state.failedWrite) state.errorKey?.let { PdfErrorLine(it) }
}

/** The pages a merge writes from [entry]: its typed range, or every page; none while it is locked. */
private fun pagesWritten(entry: MergeEntry): Int = when {
    entry.locked -> 0
    entry.range.isBlank() -> entry.pageCount
    else -> (PageRanges.parse(entry.range, entry.pageCount) as? PageSelection.Parsed)?.flattened()?.size ?: 0
}

/** A locked document's password, typed here so its pages can be counted and merged. */
@Composable
private fun LockedEntry(index: Int, onAction: (MergeAction) -> Unit) {
    var password by remember(index) { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PdfTextField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.os_feature_pagetools_impl_password_label),
            password = true,
            modifier = Modifier.weight(1f),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_pagetools_impl_password_open),
            onClick = {
                onAction(MergeAction.Unlock(index, password))
                password = ""
            },
            enabled = password.isNotEmpty(),
        )
    }
}

/** The documents in the library that are not yet in the merge, one tap each, in a sheet. */
@Composable
private fun MergePicker(
    library: List<app.openscanner.core.model.Document>,
    added: List<DocumentId>,
    onAdd: (DocumentId) -> Unit,
    onDismiss: () -> Unit,
) {
    val available = library.filter { document -> document.id !in added }
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_pagetools_impl_merge_add_header),
    ) {
        if (available.isEmpty()) {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_merge_none_available))
        }
        available.forEach { document ->
            OsListRow(title = document.title, onClick = { onAdd(document.id) })
        }
    }
}

private val MERGE_COVER_WIDTH = 120.dp
