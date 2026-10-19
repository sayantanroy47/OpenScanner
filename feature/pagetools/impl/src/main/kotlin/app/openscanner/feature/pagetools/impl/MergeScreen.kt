// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/**
 * Merges PDF documents into one (FR-PDF-002). The documents are added from the library, put in the order their pages should
 * follow, and each can give a page range, keep its bookmarks, and be locked until its password is typed.
 *
 * [initialDocumentId] is the document the merge was started from, when there was one.
 */
@Composable
fun MergeScreen(
    initialDocumentId: DocumentId?,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<MergeViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val defaultTitle = stringResource(R.string.os_feature_pagetools_impl_merge_default_title)
    val startKey = initialDocumentId?.value.orEmpty()
    LaunchedEffect(startKey) {
        viewModel.onAction(MergeAction.Start(initialDocumentId, defaultTitle))
    }
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_merge_title),
        modifier = modifier,
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            if (state.resultDocumentId != null) {
                PdfIntro(stringResource(R.string.os_feature_pagetools_impl_merge_done))
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_done),
                    onClick = onDone,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                )
                return@OsScreen
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                item(key = "add") {
                    OsSectionHeader(stringResource(R.string.os_feature_pagetools_impl_merge_add_header))
                    AddChips(state.library, state.entries.map { it.documentId }, onAdd = { viewModel.onAction(MergeAction.Add(it)) })
                }
                if (state.entries.isEmpty()) {
                    item(key = "empty") { PdfIntro(stringResource(R.string.os_feature_pagetools_impl_merge_empty)) }
                }
                itemsIndexed(state.entries, key = { _, entry -> entry.documentId.value }) { index, entry ->
                    EntryRow(
                        index = index,
                        count = state.entries.size,
                        entry = entry,
                        onAction = viewModel::onAction,
                    )
                }
                item(key = "output") {
                    OsSectionHeader(stringResource(R.string.os_feature_pagetools_impl_merge_output_header))
                    PdfTextField(
                        value = state.outputTitle,
                        onValueChange = { viewModel.onAction(MergeAction.SetOutputTitle(it)) },
                        label = stringResource(R.string.os_feature_pagetools_impl_merge_output_title),
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_pagetools_impl_merge_per_file),
                        checked = state.bookmarkEachFile,
                        onCheckedChange = { viewModel.onAction(MergeAction.SetBookmarkEachFile(it)) },
                    )
                }
            }
            state.errorKey?.let { PdfErrorLine(it) }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_merge_run),
                onClick = { viewModel.onAction(MergeAction.Merge) },
                enabled = state.canMerge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
            )
        }
    }
}

/** The library's PDF documents not yet in the merge, as chips to add them in one tap. */
@Composable
private fun AddChips(
    library: List<app.openscanner.core.model.Document>,
    added: List<DocumentId>,
    onAdd: (DocumentId) -> Unit,
) {
    val available = library.filter { document -> document.id !in added }
    if (available.isEmpty()) {
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_merge_none_available))
        return
    }
    LazyRow(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(available, key = { it.id.value }) { document ->
            OsChip(text = document.title, onClick = { onAdd(document.id) }, leading = OsIcons.Add)
        }
    }
}

/**
 * One document in the merge: its title and page count, its range, whether it keeps its bookmarks, its place in the order, and
 * a password field while it is locked.
 */
@Composable
private fun EntryRow(
    index: Int,
    count: Int,
    entry: MergeEntry,
    onAction: (MergeAction) -> Unit,
) {
    var password by remember(entry.documentId) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                icon = OsIcons.ChevronUp,
                contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_move_up),
                enabled = index > 0,
                onClick = { onAction(MergeAction.Move(index, -1)) },
            )
            OsIconButton(
                icon = OsIcons.ChevronDown,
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
        if (entry.locked) {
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
        } else {
            PdfTextField(
                value = entry.range,
                onValueChange = { onAction(MergeAction.SetRange(index, it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_merge_range),
            )
            OsSwitchRow(
                title = stringResource(R.string.os_feature_pagetools_impl_merge_keep_bookmarks),
                checked = entry.keepBookmarks,
                onCheckedChange = { onAction(MergeAction.SetKeepBookmarks(index, it)) },
            )
        }
    }
}
