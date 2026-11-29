// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.datastore.versions.VersionSettings
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings -> Version history (FR-LIB-012, phase 5.5): how many earlier versions of each document are kept, and whether versions
 * older than [VersionSettings.AGE_LIMIT_DAYS] days are removed as well.
 *
 * The choice is the same one every snapshot and the daily sweep read. Its ViewModel is found through the app's ViewModel graph like the
 * other sections', and the app lists this section beside the others in `settingsSectionsOf`.
 */
class VersionRetentionSection : SettingsSection {
    override val id: String = "versions"

    /** Between Storage (230), which it is about, and Performance (250). */
    override val order: Int = 235
    override val searchKeywords: List<String> = listOf("versions", "history", "undo", "keep", "older", "remove", "space")

    /** The Library and naming room (R.13): how many earlier versions of a document are kept. */
    override val group: SettingsGroup = SettingsGroup.LIBRARY

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "versions.keep",
            title = stringResource(R.string.os_feature_history_impl_keep_heading),
            kind = SettingKind.CHOICE,
            keywords = listOf("undo", "history", "older versions", "keep", "how many"),
        ),
        SettingEntry(
            id = "versions.age",
            title = pluralStringResource(
                R.plurals.os_feature_history_impl_age_title,
                VersionSettings.AGE_LIMIT_DAYS,
                VersionSettings.AGE_LIMIT_DAYS,
            ),
            keywords = listOf("older", "remove", "days", "age", "limit"),
        ),
    )

    /** How many earlier versions are kept, from the same store the chips write. */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<VersionRetentionViewModel>(key = "versions")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val keep = state.settings.keep
        return if (keep == VersionSettings.KEEP_ALL) {
            stringResource(R.string.os_feature_history_impl_summary_keep_all)
        } else {
            pluralStringResource(R.plurals.os_feature_history_impl_summary_keep_count, keep, keep)
        }
    }

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_history_impl_section_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_history_impl_section_subtitle)

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<VersionRetentionViewModel>(key = "versions")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val settings = state.settings

        OsSettingsSectionFrame(title = title(), modifier = modifier, art = PaperCutArt.PAGE) {
            // A change the disk refused: the row still shows the previous choice, and the note says so (A9c-X01).
            OsBanner(
                visible = state.saveFailed,
                modifier = Modifier.padding(bottom = 8.dp),
                onDismiss = { viewModel.onAction(VersionRetentionAction.DismissSaveFailure) },
            ) {
                Text(
                    text = stringResource(R.string.os_feature_history_impl_keep_save_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.ink,
                )
            }
            OsSectionHeader(text = stringResource(R.string.os_feature_history_impl_keep_heading))
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .settingsRowHighlight("versions.keep", highlightEntryId),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VersionSettings.KEEP_CHOICES.forEach { count ->
                    OsChip(
                        text = stringResource(R.string.os_feature_history_impl_keep_count, count),
                        onClick = { viewModel.onAction(VersionRetentionAction.SetKeep(count)) },
                        selected = settings.keep == count,
                        tone = ChipTone.INK,
                    )
                }
                OsChip(
                    text = stringResource(R.string.os_feature_history_impl_keep_all),
                    onClick = { viewModel.onAction(VersionRetentionAction.SetKeep(VersionSettings.KEEP_ALL)) },
                    selected = settings.keep == VersionSettings.KEEP_ALL,
                    tone = ChipTone.INK,
                )
            }
            OsSwitchRow(
                title = pluralStringResource(
                    R.plurals.os_feature_history_impl_age_title,
                    VersionSettings.AGE_LIMIT_DAYS,
                    VersionSettings.AGE_LIMIT_DAYS,
                ),
                subtitle = stringResource(R.string.os_feature_history_impl_age_subtitle),
                checked = settings.removeOlderThanAgeLimit,
                onCheckedChange = { viewModel.onAction(VersionRetentionAction.SetRemoveOlder(it)) },
                modifier = Modifier.settingsRowHighlight("versions.age", highlightEntryId),
            )
        }
    }
}
