// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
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
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel

/**
 * Settings → Backup (FR-SND-013): back up now, restore, and the scheduled backup's schedule, target, passphrase and last result.
 *
 * [onBackUp] and [onRestore] are callbacks, as the other sections take theirs: the shell decides where the rows go (the backup
 * screen, in its two modes). The schedule saves as it is changed; turning it on asks for the passphrase first.
 */
class BackupSection(
    private val onBackUp: () -> Unit = {},
    private val onRestore: () -> Unit = {},
) : SettingsSection {
    override val id: String = "backup"

    /** After Destinations (180) and before Privacy (210): a backup is the library sent somewhere, kept private by its passphrase. */
    override val order: Int = 190

    override val searchKeywords: List<String> = listOf(
        "backup", "back up", "restore", "new phone", "encrypted", "passphrase", "schedule", "export library", "transfer",
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_backup_impl_section_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_backup_impl_section_subtitle)

    @Composable
    override fun Content(modifier: Modifier) {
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

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = title(), art = PaperCutArt.LIBRARY) {
                state.lastRestore?.let { (outcome, at) -> RestoreNotice(outcome, at) }
                OsListRow(
                    title = stringResource(R.string.os_feature_backup_impl_back_up_now),
                    subtitle = stringResource(R.string.os_feature_backup_impl_back_up_now_subtitle),
                    trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = onBackUp,
                )
                OsDivider()
                OsListRow(
                    title = stringResource(R.string.os_feature_backup_impl_restore),
                    subtitle = stringResource(R.string.os_feature_backup_impl_restore_subtitle),
                    trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = onRestore,
                )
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
                            if (state.passphraseSet) R.string.os_feature_backup_impl_passphrase_set else R.string.os_feature_backup_impl_passphrase_not_set,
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
                    subtitle = lastLine(settings),
                )
            }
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
    private fun lastLine(settings: BackupSettings): String {
        val context = LocalContext.current
        val at = settings.lastAt ?: return stringResource(R.string.os_feature_backup_impl_last_never)
        val whenText = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
        return if (settings.lastOk == true) {
            stringResource(
                R.string.os_feature_backup_impl_last_ok,
                whenText,
                Formatter.formatShortFileSize(context, settings.lastBytes ?: 0L),
            )
        } else {
            stringResource(R.string.os_feature_backup_impl_last_failed, whenText, stringResource(BackupWords.reason(settings.lastReason)))
        }
    }

    @Composable
    private fun RestoreNotice(outcome: RestoreOutcome, at: Long) {
        val text = when (outcome) {
            RestoreOutcome.APPLIED -> stringResource(
                R.string.os_feature_backup_impl_restored_notice,
                DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE),
            )

            RestoreOutcome.ROLLED_BACK -> stringResource(R.string.os_feature_backup_impl_rolled_back_notice)
            RestoreOutcome.FAILED -> stringResource(R.string.os_feature_backup_impl_restore_failed_notice)
            RestoreOutcome.NONE -> return
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (outcome == RestoreOutcome.APPLIED) OsTheme.colors.ink else OsTheme.colors.error,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
    }

    private fun scheduleLabel(schedule: BackupSchedule): Int = when (schedule) {
        BackupSchedule.OFF -> R.string.os_feature_backup_impl_schedule_off
        BackupSchedule.DAILY -> R.string.os_feature_backup_impl_schedule_daily
        BackupSchedule.WEEKLY -> R.string.os_feature_backup_impl_schedule_weekly
    }
}
