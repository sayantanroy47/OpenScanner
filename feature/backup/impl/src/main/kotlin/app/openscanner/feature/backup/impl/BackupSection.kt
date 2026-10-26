// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings → Backup (FR-SND-013), as a room row: the last backup in plain words, and the one row that opens the Backup screen.
 *
 * Back up now, Restore, the schedule, the folder and the passphrase are all on the Backup screen ([onOpenBackup] opens it), which
 * is where a person goes to act. This section states the state; it does not act.
 */
class BackupSection(
    /** Opens the Backup screen: back up now and restore at the top, then the schedule, the folder and the passphrase. */
    private val onOpenBackup: () -> Unit = {},
) : SettingsSection {
    override val id: String = "backup"

    /** After Destinations (180) and before Privacy (210): a backup is the library sent somewhere, kept private by its passphrase. */
    override val order: Int = 190

    override val searchKeywords: List<String> = listOf(
        "backup", "back up", "restore", "new phone", "encrypted", "passphrase", "schedule", "export library", "transfer",
    )

    /** The Sending and backup room (R.13): the encrypted backup, its schedule, its folder and its passphrase. */
    override val group: SettingsGroup = SettingsGroup.SENDING

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_backup_impl_section_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_backup_impl_section_subtitle)

    /**
     * The status row, then the rows the Backup screen holds. Those rows are not on this page, so a search result for one of them
     * opens the section and lights its block.
     */
    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "backup.status",
            title = stringResource(R.string.os_feature_backup_impl_last_title),
            kind = SettingKind.LINK,
            keywords = listOf("backup", "last backup", "status", "when", "result"),
        ),
        SettingEntry(
            id = "backup.back_up_now",
            title = stringResource(R.string.os_feature_backup_impl_back_up_now),
            kind = SettingKind.LINK,
            keywords = listOf("backup", "back up", "save", "copy", "encrypted"),
        ),
        SettingEntry(
            id = "backup.restore",
            title = stringResource(R.string.os_feature_backup_impl_restore),
            kind = SettingKind.LINK,
            keywords = listOf("restore", "new phone", "backup file", "recover", "password", "passphrase"),
        ),
        SettingEntry(
            id = "backup.schedule",
            title = stringResource(R.string.os_feature_backup_impl_schedule_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("schedule", "daily", "weekly", "automatic", "every"),
        ),
        SettingEntry(
            id = "backup.target",
            title = stringResource(R.string.os_feature_backup_impl_target_label),
            kind = SettingKind.CHOICE,
            keywords = listOf("folder", "where", "wi-fi", "destination", "location"),
        ),
        SettingEntry(
            id = "backup.passphrase",
            title = stringResource(R.string.os_feature_backup_impl_passphrase_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("password", "passphrase", "encrypt", "secret", "lock"),
        ),
    )

    /** The last backup in plain words, or the schedule when no backup has run yet, from the same store the screen writes. */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<BackupSettingsViewModel>(key = "backup-settings")
        val state by viewModel.state.collectAsStateWithLifecycle()
        return if (state.settings.lastAt != null) {
            backupLastLine(state.settings)
        } else {
            val schedule = state.settings.scheduleValue
            val hasTarget = state.settings.folderUri != null || state.settings.destinationId != null
            if (schedule == BackupSchedule.OFF) {
                stringResource(R.string.os_feature_backup_impl_summary_no_schedule)
            } else if (!hasTarget) {
                stringResource(R.string.os_feature_backup_impl_reason_no_target)
            } else {
                stringResource(R.string.os_feature_backup_impl_summary_scheduled, stringResource(scheduleLabel(schedule)))
            }
        }
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<BackupSettingsViewModel>(key = "backup-settings")
        val state by viewModel.state.collectAsStateWithLifecycle()
        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = title(), art = PaperCutArt.LIBRARY) {
                OsListRow(
                    title = stringResource(R.string.os_feature_backup_impl_last_title),
                    subtitle = backupLastLine(state.settings),
                    trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = onOpenBackup,
                    modifier = Modifier.settingsRowHighlight("backup.status", highlightEntryId),
                )
            }
        }
    }
}

/** The last backup, said in words: when it ran and how big it was, or why it failed, or that none has run yet. */
@Composable
internal fun backupLastLine(settings: BackupSettings): String {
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
        stringResource(
            R.string.os_feature_backup_impl_last_failed,
            whenText,
            stringResource(BackupWords.reason(settings.lastReason)),
        )
    }
}

/** A schedule's name, as its chip and the summary say it. */
internal fun scheduleLabel(schedule: BackupSchedule): Int = when (schedule) {
    BackupSchedule.OFF -> R.string.os_feature_backup_impl_schedule_off
    BackupSchedule.DAILY -> R.string.os_feature_backup_impl_schedule_daily
    BackupSchedule.WEEKLY -> R.string.os_feature_backup_impl_schedule_weekly
}
