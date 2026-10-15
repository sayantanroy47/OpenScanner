// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.titleCollapse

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
    val title = stringResource(R.string.os_feature_settings_impl_title)
    val scroll = rememberScrollState()
    val glass = rememberGlassState()
    val collapse by scroll.titleCollapse()
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .glassSource(glass)
                .verticalScroll(scroll),
        ) {
            // The big wide title scrolls away and collapses into the glass bar, as on the library (idea board 15).
            OsLargeTitle(title = title, modifier = Modifier.padding(horizontal = 22.dp))
            sections.sortedBy { it.order }.forEach { section ->
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    section.Content(Modifier.fillMaxWidth())
                }
            }
            // Room to scroll the last row clear of the floating dock (the library's list keeps the same 148dp).
            Spacer(Modifier.height(148.dp))
        }
        if (collapse > 0f) {
            OsCollapsedTitleBar(
                title = title,
                collapse = { collapse },
                glassState = glass,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}
