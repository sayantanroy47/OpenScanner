// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection

/**
 * Settings -> Storage (M2 6.6, FR-LIB-013): one row that opens the storage manager.
 *
 * [onOpenStorage] is a callback, as the other sections take theirs: the shell decides where the row goes, and this section depends on
 * nothing but the design system.
 */
class StorageSection(
    private val onOpenStorage: () -> Unit = {},
) : SettingsSection {
    override val id: String = "storage"
    override val order: Int = 230
    override val searchKeywords: List<String> = listOf("storage", "space", "cache", "clear", "originals", "disk")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_storage_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_settings_impl_storage_subtitle)

    @Composable
    override fun Content(modifier: Modifier) {
        OsSettingsSectionFrame(title = title(), modifier = modifier, art = PaperCutArt.PAGE) {
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_storage_open),
                subtitle = stringResource(R.string.os_feature_settings_impl_storage_open_subtitle),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = onOpenStorage,
            )
        }
    }
}
