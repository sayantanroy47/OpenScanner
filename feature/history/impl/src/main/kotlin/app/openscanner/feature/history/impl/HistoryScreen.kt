// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.common.OsDates
import app.openscanner.core.data.versions.VersionRecord
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osAssistedViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.Locale

/**
 * The versions of one document (FR-LIB-012, phase 5.5, R.14a): every saved version, newest first, on the workbench list frame, with a
 * preview of the one selected, and restore and delete for it. Opened from the document's actions.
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
    // The restore whose Undo is already offered. A rotation restarts this composition with the same token, and must not offer its Undo again.
    var offeredToken by rememberSaveable { mutableStateOf(state.restoredToken) }
    LaunchedEffect(state.restoredToken) {
        val token = state.restoredToken
        if (token != null && token != offeredToken) {
            offeredToken = token
            undo.showUndo(restoredMessage, undoLabel) { onAction(HistoryAction.UndoRestore) }
        }
    }

    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_history_impl_title),
        onBack = onBack,
        modifier = modifier,
        meta = state.title.takeIf { it.isNotBlank() },
    ) { listModifier ->
        Box(listModifier) {
            if (state.missing) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_history_impl_missing_title),
                    message = stringResource(R.string.os_feature_history_impl_missing_message),
                    modifier = Modifier.padding(24.dp),
                )
            } else if (state.readFailed) {
                // The document may well be there: the read failed, so the screen offers to read it again rather than say it is gone.
                Column(Modifier.padding(24.dp)) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_history_impl_read_failed_title),
                        message = stringResource(R.string.os_feature_history_impl_read_failed_message),
                    )
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_history_impl_read_failed_retry),
                        onClick = { onAction(HistoryAction.Retry) },
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else {
                HistoryBody(state = state, onAction = onAction, modifier = Modifier.fillMaxSize())
            }
            OsSnackbarHost(
                hostState = hostState,
                // Clear of the gesture bar and above the keyboard, as the shell places its snackbar.
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding(),
            )
        }
    }
}

@Composable
private fun HistoryBody(state: HistoryUiState, onAction: (HistoryAction) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // The picked version's preview and Restore sit below the list; when one is picked the screen scrolls down to them (A9e-020).
    val selectedRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(state.selectedId) {
        if (state.selectedId != null) selectedRequester.bringIntoView()
    }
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
            // Until the versions are read the screen says nothing, rather than "No earlier versions yet" for a document that has some.
            if (!state.loading) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_history_impl_empty_title),
                    message = stringResource(R.string.os_feature_history_impl_empty_message),
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        } else {
            OsSectionHeader(text = stringResource(R.string.os_feature_history_impl_list_heading))
            state.versions.forEach { version ->
                OsListRow(
                    title = stringResource(
                        R.string.os_feature_history_impl_row_title,
                        stringResource(toolLabelRes(version.tool)),
                        versionStamp(version.createdAt),
                    ),
                    subtitle = Formatter.formatShortFileSize(context, version.sizeBytes),
                    onClick = { onAction(HistoryAction.Select(version.id)) },
                )
            }
        }

        state.versions.firstOrNull { it.id == state.selectedId }?.let { selected ->
            Column(Modifier.fillMaxWidth().bringIntoViewRequester(selectedRequester)) {
                SelectedVersion(
                    version = selected,
                    preview = state.preview,
                    confirming = state.confirmingDelete,
                    onAction = onAction,
                )
            }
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
            text = pluralStringResource(R.plurals.os_feature_history_impl_preview_pages, preview.count, preview.count),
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
    if (confirming) {
        // A version has no Trash: deleting one is for good, so it asks, naming the version and the space it frees (Y1).
        val context = LocalContext.current
        val made = remember(version.createdAt) { versionStamp(version.createdAt) }
        ConfirmSheet(
            title = stringResource(R.string.os_feature_history_impl_delete_title, made),
            consequence = stringResource(
                R.string.os_feature_history_impl_delete_confirm,
                Formatter.formatShortFileSize(context, version.sizeBytes),
            ),
            confirmLabel = stringResource(R.string.os_feature_history_impl_delete_action),
            keepLabel = stringResource(R.string.os_feature_history_impl_keep),
            onConfirm = { onAction(HistoryAction.ConfirmDelete(version.id)) },
            onDismiss = { onAction(HistoryAction.CancelDelete) },
        )
    }
}

@Composable
private fun PagePreview(page: HistoryPreview.Page) {
    // The JPEG is decoded off the main thread: a preview of up to 1024 px is too much to decode while the screen is being drawn.
    // Nothing is drawn until the decode has finished, so an undecodable preview is the only case that shows the words below.
    val decoded by produceState<DecodedPreview?>(initialValue = null, page) {
        value = DecodedPreview(
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(page.jpeg, 0, page.jpeg.size)?.asImageBitmap() },
        )
    }
    val preview = decoded ?: return
    val bitmap = preview.bitmap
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

/** A preview once it is decoded. [bitmap] is null when the bytes would not decode. */
private class DecodedPreview(val bitmap: ImageBitmap?)

/**
 * When a version was made, as "Oct 26, 2026, 4:57 PM": the medium date, with its year (an old version needs it), and the clock time,
 * both in the words the rest of the app uses (OsDates). Pure, so the layout is tested on the host.
 */
internal fun versionStamp(
    createdAt: Long,
    locale: Locale = Locale.getDefault(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val time = OsDates.at(createdAt, zone)
    return "${OsDates.date(time.toLocalDate(), locale)}, ${OsDates.clock(time, locale)}"
}
