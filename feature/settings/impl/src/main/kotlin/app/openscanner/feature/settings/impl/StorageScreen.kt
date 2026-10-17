// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/** Which clean-up the person has asked to confirm, if any. */
private enum class PendingClean { RENDERS, EXPORTS }

/**
 * The storage manager (M2 6.6, FR-LIB-013): what the library takes, by kind, and the two clean-ups that give space back.
 *
 * The caches go first because they are made again on demand; the originals, the searchable text, the undo history and the voice notes
 * are the person's and are not offered here. Each clean-up asks first, and says what comes back and what does not.
 */
@Composable
fun StorageScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<StorageViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    StorageContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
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
) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<PendingClean?>(null) }

    OsScreen(
        title = stringResource(R.string.os_feature_settings_impl_storage_title),
        modifier = modifier,
        subtitle = stringResource(R.string.os_feature_settings_impl_storage_screen_subtitle),
        trailing = {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_settings_impl_back),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Column(contentModifier.padding(bottom = 24.dp)) {
            OsBanner(visible = state.failed) {
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_storage_failed),
                    modifier = Modifier.padding(16.dp),
                )
            }
            val usage = state.usage
            UsageRow(R.string.os_feature_settings_impl_storage_originals, usage.originalBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_renders, usage.cacheBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_text, usage.textBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_versions, usage.versionBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_audio, usage.audioBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_exports, usage.exportBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_other, usage.otherBytes, context)
            OsDivider()
            UsageRow(R.string.os_feature_settings_impl_storage_total, usage.totalBytes, context)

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
                    onClick = { pending = PendingClean.RENDERS },
                )
                Spacer(Modifier.height(8.dp))
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_settings_impl_storage_clear_exports),
                    enabled = !state.working && usage.exportBytes > 0L,
                    onClick = { pending = PendingClean.EXPORTS },
                )
                state.freed?.let { freed ->
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(
                            R.string.os_feature_settings_impl_storage_freed,
                            Formatter.formatShortFileSize(context, freed),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.success,
                    )
                }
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

    pending?.let { clean ->
        val (titleRes, messageRes, action) = when (clean) {
            PendingClean.RENDERS -> Triple(
                R.string.os_feature_settings_impl_storage_clear_renders_title,
                R.string.os_feature_settings_impl_storage_clear_renders_message,
                StorageAction.ClearRenders,
            )

            PendingClean.EXPORTS -> Triple(
                R.string.os_feature_settings_impl_storage_clear_exports_title,
                R.string.os_feature_settings_impl_storage_clear_exports_message,
                StorageAction.ClearExports,
            )
        }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(titleRes)) },
            text = { Text(stringResource(messageRes)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_settings_impl_storage_clear_confirm),
                    onClick = {
                        pending = null
                        onAction(action)
                    },
                )
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_settings_impl_cancel),
                    onClick = { pending = null },
                )
            },
        )
    }
}

@Composable
private fun UsageRow(labelRes: Int, bytes: Long, context: android.content.Context) {
    OsListRow(
        title = stringResource(labelRes),
        trailing = {
            Text(
                text = Formatter.formatShortFileSize(context, bytes),
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.inkMuted,
            )
        },
    )
}
