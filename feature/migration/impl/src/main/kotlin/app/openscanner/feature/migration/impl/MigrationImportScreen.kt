// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osViewModel

/** The migration import screen, wired to its ViewModel (FR-LIB-018). The system pickers hand their results to the ViewModel. */
@Composable
fun MigrationImportScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<MigrationImportViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    MigrationImportContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/**
 * The screen with its state given, so a screenshot can draw any phase from a plain value. A list frame (R.14b): the import's counts are
 * the job's ("12 of 40 files"), and the one action at the foot is the next step of each phase.
 */
@Composable
fun MigrationImportContent(
    state: MigrationImportUiState,
    onAction: (MigrationImportAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onAction(MigrationImportAction.PickedFolder(uri))
    }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(MigrationImportAction.PickedZip(uri))
    }
    val outcome = state.outcome
    val job: WorkbenchJob = when (state.phase) {
        MigrationPhase.CHOOSE, MigrationPhase.SCANNING, MigrationPhase.SUMMARY -> WorkbenchJob.Ready

        MigrationPhase.RUNNING -> WorkbenchJob.Working(
            title = stringResource(R.string.os_feature_migration_impl_running_title),
            fraction = if (state.total > 0) (state.done.toFloat() / state.total).coerceIn(0f, 1f) else 0f,
            count = if (state.total > 0) {
                pluralStringResource(R.plurals.os_feature_migration_impl_progress, state.total, state.done, state.total)
            } else {
                null
            },
        )

        MigrationPhase.DONE -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_migration_impl_done_title),
            whereItWent = pluralStringResource(
                R.plurals.os_feature_migration_impl_done_documents,
                outcome?.documents ?: 0,
                outcome?.documents ?: 0,
                outcome?.importedFiles ?: 0,
            ),
        )

        MigrationPhase.FAILED -> WorkbenchJob.Failed(
            reason = problemText(state.problem),
            onTryAgain = { onAction(MigrationImportAction.Reset) },
        )

        // The stop has its own words and buttons below, so the card stays out of the way.
        MigrationPhase.STOPPED -> WorkbenchJob.Ready
    }
    val primaryLabel = when (state.phase) {
        MigrationPhase.CHOOSE -> {
            stringResource(R.string.os_feature_migration_impl_choose_folder)
        }

        // A source whose every file was imported before has nothing to start; the summary offers to import them again.
        MigrationPhase.SUMMARY -> {
            if (state.job?.plan?.items.isNullOrEmpty()) null else stringResource(R.string.os_feature_migration_impl_start)
        }

        MigrationPhase.DONE -> {
            stringResource(R.string.os_feature_migration_impl_done)
        }

        MigrationPhase.STOPPED -> {
            stringResource(R.string.os_feature_migration_impl_resume)
        }

        else -> {
            null
        }
    }
    val onPrimary: (() -> Unit)? = when (state.phase) {
        MigrationPhase.CHOOSE -> {
            { folderPicker.launch(null) }
        }

        MigrationPhase.SUMMARY -> {
            if (state.job?.plan?.items.isNullOrEmpty()) {
                null
            } else {
                { onAction(MigrationImportAction.Start) }
            }
        }

        MigrationPhase.STOPPED -> {
            { onAction(MigrationImportAction.Resume) }
        }

        MigrationPhase.DONE -> {
            onBack
        }

        else -> {
            null
        }
    }

    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_migration_impl_import_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_migration_impl_import_subtitle),
        job = job,
        primaryLabel = primaryLabel,
        onPrimary = onPrimary,
    ) { listModifier ->
        Column(
            listModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
        ) {
            when (state.phase) {
                MigrationPhase.CHOOSE -> {
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_choose_hint),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_migration_impl_choose_zip),
                        // Some providers label a downloaded .zip as a generic binary, so that type is offered too. The file is
                        // read as a ZIP, and a file that is not one is reported as having nothing to import.
                        onClick = {
                            zipPicker.launch(
                                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                MigrationPhase.SCANNING -> {
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_scanning),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                MigrationPhase.SUMMARY -> {
                    state.job?.let { scanJob ->
                        FoundSummary(
                            job = scanJob,
                            keepInNewFolder = state.keepInNewFolder,
                            folderName = ResourceMigrationLabels(context).folderName(ScanApp.valueOf(scanJob.plan.app)),
                            onKeep = { onAction(MigrationImportAction.KeepInNewFolder(it)) },
                            onIncludeImported = { onAction(MigrationImportAction.IncludeImported) },
                        )
                    }
                }

                MigrationPhase.RUNNING -> {
                    Text(
                        text = stringResource(R.string.os_feature_migration_impl_running),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // Stop keeps what is imported; the batch in progress finishes first, so the stop waits for it (A11a-011).
                    if (state.stopping) {
                        Text(
                            text = stringResource(R.string.os_feature_migration_impl_stopping),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_migration_impl_stop),
                            onClick = { onAction(MigrationImportAction.Stop) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                MigrationPhase.DONE -> {
                    outcome?.let {
                        MigrationDone(outcome = it)
                        OsTextButton(
                            text = stringResource(R.string.os_feature_migration_impl_import_more),
                            onClick = { onAction(MigrationImportAction.Reset) },
                        )
                    }
                }

                // The failure card above carries the one "Try again"; a second one here would do the same thing twice.
                MigrationPhase.FAILED -> {
                    Unit
                }

                // Says why it stopped, in plain words, and offers Discard beside the primary Resume button.
                MigrationPhase.STOPPED -> {
                    Text(
                        text = stringResource(
                            when (state.stop) {
                                MigrationStoppedException.Reason.ACCESS_LOST -> R.string.os_feature_migration_impl_stopped_access
                                MigrationStoppedException.Reason.NO_SPACE -> R.string.os_feature_migration_impl_stopped_space
                                MigrationStoppedException.Reason.STOPPED_BY_PERSON -> R.string.os_feature_migration_impl_stopped_by_you
                                null -> R.string.os_feature_migration_impl_stopped_generic
                            },
                        ),
                        color = OsTheme.colors.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OsTextButton(
                        text = stringResource(R.string.os_feature_migration_impl_discard),
                        onClick = { onAction(MigrationImportAction.Discard) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FoundSummary(
    job: ScanJob,
    keepInNewFolder: Boolean,
    folderName: String,
    onKeep: (Boolean) -> Unit,
    onIncludeImported: () -> Unit,
) {
    val context = LocalContext.current
    val summary = job.plan.summary(job.alreadyImported)
    // Files an earlier import brought in are left out and said so first, with the way to bring them in again (R12b-013).
    if (summary.alreadyImported > 0) {
        Text(
            text = if (job.plan.items.isEmpty()) {
                pluralStringResource(
                    R.plurals.os_feature_migration_impl_summary_all_imported,
                    summary.alreadyImported,
                    summary.alreadyImported,
                )
            } else {
                pluralStringResource(R.plurals.os_feature_migration_impl_summary_already, summary.alreadyImported, summary.alreadyImported)
            },
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_migration_impl_include_imported),
            onClick = onIncludeImported,
        )
        if (job.plan.items.isEmpty()) return
    }
    Text(
        text = if (summary.app == ScanApp.UNKNOWN && summary.apps.size > 1) {
            stringResource(R.string.os_feature_migration_impl_summary_apps, summary.apps.joinToString(", ") { it.label })
        } else if (summary.app == ScanApp.UNKNOWN) {
            stringResource(R.string.os_feature_migration_impl_summary_app_unknown)
        } else {
            stringResource(R.string.os_feature_migration_impl_summary_app, summary.app.label)
        },
        color = OsTheme.colors.ink,
        style = MaterialTheme.typography.bodyLarge,
    )
    Column(verticalArrangement = Arrangement.spacedBy(OsSpacing.xxs)) {
        if (summary.pdfDocuments > 0) {
            Text(
                text = pluralStringResource(R.plurals.os_feature_migration_impl_summary_pdfs, summary.pdfDocuments, summary.pdfDocuments),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (summary.scannedDocuments > 0) {
            Text(
                text = pluralStringResource(
                    R.plurals.os_feature_migration_impl_summary_scans,
                    summary.scannedDocuments,
                    summary.scannedDocuments,
                ),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = pluralStringResource(R.plurals.os_feature_migration_impl_summary_pictures, summary.pictures, summary.pictures),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            text = stringResource(
                R.string.os_feature_migration_impl_summary_size,
                Formatter.formatShortFileSize(context, summary.bytes),
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (summary.skipped > 0) {
            Text(
                text = pluralStringResource(R.plurals.os_feature_migration_impl_summary_skipped, summary.skipped, summary.skipped),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    OsSwitchRow(
        title = stringResource(R.string.os_feature_migration_impl_keep_title),
        subtitle = stringResource(R.string.os_feature_migration_impl_keep_subtitle, folderName),
        checked = keepInNewFolder,
        onCheckedChange = onKeep,
    )
}

@Composable
private fun MigrationDone(outcome: MigrationOutcome) {
    outcome.folderName?.let { folder ->
        Text(
            text = stringResource(R.string.os_feature_migration_impl_done_folder, folder),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (outcome.skipped > 0) {
        Text(
            text = pluralStringResource(R.plurals.os_feature_migration_impl_done_skipped, outcome.skipped, outcome.skipped),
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

@Composable
private fun problemText(problem: ScanProblem?): String = stringResource(
    when (problem) {
        ScanProblem.UNREADABLE -> R.string.os_feature_migration_impl_problem_unreadable
        ScanProblem.NOTHING_FOUND -> R.string.os_feature_migration_impl_problem_nothing
        ScanProblem.TOO_MANY_FILES -> R.string.os_feature_migration_impl_problem_too_many
        ScanProblem.ZIP_TOO_MANY_ENTRIES -> R.string.os_feature_migration_impl_problem_zip_entries
        ScanProblem.ZIP_TOO_LARGE -> R.string.os_feature_migration_impl_problem_zip_large
        ScanProblem.ZIP_ENTRY_TOO_LARGE -> R.string.os_feature_migration_impl_problem_zip_entry_large
        ScanProblem.ZIP_RATIO_TOO_HIGH -> R.string.os_feature_migration_impl_problem_zip_ratio
        ScanProblem.NO_SPACE -> R.string.os_feature_migration_impl_problem_no_space
        null -> R.string.os_feature_migration_impl_problem_generic
    },
)
