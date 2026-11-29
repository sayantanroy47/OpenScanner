// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.WorkbenchJob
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

/**
 * The screen with its state given, so a screenshot can draw any phase from a plain value. A list frame (R.14b): the export's words
 * and counts are the job's ("120 of 500 files"), and the one action at the foot names the next step.
 */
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
    val job: WorkbenchJob = when (state.phase) {
        LibraryExportPhase.CHOOSE, LibraryExportPhase.SUMMARY, LibraryExportPhase.STOPPED -> WorkbenchJob.Ready

        LibraryExportPhase.RUNNING -> WorkbenchJob.Working(
            title = stringResource(R.string.os_feature_migration_impl_running_title),
            fraction = if (state.total > 0) (state.done.toFloat() / state.total).coerceIn(0f, 1f) else 0f,
            count = if (state.total > 0) {
                pluralStringResource(R.plurals.os_feature_migration_impl_export_progress, state.total, state.done, state.total)
            } else {
                null
            },
        )

        LibraryExportPhase.DONE -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_migration_impl_done_title),
            whereItWent = pluralStringResource(
                R.plurals.os_feature_migration_impl_export_done,
                state.outcome?.documents ?: state.documents,
                state.outcome?.documents ?: state.documents,
            ),
        )

        LibraryExportPhase.FAILED -> WorkbenchJob.Failed(
            reason = stringResource(R.string.os_feature_migration_impl_export_failed),
            onTryAgain = { onAction(LibraryExportAction.Reset) },
        )
    }
    val primaryLabel = when (state.phase) {
        LibraryExportPhase.CHOOSE -> stringResource(R.string.os_feature_migration_impl_export_choose_folder)
        LibraryExportPhase.SUMMARY -> stringResource(R.string.os_feature_migration_impl_export_start)
        LibraryExportPhase.DONE, LibraryExportPhase.STOPPED -> stringResource(R.string.os_feature_migration_impl_done)
        LibraryExportPhase.RUNNING, LibraryExportPhase.FAILED -> null
    }
    val onPrimary: (() -> Unit)? = when (state.phase) {
        LibraryExportPhase.CHOOSE -> {
            { folderPicker.launch(null) }
        }

        LibraryExportPhase.SUMMARY -> {
            { onAction(LibraryExportAction.Start) }
        }

        LibraryExportPhase.DONE, LibraryExportPhase.STOPPED -> {
            onBack
        }

        LibraryExportPhase.RUNNING, LibraryExportPhase.FAILED -> {
            null
        }
    }

    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_migration_impl_export_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_migration_impl_export_subtitle),
        job = job,
        primaryLabel = primaryLabel,
        onPrimary = onPrimary,
    ) { listModifier ->
        Column(
            listModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(OsSpacing.sm),
        ) {
            when (state.phase) {
                LibraryExportPhase.CHOOSE -> {
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_export_choose_hint),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                LibraryExportPhase.SUMMARY -> {
                    Text(
                        text = pluralStringResource(R.plurals.os_feature_migration_impl_export_summary, state.documents, state.documents),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_export_what),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OsTextButton(
                        text = stringResource(R.string.os_feature_migration_impl_export_choose_other),
                        onClick = { onAction(LibraryExportAction.Reset) },
                    )
                }

                LibraryExportPhase.RUNNING -> {
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_export_running),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // Stop ends the copy and takes away what it wrote, so the folder is not left with half a library (R12b-014).
                    if (state.stopping) {
                        Text(
                            text = stringResource(R.string.os_feature_migration_impl_export_stopping),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_migration_impl_export_stop),
                            onClick = { onAction(LibraryExportAction.Stop) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                LibraryExportPhase.STOPPED -> {
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_export_stopped),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OsTextButton(
                        text = stringResource(R.string.os_feature_migration_impl_export_choose_other),
                        onClick = { onAction(LibraryExportAction.Reset) },
                    )
                }

                LibraryExportPhase.DONE -> {
                    state.outcome?.let { outcome ->
                        if (outcome.skipped > 0) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.os_feature_migration_impl_export_skipped,
                                    outcome.skipped,
                                    outcome.skipped,
                                ),
                                color = OsTheme.colors.inkMuted,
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

                LibraryExportPhase.FAILED -> {
                    Spacer(Modifier.height(OsSpacing.xxs))
                }
            }
        }
    }
}
