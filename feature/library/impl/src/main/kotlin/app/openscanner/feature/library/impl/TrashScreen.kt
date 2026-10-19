// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.Document
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osViewModel
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Instant

/**
 * The trash (FR-LIB-006).
 *
 * A deleted document is not gone: its row and its files stay for
 * [LibraryTrashViewModel.RETENTION_DAYS], which is what makes "delete" reversible and what the undo
 * affordance after a delete is promising. This screen is where that promise is kept — the documents
 * waiting, how long each has left, and the two things a user can do with one: put it back, or remove it
 * now.
 *
 * **"Delete forever" is the one irreversible action in the app**, so it is the one place an undo would be a
 * lie. It still reports through the shell's snackbar rather than a dialog, because a dialog per row would
 * be worse than the mistake it prevents — and the row is already in the trash, which is the confirmation.
 *
 * The retention period is stated on screen rather than left to be discovered: "how long do I have?" is the
 * first question a trash raises, and a user who has to guess will assume the answer is "not long".
 *
 * **It takes no repository and no actions object (1.1-19 step 5):** `LibraryTrashViewModel` carries
 * `@Inject`/`@ViewModelKey` and the graph supplies them.
 */
@Composable
fun TrashScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    undoHost: UndoHost? = null,
) {
    val viewModel = osViewModel<LibraryTrashViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    val restoredMessage = stringResource(R.string.os_feature_library_impl_restored_message)
    val deletedMessage = stringResource(R.string.os_feature_library_impl_deleted_forever_message)
    val backLabel = stringResource(R.string.os_feature_library_impl_cd_back)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)

    // Restore is undoable: trashing it again is lossless, because the files never moved.
    LaunchedEffect(state.lastRestored) {
        val restored = state.lastRestored ?: return@LaunchedEffect
        undoHost?.showUndo(restoredMessage, undoLabel) {
            viewModel.onAction(TrashAction.UndoRestore(restored.id))
        }
        viewModel.onAction(TrashAction.DismissUndo)
    }
    // A purge is not undoable, so it says so and offers nothing. `show` rather than `showUndo` is the API
    // telling the truth: there is no callback that could put the files back.
    LaunchedEffect(state.lastPurged) {
        if (state.lastPurged == null) return@LaunchedEffect
        undoHost?.show(deletedMessage)
        viewModel.onAction(TrashAction.DismissUndo)
    }

    OsScreen(
        title = stringResource(R.string.os_feature_library_impl_trash_title),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = backLabel,
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            if (state.documents.isEmpty()) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_library_impl_trash_empty_title),
                    scene = EmptyScene.TRASH,
                    message = stringResource(R.string.os_feature_library_impl_trash_empty_message),
                )
            } else {
                Text(
                    text = stringResource(R.string.os_feature_library_impl_trash_intro),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.documents, key = { it.id.value }) { document ->
                        TrashRow(
                            document = document,
                            daysLeft = LibraryTrashViewModel.daysLeft(document, state.now),
                            onRestore = { viewModel.onAction(TrashAction.Restore(document.id)) },
                            onDeleteForever = { viewModel.onAction(TrashAction.Purge(document.id)) },
                        )
                    }
                }
            }
        }
    }
}

/** One trashed document: what it is, how long it has left, and the two things that can be done with it. */
@Composable
private fun TrashRow(
    document: Document,
    daysLeft: Int,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    // The library's own look for a document, a page stack and its title, with the two things the trash can do with it.
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        PaperStack(
            pageCount = document.pageCount,
            modifier = Modifier.padding(top = 6.dp, end = 6.dp).size(width = 52.dp, height = 68.dp),
        ) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                alignment = Alignment.TopCenter,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = document.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = pluralStringResource(
                    R.plurals.os_feature_library_impl_days_left,
                    daysLeft,
                    deletedOn(document.trashedAt),
                    daysLeft,
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_library_impl_restore_action),
                    onClick = onRestore,
                    color = OsTheme.colors.ink,
                )
                OsTextButton(
                    text = stringResource(R.string.os_feature_library_impl_delete_forever_action),
                    onClick = onDeleteForever,
                    color = OsTheme.colors.error,
                )
            }
        }
    }
}

/**
 * The day a document was trashed, in the device's locale and zone.
 *
 * The crossing from `kotlin.time` to `java.time` happens **here and only here**, at the point of
 * formatting: everything the app reasons about is `kotlin.time`, and `java.time` is present only because
 * that is where the locale-aware date formatters live. The first attempt at this screen did the arithmetic
 * in `java.time` as well, which cannot work — `java.time.Duration.between` wants a `Temporal`, and a
 * `kotlin.time.Instant` is not one.
 *
 * Built per call rather than cached in a field: caching `Locale.getDefault()` is what lint's
 * `ConstantLocale` flags, and it would keep showing the old locale's format after a language change.
 */
private fun deletedOn(trashedAt: Instant?): String {
    val instant = trashedAt ?: return ""
    val formatter = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
    return formatter.format(
        java.time.Instant.ofEpochMilli(instant.toEpochMilliseconds()).atZone(ZoneId.systemDefault()),
    )
}
