// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel

/** The library export screen, wired to its ViewModel (FR-LIB-019). */
@Composable
fun LibraryExportScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<LibraryExportViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LibraryExportContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given, so a screenshot can draw any phase from a plain value. */
@Composable
fun LibraryExportContent(
    state: LibraryExportUiState,
    onAction: (LibraryExportAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onAction(LibraryExportAction.PickedFolder(uri))
    }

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
                contentDescription = stringResource(R.string.os_feature_migration_impl_cd_back),
                onClick = onBack,
            )
            Text(
                text = stringResource(R.string.os_feature_migration_impl_export_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.os_feature_migration_impl_export_subtitle),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
        ) {
            when (state.phase) {
                LibraryExportPhase.CHOOSE -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_export_choose_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_export_choose_hint),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_migration_impl_export_choose_folder),
                                onClick = { folderPicker.launch(null) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                LibraryExportPhase.SUMMARY -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_export_summary_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.os_feature_migration_impl_export_summary,
                                    state.documents,
                                    state.documents,
                                ),
                                color = OsTheme.colors.ink,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_export_what),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_migration_impl_export_start),
                        onClick = { onAction(LibraryExportAction.Start) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_migration_impl_export_choose_other),
                        onClick = { onAction(LibraryExportAction.Reset) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                LibraryExportPhase.RUNNING -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_running_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = if (state.total > 0) {
                                    stringResource(R.string.os_feature_migration_impl_export_progress, state.done, state.total)
                                } else {
                                    stringResource(R.string.os_feature_migration_impl_export_starting)
                                },
                                color = OsTheme.colors.ink,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_export_running),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                LibraryExportPhase.DONE -> {
                    state.outcome?.let { outcome ->
                        OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_done_title)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.os_feature_migration_impl_export_done,
                                        outcome.documents,
                                        outcome.documents,
                                    ),
                                    color = OsTheme.colors.ink,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                if (outcome.skipped > 0) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = pluralStringResource(
                                            R.plurals.os_feature_migration_impl_export_skipped,
                                            outcome.skipped,
                                            outcome.skipped,
                                        ),
                                        color = OsTheme.colors.inkFaint,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    outcome.names.forEach { name ->
                                        Text(
                                            text = name,
                                            color = OsTheme.colors.inkFaint,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_migration_impl_done),
                        onClick = onBack,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                LibraryExportPhase.FAILED -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_failed_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_export_failed),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_migration_impl_try_again),
                                onClick = { onAction(LibraryExportAction.Reset) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}
