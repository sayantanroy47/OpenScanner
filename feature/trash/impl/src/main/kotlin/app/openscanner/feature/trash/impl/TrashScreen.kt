// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.trash.impl

import android.text.format.Formatter
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.data.trash.TrashEntry
import app.openscanner.core.designsystem.component.ConfirmDeleteForeverSheet
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsLoadingGate
import app.openscanner.core.designsystem.component.OsSkeletonRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osViewModel

/**
 * The one Trash (Milestone R D3, the redesign's Y2): documents, pages, camera scans, rules, keys and the rest, in one list.
 *
 * A list screen on the workbench's frame (the ROADMAP's call for list screens): the back arrow, "Trash" and its one line
 * of promise, and "Empty Trash" at the end of the header. The chips narrow the list to Documents, Pages or Other, each
 * with its count. Every row says what it was and how long it has left ("Rule · 23 days left"), with Put back and Delete
 * forever.
 *
 * Only Delete forever and Empty Trash ask first, in a sheet that names what goes (D5); Put back acts at once. While the
 * first read runs the screen shows skeleton rows after 300 ms, never "Trash is empty".
 */
@Composable
fun TrashScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<TrashViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    TrashContent(state = state, onAction = viewModel::onAction, onBack = onBack, modifier = modifier)
}

/** Trash's body, given its state as a value, so a test can draw it without a ViewModel. */
@Composable
internal fun TrashContent(
    state: TrashUiState,
    onAction: (TrashAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TrashNotices(state.notice, onAction)

    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_trash_impl_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_trash_impl_intro),
        actions = {
            // Only when there is something to empty; the header keeps its place either way.
            if (state.entries.isNotEmpty()) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_trash_impl_empty_action),
                    onClick = { onAction(TrashAction.AskEmpty) },
                    color = OsTheme.colors.error,
                )
            }
        },
    ) { contentModifier ->
        OsLoadingGate(
            loading = state.loading,
            loadingLabel = stringResource(R.string.os_feature_trash_impl_loading),
            skeleton = { Column { repeat(SKELETON_ROWS) { OsSkeletonRow() } } },
            modifier = contentModifier,
        ) {
            if (state.entries.isEmpty()) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_trash_impl_empty_title),
                    message = stringResource(R.string.os_feature_trash_impl_empty_message),
                    scene = EmptyScene.TRASH,
                )
            } else {
                TrashList(state = state, onAction = onAction)
            }
        }
    }

    when (val asked = state.confirm) {
        null -> Unit
        is TrashConfirm.DeleteForever -> DeleteForeverSheet(asked.entry, onAction)
        TrashConfirm.Empty -> EmptyTrashSheet(state, onAction)
    }
}

@Composable
private fun TrashList(state: TrashUiState, onAction: (TrashAction) -> Unit) {
    val counts = state.counts
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        // The frame already stops the list above the navigation bar (OsWorkbenchListFrame, N1); a raw inset here padded it twice.
        contentPadding = PaddingValues(bottom = OsSpacing.md),
    ) {
        item(key = "filters") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                TrashFilter.entries.forEach { filter ->
                    OsChip(
                        text = stringResource(filterLabel(filter), counts[filter] ?: 0),
                        onClick = { onAction(TrashAction.SetFilter(filter)) },
                        selected = state.filter == filter,
                    )
                }
            }
        }
        val shown = state.shown
        if (shown.isEmpty()) {
            item(key = "none") {
                Text(
                    text = stringResource(R.string.os_feature_trash_impl_filter_empty),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.md),
                )
            }
        }
        items(shown, key = { it.key }) { entry ->
            TrashRow(
                entry = entry,
                daysLeft = state.daysLeft(entry),
                onPutBack = { onAction(TrashAction.PutBack(entry.key)) },
                onDeleteForever = { onAction(TrashAction.AskDeleteForever(entry.key)) },
            )
        }
    }
}

/** One thing in Trash: what it is, its kind and the days it has left, and the two things that can be done with it. */
@Composable
private fun TrashRow(
    entry: TrashEntry,
    daysLeft: Int,
    onPutBack: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    val putBackLabel = stringResource(R.string.os_feature_trash_impl_cd_put_back, entry.title)
    val deleteLabel = stringResource(R.string.os_feature_trash_impl_cd_delete_forever, entry.title)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = OsSpacing.md, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RowArt(entry)
        Column(
            Modifier
                .weight(1f)
                .padding(start = 14.dp),
        ) {
            Text(
                text = entry.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(
                    R.string.os_feature_trash_impl_row_meta,
                    kindLabel(entry),
                    pluralStringResource(R.plurals.os_feature_trash_impl_days_left, daysLeft, daysLeft),
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
            // A row this build cannot put back says why, rather than showing a dimmed button with no reason (A9b-DEF04).
            if (entry is TrashEntry.ItemEntry && !entry.canPutBack) {
                Text(
                    text = stringResource(R.string.os_feature_trash_impl_cannot_put_back),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_trash_impl_put_back),
                    onClick = onPutBack,
                    enabled = entry !is TrashEntry.ItemEntry || entry.canPutBack,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.semantics { contentDescription = putBackLabel },
                )
                OsTextButton(
                    text = stringResource(R.string.os_feature_trash_impl_delete_forever),
                    onClick = onDeleteForever,
                    color = OsTheme.colors.error,
                    modifier = Modifier.semantics { contentDescription = deleteLabel },
                )
            }
        }
    }
}

/** A document keeps the library's look (its page stack); everything else shows the icon of its kind. */
@Composable
private fun RowArt(entry: TrashEntry) {
    val documentEntry = entry as? TrashEntry.DocumentEntry
    val document = documentEntry?.document
    if (documentEntry != null && document != null && !documentEntry.discardedScan) {
        PaperStack(
            pageCount = document.pageCount,
            modifier = Modifier
                .padding(top = 6.dp, end = 6.dp)
                .size(width = 52.dp, height = 68.dp),
        ) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                alignment = Alignment.TopCenter,
            )
        }
    } else {
        Box(Modifier.size(width = 58.dp, height = 48.dp), contentAlignment = Alignment.Center) {
            OsIcon(icon = kindIcon(entry), contentDescription = null, tint = OsTheme.colors.inkMuted)
        }
    }
}

@Composable
private fun DeleteForeverSheet(entry: TrashEntry, onAction: (TrashAction) -> Unit) {
    val pages = (entry as? TrashEntry.DocumentEntry)?.document?.pageCount
    ConfirmDeleteForeverSheet(
        name = entry.title,
        onConfirm = { onAction(TrashAction.Confirm) },
        onDismiss = { onAction(TrashAction.Dismiss) },
        pageCount = pages?.takeIf { it > 0 },
        consequence = stringResource(R.string.os_feature_trash_impl_consequence_item),
    )
}

@Composable
private fun EmptyTrashSheet(state: TrashUiState, onAction: (TrashAction) -> Unit) {
    val context = LocalContext.current
    val count = state.entries.size
    ConfirmSheet(
        title = stringResource(R.string.os_feature_trash_impl_empty_confirm_title),
        consequence = pluralStringResource(
            R.plurals.os_feature_trash_impl_empty_confirm_body,
            count,
            count,
            Formatter.formatShortFileSize(context, state.totalBytes),
        ),
        confirmLabel = stringResource(R.string.os_feature_trash_impl_empty_action),
        keepLabel = stringResource(R.string.os_feature_trash_impl_empty_keep),
        onConfirm = { onAction(TrashAction.Confirm) },
        onDismiss = { onAction(TrashAction.Dismiss) },
    )
}

/** Says what the last action did, once, in the app's snackbar; a document put back can be sent back to Trash from it. */
@Composable
private fun TrashNotices(notice: TrashNotice?, onAction: (TrashAction) -> Unit) {
    val undoHost = LocalUndoHost.current
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    LaunchedEffect(notice?.token) {
        val shown = notice ?: return@LaunchedEffect
        val message = when (shown.kind) {
            TrashNotice.Kind.PUT_BACK -> resources.getString(R.string.os_feature_trash_impl_put_back_message, shown.title)

            TrashNotice.Kind.PUT_BACK_FAILED -> resources.getString(R.string.os_feature_trash_impl_put_back_failed, shown.title)

            TrashNotice.Kind.DELETED_FOREVER -> resources.getString(R.string.os_feature_trash_impl_deleted_forever_message, shown.title)

            TrashNotice.Kind.DELETE_FAILED -> resources.getString(R.string.os_feature_trash_impl_delete_failed, shown.title)

            TrashNotice.Kind.EMPTY_FAILED -> resources.getString(R.string.os_feature_trash_impl_empty_failed)

            TrashNotice.Kind.TRASH_AGAIN_FAILED -> resources.getString(R.string.os_feature_trash_impl_trash_again_failed)

            TrashNotice.Kind.EMPTIED -> resources.getQuantityString(
                R.plurals.os_feature_trash_impl_emptied_message,
                shown.count,
                shown.count,
            )
        }
        val document = shown.undoDocument
        if (document != null) {
            undoHost?.showUndo(message, undoLabel) { onAction(TrashAction.UndoPutBack(document)) }
        } else {
            // A delete forever has nothing to undo, so it is said and offers nothing.
            undoHost?.show(message)
        }
        onAction(TrashAction.NoticeShown)
    }
}

private fun filterLabel(filter: TrashFilter): Int = when (filter) {
    TrashFilter.ALL -> R.string.os_feature_trash_impl_filter_all
    TrashFilter.DOCUMENTS -> R.string.os_feature_trash_impl_filter_documents
    TrashFilter.PAGES -> R.string.os_feature_trash_impl_filter_pages
    TrashFilter.OTHER -> R.string.os_feature_trash_impl_filter_other
}

@Composable
private fun kindLabel(entry: TrashEntry): String = when (entry) {
    is TrashEntry.DocumentEntry -> stringResource(
        if (entry.discardedScan) R.string.os_feature_trash_impl_kind_scan else R.string.os_feature_trash_impl_kind_document,
    )

    is TrashEntry.ItemEntry -> stringResource(entry.labelRes ?: R.string.os_feature_trash_impl_kind_other)
}

/** The kind's icon. Kinds are `TrashKinds` strings; an unknown one (a feature gone from this build) gets the bin. */
private fun kindIcon(entry: TrashEntry): ImageVector = when (entry) {
    is TrashEntry.DocumentEntry -> OsIcons.Camera

    is TrashEntry.ItemEntry -> when (entry.item.kind) {
        TrashKinds.PAGE -> OsIcons.Page
        TrashKinds.RULE, TrashKinds.RECIPE -> OsIcons.Sliders
        TrashKinds.AUTOMATION_KEY -> OsIcons.Shield
        TrashKinds.DESTINATION_PROFILE -> OsIcons.Share
        TrashKinds.BARCODE_SCAN -> OsIcons.Qr
        TrashKinds.HOME_TILE -> OsIcons.Pin
        TrashKinds.PERSON -> OsIcons.IdCard
        TrashKinds.KIT -> OsIcons.Folder
        else -> OsIcons.Delete
    }
}

/** Rows of skeleton while the first read runs; enough to fill a phone's first screen. */
private const val SKELETON_ROWS = 5
