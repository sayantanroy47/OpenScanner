// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.titleCollapse

/**
 * The Settings screen (FR-UX-018 and every later feature's settings).
 *
 * It renders whatever [SettingsSection]s the build collected, in their declared order. It knows nothing about any of
 * them, which is what lets a new feature add settings without editing this file (ADR-0014 "add, don't edit").
 *
 * On a compact window the sections are one scrolling page, as they always were. On a medium or expanded window the
 * screen is the section list alone, and a section opens beside it in the detail pane (FR-UX-008): [onOpenSection] asks
 * for that, and [selectedSectionId] marks the row whose section is open.
 */
@Composable
fun SettingsScreen(
    sections: List<SettingsSection>,
    modifier: Modifier = Modifier,
    selectedSectionId: String? = null,
    onOpenSection: (String) -> Unit = {},
) {
    val windowSize = LocalOsWindowSize.current
    if (windowSize.width == OsWindowClass.COMPACT) {
        SettingsPage(sections = sections, modifier = modifier)
    } else {
        SettingsSectionList(
            sections = sections,
            selectedSectionId = selectedSectionId,
            onOpenSection = onOpenSection,
            modifier = modifier,
        )
    }
}

/** The compact Settings page: every section in one scrolling column, under the big title. */
@Composable
private fun SettingsPage(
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

/** The list pane on a wide window: the title, then one row per section. A section's content is in the detail pane. */
@Composable
private fun SettingsSectionList(
    sections: List<SettingsSection>,
    selectedSectionId: String?,
    onOpenSection: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(R.string.os_feature_settings_impl_title)
    val scroll = rememberScrollState()
    val glass = rememberGlassState()
    val collapse by scroll.titleCollapse()
    val width = LocalOsWindowSize.current.width
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .glassSource(glass)
                .verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // The title and the rows share one reading column, so on a wide window both sit centred at the same
            // measure.
            Column(
                Modifier
                    .widthIn(max = OsWindowLayout.contentMaxWidth(width))
                    .fillMaxWidth(),
            ) {
                OsLargeTitle(title = title, modifier = Modifier.padding(horizontal = 22.dp))
                sections.sortedBy { it.order }.forEach { section ->
                    val selected = section.id == selectedSectionId
                    OsListRow(
                        title = section.title(),
                        subtitle = section.subtitle(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (selected) OsTheme.colors.accentSoft else Color.Transparent),
                        onClick = { onOpenSection(section.id) },
                    )
                }
            }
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

/**
 * One section opened in the detail pane on a wide window (FR-UX-008): the section's title, then its content. A section
 * id that no feature contributes any more closes itself through [onBack] rather than showing an empty pane.
 */
@Composable
internal fun SettingsSectionDetail(
    section: SettingsSection?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (section == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val scroll = rememberScrollState()
    val width = LocalOsWindowSize.current.width
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(scroll),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier
                .widthIn(max = OsWindowLayout.contentMaxWidth(width))
                .fillMaxWidth(),
        ) {
            Text(
                text = section.title(),
                style = AppType.sectionHeader,
                color = OsTheme.colors.ink,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 28.dp, bottom = 8.dp),
            )
            section.Content(Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(32.dp))
    }
}
