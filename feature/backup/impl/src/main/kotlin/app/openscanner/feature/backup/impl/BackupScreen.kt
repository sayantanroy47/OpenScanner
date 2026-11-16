// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsProgressBar
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Back up now, Restore, and Settings → Backup's schedule (FR-SND-013): one screen, two modes and the schedule beside them.
 *
 * The screen opens in the mode its route names. At the top of the idle screen are the two actions, Back up now and Restore from a
 * backup, which switch between the modes. Backing up: a passphrase typed twice, then the system's save dialog for
 * `OpenScanner-YYYY-MM-DD.osbackup`, then progress and the result. Restoring: the system's file picker, the passphrase, then
 * decrypting and checking every file (with progress), then what the backup holds, a warning that it replaces this library, and
 * a confirmation that restarts the app into it.
 *
 * Under the backup form sit the scheduled backups: the schedule, where the scheduled copies go, the passphrase that encrypts them,
 * and the last result. They moved here from the Settings room's row (R.13b), so every backup control is on this one screen.
 */
@Composable
fun BackupScreen(
    restore: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var restoring by rememberSaveable(restore) { mutableStateOf(restore) }
    val viewModel = osViewModel<BackupViewModel>(key = if (restoring) "backup-restore" else "backup-now")
    val stage by viewModel.stage.collectAsStateWithLifecycle()
    val settingsViewModel = osViewModel<BackupSettingsViewModel>(key = "backup-settings")
    val settingsState by settingsViewModel.state.collectAsStateWithLifecycle()
    // The restore's own view model, whichever mode is shown: a restore staged before "Back up first" stays staged while the backup
    // is made, and the saved backup can take the person back to it (A11a-010).
    val restoreViewModel = osViewModel<BackupViewModel>(key = "backup-restore")
    val restoreStage by restoreViewModel.stage.collectAsStateWithLifecycle()
    LaunchedEffect(restoring) { if (restoring) viewModel.startRestore() }

    // The two actions and the restore notice show while nothing is running: at the start, and while a backup file is chosen.
    val idle = stage == BackupStage.Ready || stage is BackupStage.Choose

    OsScreen(
        title = stringResource(
            if (restoring) R.string.os_feature_backup_impl_restore_title else R.string.os_feature_backup_impl_backup_title,
        ),
        subtitle = stringResource(
            if (restoring) R.string.os_feature_backup_impl_restore_screen_subtitle else R.string.os_feature_backup_impl_backup_subtitle,
        ),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        Column(
            contentModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
        ) {
            if (idle) {
                settingsState.lastRestore?.let { (outcome, at) -> RestoreNotice(outcome, at) }
                ModeChoice(
                    restoring = restoring,
                    onBackUp = { restoring = false },
                    onRestore = { restoring = true },
                )
            }
            when (val current = stage) {
                // The restore screen's first frame, before startRestore has run, is already the restore form.
                BackupStage.Ready -> if (restoring) {
                    RestoreForm(chosen = false, onChoose = viewModel::chooseFile, onOpen = viewModel::open)
                } else {
                    BackUpForm(onSave = viewModel::backUp)
                }

                is BackupStage.Choose -> RestoreForm(
                    chosen = current.file != null,
                    onChoose = viewModel::chooseFile,
                    onOpen = viewModel::open,
                )

                is BackupStage.Working -> Working(current, onStop = viewModel::stopBackup)

                is BackupStage.Saved -> Saved(
                    current,
                    onDone = onBack,
                    onReturnToRestore = if (restoreStage is BackupStage.Preview) ({ restoring = true }) else null,
                )

                is BackupStage.Preview -> Preview(
                    manifest = current.manifest,
                    removedHere = current.removedHere,
                    onBackUpFirst = { restoring = false },
                    onConfirm = viewModel::confirmRestore,
                    onCancel = { viewModel.reset(restoring = true) },
                )

                BackupStage.Restarting -> Line(stringResource(R.string.os_feature_backup_impl_restore_restarting))

                is BackupStage.Failed -> Failed(current, onRetry = { viewModel.reset(current.restoring) })
            }
            if (stage == BackupStage.Ready && !restoring) {
                Spacer(Modifier.height(24.dp))
                ScheduleFrame()
            }
        }
    }
}

/**
 * Back up or restore, chosen at the top of the idle screen, with what the chosen one does. Two chips, not two buttons: as a
 * saffron "Back up now" above the passphrase it read as the action itself (critique 2026-10-26). The form below has the action.
 */
@Composable
private fun ModeChoice(restoring: Boolean, onBackUp: () -> Unit, onRestore: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OsChip(
            text = stringResource(R.string.os_feature_backup_impl_mode_back_up),
            selected = !restoring,
            onClick = onBackUp,
        )
        OsChip(
            text = stringResource(R.string.os_feature_backup_impl_mode_restore),
            selected = restoring,
            onClick = onRestore,
        )
    }
    Paragraph(
        stringResource(
            if (restoring) R.string.os_feature_backup_impl_restore_subtitle else R.string.os_feature_backup_impl_back_up_now_subtitle,
        ),
    )
    Spacer(Modifier.height(16.dp))
}

/**
 * Scheduled backups (FR-SND-013): the schedule, where the scheduled copies go, the passphrase that encrypts them and the last
 * result. The schedule saves as it is changed; turning it on asks for the passphrase first.
 */
@Composable
private fun ScheduleFrame() {
    val viewModel = osViewModel<BackupSettingsViewModel>(key = "backup-settings")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val settings = state.settings
    // The schedule that waits for a passphrase, when the person turned scheduling on without one.
    var askPassphraseFor by remember { mutableStateOf<BackupSchedule?>(null) }
    var changingPassphrase by remember { mutableStateOf(false) }
    // The chosen target is marked, and the mark is read out, so TalkBack says which one is chosen.
    val checkMark: @Composable () -> Unit = {
        Icon(
            OsIcons.Check,
            contentDescription = stringResource(R.string.os_feature_backup_impl_target_chosen),
            modifier = Modifier.size(18.dp),
        )
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            // The grant outlives the screen only if it is persisted; without it a scheduled backup cannot reach the folder.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    folder,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            viewModel.setFolder(folder.toString())
        }
    }

    OsSettingsSectionFrame(title = stringResource(R.string.os_feature_backup_impl_schedule_title)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            BackupSchedule.entries.forEach { schedule ->
                OsChip(
                    text = stringResource(scheduleLabel(schedule)),
                    selected = settings.scheduleValue == schedule,
                    onClick = {
                        if (schedule != BackupSchedule.OFF && !state.passphraseSet) {
                            askPassphraseFor = schedule
                        } else {
                            viewModel.setSchedule(schedule)
                        }
                    },
                )
            }
        }
        // A schedule with nowhere to go queues nothing, so the screen says what is missing rather than showing it working.
        if (settings.scheduleValue != BackupSchedule.OFF && settings.folderUri == null && settings.destinationId == null) {
            Text(
                text = stringResource(R.string.os_feature_backup_impl_reason_no_target),
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.ink,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        if (settings.scheduleValue != BackupSchedule.OFF) {
            Text(
                text = stringResource(R.string.os_feature_backup_impl_target_label),
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            OsListRow(
                title = stringResource(R.string.os_feature_backup_impl_target_folder),
                subtitle = stringResource(
                    if (settings.folderUri != null && settings.destinationId == null) {
                        R.string.os_feature_backup_impl_target_folder_chosen
                    } else {
                        R.string.os_feature_backup_impl_target_folder_none
                    },
                ),
                trailing = checkMark.takeIf { settings.folderUri != null && settings.destinationId == null },
                onClick = { folderPicker.launch(null) },
            )
            state.targets.forEach { target ->
                OsDivider()
                OsListRow(
                    title = target.label,
                    subtitle = stringResource(R.string.os_feature_backup_impl_target_destination),
                    trailing = checkMark.takeIf { settings.destinationId == target.id },
                    onClick = { viewModel.setDestination(target.id) },
                )
            }
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_backup_impl_passphrase_title),
                subtitle = stringResource(
                    if (state.passphraseSet) {
                        R.string.os_feature_backup_impl_passphrase_set
                    } else {
                        R.string.os_feature_backup_impl_passphrase_not_set
                    },
                ),
                trailing = {
                    Text(
                        text = stringResource(R.string.os_feature_backup_impl_passphrase_change),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.inkMuted,
                    )
                },
                onClick = { changingPassphrase = true },
            )
        }
        OsDivider()
        OsListRow(
            title = stringResource(R.string.os_feature_backup_impl_last_title),
            subtitle = backupLastLine(settings),
        )
    }

    askPassphraseFor?.let { schedule ->
        PassphraseDialog(
            onSave = { passphrase ->
                viewModel.setPassphrase(passphrase, then = schedule)
                askPassphraseFor = null
            },
            onDismiss = { askPassphraseFor = null },
        )
    }
    if (changingPassphrase) {
        PassphraseDialog(
            onSave = { passphrase ->
                viewModel.setPassphrase(passphrase)
                changingPassphrase = false
            },
            onDismiss = { changingPassphrase = false },
        )
    }
}

@Composable
private fun RestoreNotice(outcome: RestoreOutcome, at: Long) {
    val text = when (outcome) {
        RestoreOutcome.APPLIED -> stringResource(
            R.string.os_feature_backup_impl_restored_notice,
            OsDates.date(OsDates.at(at).toLocalDate()),
        )

        RestoreOutcome.ROLLED_BACK -> stringResource(R.string.os_feature_backup_impl_rolled_back_notice)

        RestoreOutcome.FAILED -> stringResource(R.string.os_feature_backup_impl_restore_failed_notice)

        RestoreOutcome.NONE -> return
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (outcome == RestoreOutcome.APPLIED) OsTheme.colors.ink else OsTheme.colors.error,
        // The notice sits inside the screen's own gutter, so it does not touch the edge (R.13 defect).
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun BackUpForm(onSave: (android.net.Uri, String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf<String?>(null) }
    // Set when the save dialog comes back after the passphrase was lost: the app was sent away while the dialog was open, and the form
    // started again empty. Saved, so the message is still there after a recreation.
    var lost by rememberSaveable { mutableStateOf(false) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SafBackupFolder.MIME)) { uri ->
        val chosen = passphrase
        when {
            uri == null -> {
                Unit
            }

            chosen != null -> {
                onSave(uri, chosen)
            }

            else -> {
                // Nothing would be written, so the empty file the dialog made is removed, not left in the folder.
                lost = true
                scope.launch(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }
            }
        }
    }
    Paragraph(stringResource(R.string.os_feature_backup_impl_backup_intro))
    Spacer(Modifier.height(16.dp))
    NewPassphrase(onValid = { passphrase = it })
    Spacer(Modifier.height(8.dp))
    Paragraph(stringResource(R.string.os_feature_backup_impl_backup_keep_passphrase))
    if (lost) {
        Paragraph(stringResource(R.string.os_feature_backup_impl_passphrase_lost))
    }
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_backup_choose),
        enabled = passphrase != null,
        onClick = {
            lost = false
            saver.launch(BackupRetention.fileName(System.currentTimeMillis()))
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RestoreForm(
    chosen: Boolean,
    onChoose: (android.net.Uri) -> Unit,
    onOpen: (String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    // Any type: a provider may not know `.osbackup`, and reports it as a plain binary or as nothing at all.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onChoose(uri) }
    Paragraph(stringResource(R.string.os_feature_backup_impl_restore_intro))
    Spacer(Modifier.height(16.dp))
    OsSecondaryButton(
        text = stringResource(
            if (chosen) R.string.os_feature_backup_impl_restore_chosen else R.string.os_feature_backup_impl_restore_choose,
        ),
        onClick = { picker.launch(arrayOf("*/*")) },
        modifier = Modifier.fillMaxWidth(),
    )
    if (chosen) {
        Spacer(Modifier.height(16.dp))
        PassphraseField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = stringResource(R.string.os_feature_backup_impl_passphrase_field),
        )
        Spacer(Modifier.height(20.dp))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_backup_impl_restore_open),
            enabled = passphrase.isNotEmpty(),
            onClick = { onOpen(passphrase) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Working(stage: BackupStage.Working, onStop: () -> Unit) {
    val percent = stage.percent
    val text = if (percent == null) {
        stringResource(
            if (stage.restoring) {
                R.string.os_feature_backup_impl_restore_working_start
            } else {
                R.string.os_feature_backup_impl_backup_working_start
            },
        )
    } else {
        stringResource(
            if (stage.restoring) R.string.os_feature_backup_impl_restore_working else R.string.os_feature_backup_impl_backup_working,
            percent,
        )
    }
    // Announced once, when it starts: a live region on every percent step would have TalkBack read out each one.
    Line(text, live = percent == null)
    Spacer(Modifier.height(12.dp))
    if (percent == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    } else {
        OsProgressBar(fraction = percent / 100f)
    }
    // A long backup or restore can be stopped here. A backup's half-written file is deleted, so nothing that does not open is left in
    // the folder; a restore's staged copy is deleted, and the library is not touched.
    Spacer(Modifier.height(20.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_backup_impl_stop),
        onClick = onStop,
        modifier = Modifier.fillMaxWidth(),
    )
    Paragraph(
        stringResource(
            if (stage.restoring) R.string.os_feature_backup_impl_stop_restore_hint else R.string.os_feature_backup_impl_stop_hint,
        ),
    )
}

@Composable
private fun Saved(stage: BackupStage.Saved, onDone: () -> Unit, onReturnToRestore: (() -> Unit)?) {
    val context = LocalContext.current
    Line(stringResource(R.string.os_feature_backup_impl_backup_done))
    Paragraph(
        stringResource(
            R.string.os_feature_backup_impl_backup_done_detail,
            documentsText(stage.documents),
            Formatter.formatShortFileSize(context, stage.bytes),
        ),
    )
    Spacer(Modifier.height(20.dp))
    if (onReturnToRestore != null) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_backup_impl_return_to_restore),
            onClick = onReturnToRestore,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
    }
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_done),
        onClick = onDone,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Preview(
    manifest: BackupManifest,
    removedHere: Long?,
    onBackUpFirst: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    Line(stringResource(R.string.os_feature_backup_impl_preview_title))
    Paragraph(
        stringResource(
            R.string.os_feature_backup_impl_preview_counts,
            documentsText(manifest.documents),
            pluralStringResource(R.plurals.os_feature_backup_impl_pages, manifest.pages.toQuantity(), manifest.pages),
        ),
    )
    val madeAt = OsDates.at(manifest.createdAt)
    Paragraph(
        stringResource(
            R.string.os_feature_backup_impl_preview_made,
            "${OsDates.date(madeAt.toLocalDate())}, ${OsDates.clock(madeAt)}",
            manifest.appVersionName,
        ),
    )
    Spacer(Modifier.height(16.dp))
    Text(
        text = stringResource(R.string.os_feature_backup_impl_preview_warning),
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.error,
    )
    Spacer(Modifier.height(8.dp))
    // What comes back depends on the backup's format and on what the phone that made it could open (R12b-010).
    Paragraph(
        stringResource(
            when {
                manifest.format < 2 -> R.string.os_feature_backup_impl_preview_secrets
                BackupArchive.PART_SIGNATURES in manifest.parts -> R.string.os_feature_backup_impl_preview_secrets_v2
                else -> R.string.os_feature_backup_impl_preview_secrets_v2_partial
            },
        ),
    )
    if (removedHere != null && removedHere > 0) {
        // The documents made since the backup, which the restore would lose: counted by id, not guessed from dates (A11a-010).
        Spacer(Modifier.height(8.dp))
        Text(
            text = pluralStringResource(R.plurals.os_feature_backup_impl_preview_removed, removedHere.toQuantity(), removedHere),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.error,
        )
    }
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_preview_confirm),
        onClick = { confirming = true },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_backup_impl_preview_back_up_first),
        onClick = onBackUpFirst,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_backup_impl_cancel),
        onClick = onCancel,
        modifier = Modifier.fillMaxWidth(),
    )

    if (confirming) {
        // Names what is replaced, and with what (Y1, "Restore a backup"): the one replacement with no Trash behind it.
        val made = OsDates.date(OsDates.at(manifest.createdAt).toLocalDate())
        ConfirmSheet(
            title = stringResource(R.string.os_feature_backup_impl_confirm_title, made),
            consequence = stringResource(R.string.os_feature_backup_impl_confirm_text, documentsText(manifest.documents)),
            confirmLabel = stringResource(R.string.os_feature_backup_impl_preview_confirm),
            keepLabel = stringResource(R.string.os_feature_backup_impl_confirm_keep),
            onConfirm = {
                confirming = false
                onConfirm()
            },
            onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun Failed(stage: BackupStage.Failed, onRetry: () -> Unit) {
    Line(
        stringResource(
            if (stage.restoring) R.string.os_feature_backup_impl_restore_failed else R.string.os_feature_backup_impl_backup_failed,
        ),
    )
    Text(
        text = stringResource(BackupWords.error(stage.error)),
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.error,
        modifier = Modifier.padding(top = 4.dp),
    )
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_try_again),
        onClick = onRetry,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun documentsText(documents: Long): String =
    pluralStringResource(R.plurals.os_feature_backup_impl_documents, documents.toQuantity(), documents)

/** A plural's quantity: the count itself, capped, because a quantity is an `Int`. */
private fun Long.toQuantity(): Int = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

@Composable
private fun Line(text: String, live: Boolean = true) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = OsTheme.colors.ink,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).then(
            if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        ),
    )
}

@Composable
private fun Paragraph(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.inkMuted,
        modifier = Modifier.padding(top = 4.dp),
    )
}
