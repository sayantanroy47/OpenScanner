// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.data.versions.VersionRecord
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osAssistedViewModel
import java.text.DateFormat
import java.util.Date

/**
 * The version history of one document (FR-LIB-012, phase 5.5): every saved version, newest first, with a preview of the one
 * selected, and restore and delete for it. Opened from the document's actions.
 */
@Composable
fun HistoryScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<HistoryViewModel>(
        extras = extrasOf(documentId),
        key = "history-${documentId.value}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    HistoryContent(state = state, onAction = viewModel::onAction, onBack = onBack, modifier = modifier)
}

private fun extrasOf(documentId: DocumentId): CreationExtras = MutableCreationExtras().apply {
    set(HistoryViewModel.DOCUMENT_ID, documentId)
}

/**
 * The screen given its state. Stateless, so a screenshot can draw any state. A successful restore offers Undo in a snackbar, once,
 * because [HistoryUiState.restoredToken] changes only then.
 */
@Composable
fun HistoryContent(
    state: HistoryUiState,
    onAction: (HistoryAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostState = remember { SnackbarHostState() }
    val undo = rememberUndoHost(hostState)
    val undoLabel = stringResource(R.string.os_feature_history_impl_undo)
    val restoredMessage = stringResource(messageRes(state.message ?: HistoryMessage.RESTORED))
    LaunchedEffect(state.restoredToken) {
        state.restoredToken?.let {
            undo.showUndo(restoredMessage, undoLabel) { onAction(HistoryAction.UndoRestore) }
        }
    }

    // Clear of the navigation bar: the app gives screens no insets, and the restore button sat under the system's buttons.
    Box(modifier.fillMaxSize().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 6.dp, end = 18.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsIconButton(
                    icon = OsIcons.Back,
                    contentDescription = stringResource(R.string.os_feature_history_impl_cd_back),
                    onClick = onBack,
                )
                Column(Modifier.padding(start = 4.dp)) {
                    Text(
                        text = stringResource(R.string.os_feature_history_impl_title),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (state.title.isNotBlank()) {
                        Text(
                            text = state.title,
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            if (state.missing) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_history_impl_missing_title),
                    message = stringResource(R.string.os_feature_history_impl_missing_message),
                    modifier = Modifier.padding(24.dp),
                )
            } else {
                HistoryBody(state = state, onAction = onAction, modifier = Modifier.weight(1f))
            }
        }
        OsSnackbarHost(hostState = hostState, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun HistoryBody(state: HistoryUiState, onAction: (HistoryAction) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(
                R.string.os_feature_history_impl_storage,
                Formatter.formatShortFileSize(context, state.storageBytes),
            ),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )

        if (state.versions.isEmpty()) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_history_impl_empty_title),
                message = stringResource(R.string.os_feature_history_impl_empty_message),
                modifier = Modifier.padding(top = 16.dp),
            )
        } else {
            OsSectionHeader(text = stringResource(R.string.os_feature_history_impl_list_heading))
            state.versions.forEach { version ->
                OsListRow(
                    title = stringResource(
                        R.string.os_feature_history_impl_row_title,
                        stringResource(toolLabelRes(version.tool)),
                        dateFormat.format(Date(version.createdAt)),
                    ),
                    subtitle = Formatter.formatShortFileSize(context, version.sizeBytes),
                    onClick = { onAction(HistoryAction.Select(version.id)) },
                )
            }
        }

        state.versions.firstOrNull { it.id == state.selectedId }?.let { selected ->
            SelectedVersion(
                version = selected,
                preview = state.preview,
                confirming = state.confirmingDelete,
                onAction = onAction,
            )
        }

        state.message
            ?.takeIf { it != HistoryMessage.RESTORED }
            ?.let { message ->
                Text(
                    text = stringResource(messageRes(message)),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
    }
}

@Composable
private fun SelectedVersion(
    version: VersionRecord,
    preview: HistoryPreview,
    confirming: Boolean,
    onAction: (HistoryAction) -> Unit,
) {
    OsSectionHeader(text = stringResource(R.string.os_feature_history_impl_selected_heading))
    when (preview) {
        HistoryPreview.None -> Unit
        is HistoryPreview.Page -> PagePreview(page = preview)
        is HistoryPreview.Pages -> Text(
            text = stringResource(R.string.os_feature_history_impl_preview_pages, preview.count),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
        HistoryPreview.Unavailable -> Text(
            text = stringResource(R.string.os_feature_history_impl_preview_unavailable),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    if (confirming) {
        Text(
            text = stringResource(R.string.os_feature_history_impl_delete_confirm),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_history_impl_delete_action),
                onClick = { onAction(HistoryAction.ConfirmDelete(version.id)) },
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_history_impl_keep),
                onClick = { onAction(HistoryAction.CancelDelete) },
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    } else {
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_history_impl_restore),
            onClick = { onAction(HistoryAction.Restore(version.id)) },
            modifier = Modifier.padding(top = 12.dp),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_history_impl_delete),
            onClick = { onAction(HistoryAction.AskDelete) },
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun PagePreview(page: HistoryPreview.Page) {
    val bitmap = remember(page) { BitmapFactory.decodeByteArray(page.jpeg, 0, page.jpeg.size)?.asImageBitmap() }
    if (bitmap == null) {
        Text(
            text = stringResource(R.string.os_feature_history_impl_preview_unavailable),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
    } else {
        Image(
            bitmap = bitmap,
            contentDescription = stringResource(R.string.os_feature_history_impl_preview_description),
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
    }
}
