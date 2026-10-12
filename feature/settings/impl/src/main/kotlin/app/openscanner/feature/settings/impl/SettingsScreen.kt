// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.SettingsSection

/**
 * The Settings screen (FR-UX-018 and every later feature's settings).
 *
 * It renders whatever [SettingsSection]s the build collected, in their declared order. It knows
 * nothing about any of them, which is what lets a new feature add settings without editing this file
 * (ADR-0014 "add, don't edit").
 */
@Composable
fun SettingsScreen(
    sections: List<SettingsSection>,
    modifier: Modifier = Modifier,
) {
    OsScreen(
        title = stringResource(R.string.os_feature_settings_impl_title),
        titleStyle = MaterialTheme.typography.displaySmall,
        modifier = modifier,
    ) { contentModifier ->
        Column(
            contentModifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            sections.sortedBy { it.order }.forEach { section ->
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    section.Content(Modifier.fillMaxWidth())
                }
            }
            // Room to scroll the last row clear of the floating dock (the library's list keeps the same 148dp).
            Spacer(Modifier.height(148.dp))
        }
    }
}
