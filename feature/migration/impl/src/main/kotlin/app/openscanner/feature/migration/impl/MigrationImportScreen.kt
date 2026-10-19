// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.text.format.Formatter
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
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

/** The screen with its state given, so a screenshot can draw any phase from a plain value. */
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
                text = stringResource(R.string.os_feature_migration_impl_import_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.os_feature_migration_impl_import_subtitle),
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
                MigrationPhase.CHOOSE -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_choose_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_choose_hint),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_migration_impl_choose_folder),
                                onClick = { folderPicker.launch(null) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_migration_impl_choose_zip),
                                onClick = { zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                MigrationPhase.SCANNING -> {
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.os_feature_migration_impl_scanning),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                MigrationPhase.SUMMARY -> {
                    val job = state.job
                    if (job != null) {
                        FoundSummary(
                            job = job,
                            keepInNewFolder = state.keepInNewFolder,
                            folderName = ResourceMigrationLabels(context).folderName(ScanApp.valueOf(job.plan.app)),
                            onKeep = { onAction(MigrationImportAction.KeepInNewFolder(it)) },
                            onStart = { onAction(MigrationImportAction.Start) },
                        )
                    }
                }

                MigrationPhase.RUNNING -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_running_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_running),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.os_feature_migration_impl_progress, state.done, state.total),
                                color = OsTheme.colors.ink,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }

                MigrationPhase.DONE -> {
                    state.outcome?.let { outcome ->
                        MigrationDone(
                            outcome = outcome,
                            onAgain = { onAction(MigrationImportAction.Reset) },
                            onDone = onBack,
                        )
                    }
                }

                MigrationPhase.FAILED -> {
                    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_failed_title)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = problemText(state.problem),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_migration_impl_try_again),
                                onClick = { onAction(MigrationImportAction.Reset) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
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
    onStart: () -> Unit,
) {
    val context = LocalContext.current
    val summary = job.plan.summary()
    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_summary_title)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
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
            Spacer(Modifier.height(8.dp))
            if (summary.pdfDocuments > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_migration_impl_summary_pdfs,
                        summary.pdfDocuments,
                        summary.pdfDocuments,
                    ),
                    color = OsTheme.colors.inkFaint,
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
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_migration_impl_summary_pictures,
                        summary.pictures,
                        summary.pictures,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = stringResource(
                    R.string.os_feature_migration_impl_summary_size,
                    Formatter.formatShortFileSize(context, summary.bytes),
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (summary.skipped > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_migration_impl_summary_skipped,
                        summary.skipped,
                        summary.skipped,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_destination_title)) {
        OsSwitchRow(
            title = stringResource(R.string.os_feature_migration_impl_keep_title),
            subtitle = stringResource(R.string.os_feature_migration_impl_keep_subtitle, folderName),
            checked = keepInNewFolder,
            onCheckedChange = onKeep,
        )
    }
    Spacer(Modifier.height(16.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_migration_impl_start),
        onClick = onStart,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun MigrationDone(
    outcome: MigrationOutcome,
    onAgain: () -> Unit,
    onDone: () -> Unit,
) {
    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_migration_impl_done_title)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = pluralStringResource(
                    R.plurals.os_feature_migration_impl_done_documents,
                    outcome.documents,
                    outcome.documents,
                    outcome.importedFiles,
                ),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyLarge,
            )
            outcome.folderName?.let { folder ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.os_feature_migration_impl_done_folder, folder),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (outcome.skipped > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_migration_impl_done_skipped,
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
    Spacer(Modifier.height(16.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_migration_impl_done),
        onClick = onDone,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_migration_impl_import_more),
        onClick = onAgain,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(24.dp))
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
        null -> R.string.os_feature_migration_impl_problem_generic
    },
)
