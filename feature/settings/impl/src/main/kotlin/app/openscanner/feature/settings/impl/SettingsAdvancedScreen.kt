// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.AdvancedScreen
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection

/**
 * One room's Advanced page (Milestone R, R.13b, W2): the expert rows of every section in [group] (the rows marked advanced), each under
 * its section's name, on one card. The room's Advanced row opens it. [highlightEntryId] lights the row a search result named.
 */
@Composable
fun SettingsAdvancedScreen(
    group: SettingsGroup,
    sections: List<SettingsSection>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    highlightEntryId: String? = null,
) {
    val withExpert = sections.inGroup(group).filter { section -> section.entries().any { it.advanced } }
    AdvancedScreen(
        onBack = onBack,
        modifier = modifier,
        intro = stringResource(R.string.os_feature_settings_impl_advanced_intro),
    ) {
        withExpert.forEachIndexed { index, section ->
            if (index > 0) OsDivider()
            Text(
                text = section.title(),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp),
            )
            SettingsSectionBlock(section = section, highlightEntryId = highlightEntryId, advanced = true)
        }
    }
}
