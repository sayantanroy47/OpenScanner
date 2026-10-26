// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import android.text.format.Formatter
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings -> Storage (M2 6.6, FR-LIB-013): one row that opens the storage manager, and the size the library takes as its status line.
 *
 * [onOpenStorage] is a callback, as the other sections take theirs: the shell decides where the row goes. [usageBytes] reads what the
 * library takes on disk (R.13b), so the status line is the live figure, read again each time the room opens and never a cached copy.
 */
class StorageSection(
    private val onOpenStorage: () -> Unit = {},
    private val usageBytes: suspend () -> Long = { 0L },
) : SettingsSection {
    override val id: String = "storage"
    override val order: Int = 230
    override val searchKeywords: List<String> = listOf("storage", "space", "cache", "clear", "originals", "disk")

    /** The Library and naming room (R.13): how much room the library takes, and the way to give some back. */
    override val group: SettingsGroup = SettingsGroup.LIBRARY

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "storage.manager",
            title = stringResource(R.string.os_feature_settings_impl_storage_open),
            kind = SettingKind.LINK,
            keywords = listOf("space", "cache", "clear", "empty", "originals", "disk", "trash", "renders", "size"),
        ),
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_storage_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_settings_impl_storage_subtitle)

    /** The size the library takes, in the words the phone uses ("612 MB in use"), once it has been read. */
    @Composable
    override fun summary(): String? {
        val context = LocalContext.current
        val bytes by produceState<Long?>(initialValue = null) { value = usageBytes() }
        val shown = bytes ?: return null
        return stringResource(R.string.os_feature_settings_impl_storage_in_use, Formatter.formatShortFileSize(context, shown))
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        OsSettingsSectionFrame(title = title(), modifier = modifier, art = PaperCutArt.PAGE) {
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_storage_open),
                subtitle = stringResource(R.string.os_feature_settings_impl_storage_open_subtitle),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = onOpenStorage,
                modifier = Modifier.settingsRowHighlight("storage.manager", highlightEntryId),
            )
        }
    }
}
