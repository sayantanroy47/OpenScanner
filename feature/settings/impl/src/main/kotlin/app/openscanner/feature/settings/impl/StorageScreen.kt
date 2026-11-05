// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/**
 * The storage manager (M2 6.6, FR-LIB-013): what the library takes, by kind, what Trash holds, and the two clean-ups that give
 * space back.
 *
 * The caches go first because they are made again on demand; the originals, the searchable text, the versions and the voice notes
 * are the person's and are not offered here. A clean-up acts at once and the snackbar says how much it freed (Y1): it removes
 * nothing that does not come back by itself, so asking first would be a question with one answer. Trash is one row with its own
 * figure, and the one place to free it is Trash itself, where "Empty Trash" asks first.
 */
@Composable
fun StorageScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTrash: (() -> Unit)? = null,
) {
    val viewModel = osViewModel<StorageViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    StorageContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onOpenTrash = onOpenTrash,
        modifier = modifier,
    )
}

/** The storage manager's body, given its state as a value, so the screenshot tests draw it without a ViewModel. */
@Composable
internal fun StorageContent(
    state: StorageUiState,
    onAction: (StorageAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTrash: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val undoHost = LocalUndoHost.current
    val freedMessage = state.freed?.let { freed ->
        stringResource(R.string.os_feature_settings_impl_storage_freed, Formatter.formatShortFileSize(context, freed))
    }
    // Said once per clean-up, in the app's one snackbar; the token tells two clean-ups of the same size apart.
    LaunchedEffect(state.freedToken) {
        if (freedMessage != null && state.freedToken > 0L) undoHost?.show(freedMessage)
    }

    OsScreen(
        title = stringResource(R.string.os_feature_settings_impl_storage_title),
        modifier = modifier,
        subtitle = stringResource(R.string.os_feature_settings_impl_storage_screen_subtitle),
        onBack = onBack,
    ) { contentModifier ->
        Column(contentModifier.padding(bottom = 24.dp)) {
            OsBanner(visible = state.failed, onDismiss = { onAction(StorageAction.DismissResult) }) {
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_storage_failed),
                    modifier = Modifier.padding(16.dp),
                )
            }
            val usage = state.usage
            val loaded = state.loaded
            UsageRow(R.string.os_feature_settings_impl_storage_originals, usage.originalBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_renders, usage.cacheBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_text, usage.textBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_versions, usage.versionBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_audio, usage.audioBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_exports, usage.exportBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_other, usage.otherBytes, loaded, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_total, usage.totalBytes, loaded, context)
            OsDivider()
            // Trash's share of the total: deleted things still take space for 30 days, and this row leads to where to free it.
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_storage_trash),
                subtitle = stringResource(R.string.os_feature_settings_impl_storage_trash_subtitle),
                leading = OsIcons.Delete,
                trailing = {
                    Text(
                        text = sizeOrDash(loaded, state.trashBytes) { Formatter.formatShortFileSize(context, it) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.inkMuted,
                    )
                },
                onClick = onOpenTrash,
            )

            OsSectionHeader(text = stringResource(R.string.os_feature_settings_impl_storage_largest))
            if (state.loaded && state.largest.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_storage_largest_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
            }
            state.largest.forEach { document ->
                OsListRow(
                    title = document.title,
                    trailing = {
                        Text(
                            text = Formatter.formatShortFileSize(context, document.total),
                            style = MaterialTheme.typography.bodyMedium,
                            color = OsTheme.colors.inkMuted,
                        )
                    },
                )
                OsDivider()
            }

            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_settings_impl_storage_clear_renders),
                    enabled = !state.working && usage.cacheBytes > 0L,
                    onClick = { onAction(StorageAction.ClearRenders) },
                )
                Spacer(Modifier.height(8.dp))
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_settings_impl_storage_clear_exports),
                    enabled = !state.working && usage.exportBytes > 0L,
                    onClick = { onAction(StorageAction.ClearExports) },
                )
                Spacer(Modifier.height(8.dp))
                // What the two buttons cost, said before the tap rather than in a question after it.
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_storage_clear_renders_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.os_feature_settings_impl_storage_kept),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(horizontal = 22.dp),
            )
        }
    }
}

@Composable
private fun UsageRow(labelRes: Int, bytes: Long, loaded: Boolean, context: android.content.Context) {
    OsListRow(
        title = stringResource(labelRes),
        trailing = {
            Text(
                text = sizeOrDash(loaded, bytes) { Formatter.formatShortFileSize(context, it) },
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.inkMuted,
            )
        },
    )
}

/**
 * A size as the storage manager shows it. Until the first read has finished the figures are not known yet, so the row shows a dash
 * rather than "0 B": an empty-looking figure for a library that is in fact large would read as nothing taken.
 */
internal fun sizeOrDash(loaded: Boolean, bytes: Long, format: (Long) -> String): String =
    if (loaded) format(bytes) else UNKNOWN_SIZE

private const val UNKNOWN_SIZE = "—"
