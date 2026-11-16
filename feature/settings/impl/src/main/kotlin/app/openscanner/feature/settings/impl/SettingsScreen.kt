// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.layout.listEndClearance
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeRegistry
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.titleCollapse

/**
 * The Settings root (Milestone R, R.13, pick S2): the title, "Search every setting", and five tiles, one per room. Each tile's
 * second line is the room's live status, gathered from its sections' [SettingsSection.summary] lines, so it is never stale.
 *
 * It knows nothing about any section but what it is given (ADR-0014 "add, don't edit"). On a wide window the tiles are the list
 * pane and [selectedGroup] marks the room whose page is open beside them.
 */
@Composable
fun SettingsScreen(
    sections: List<SettingsSection>,
    modifier: Modifier = Modifier,
    selectedGroup: SettingsGroup? = null,
    onOpenGroup: (SettingsGroup) -> Unit = {},
    onSearch: () -> Unit = {},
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
            // The title, the search row and the tiles share one reading column, so on a wide window they sit centred at one measure.
            Column(
                Modifier
                    .widthIn(max = OsWindowLayout.contentMaxWidth(width))
                    .fillMaxWidth(),
            ) {
                OsLargeTitle(title = title, modifier = Modifier.padding(horizontal = 22.dp))
                OsListRow(
                    title = stringResource(R.string.os_feature_settings_impl_root_search),
                    leading = OsIcons.Search,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onSearch,
                )
                RoomTiles(sections = sections, selectedGroup = selectedGroup, onOpenGroup = onOpenGroup)
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_root_footer),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 8.dp),
                )
            }
            // Room to scroll the last tile clear of the floating dock, and of the navigation bar beneath it (LocalDockClearance).
            Spacer(Modifier.navigationBarsPadding().height(listEndClearance()))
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

/** The five tiles: Scanning and Library side by side, Sending and Privacy side by side, Look and about across the width. */
@Composable
private fun RoomTiles(
    sections: List<SettingsSection>,
    selectedGroup: SettingsGroup?,
    onOpenGroup: (SettingsGroup) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        // Two tiles side by side need room for a word like "recognition" at the text size in use; at large text sizes or on a
        // narrow phone the tiles stack in one column instead of breaking words (critique 2026-10-26: "recognitio / n" at 200 %).
        val fontScale = LocalDensity.current.fontScale
        val twoColumns = (maxWidth - 12.dp) / 2 / fontScale >= MIN_TILE_WIDTH
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (twoColumns) {
                // Tiles in a row share one height, so a short status does not leave a short tile beside a tall one.
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoomTile(SettingsGroup.SCANNING, sections, selectedGroup, onOpenGroup, Modifier.weight(1f).fillMaxHeight())
                    RoomTile(SettingsGroup.LIBRARY, sections, selectedGroup, onOpenGroup, Modifier.weight(1f).fillMaxHeight())
                }
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoomTile(SettingsGroup.SENDING, sections, selectedGroup, onOpenGroup, Modifier.weight(1f).fillMaxHeight())
                    RoomTile(SettingsGroup.PRIVACY, sections, selectedGroup, onOpenGroup, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                listOf(SettingsGroup.SCANNING, SettingsGroup.LIBRARY, SettingsGroup.SENDING, SettingsGroup.PRIVACY).forEach { group ->
                    RoomTile(group, sections, selectedGroup, onOpenGroup, Modifier.fillMaxWidth())
                }
            }
            RoomTile(SettingsGroup.LOOK, sections, selectedGroup, onOpenGroup, Modifier.fillMaxWidth())
        }
    }
}

/**
 * One room as a flat tile (not glass: glass stays on the things that float). The name is the tile's title and its status lines
 * are the second line; the whole tile is one button for TalkBack, and it is at least as tall as a 48 dp target.
 */
@Composable
private fun RoomTile(
    group: SettingsGroup,
    sections: List<SettingsSection>,
    selectedGroup: SettingsGroup?,
    onOpenGroup: (SettingsGroup) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = sections.inGroup(group).mapNotNull { section -> section.summary() }
    val selected = group == selectedGroup
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) OsTheme.colors.accentSoft else OsTheme.colors.card)
            .clickable(role = Role.Button) { onOpenGroup(group) }
            .heightIn(min = 96.dp)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(group.titleRes()),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        if (status.isNotEmpty()) {
            Text(
                text = status.joinToString(STATUS_SEPARATOR),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (group == SettingsGroup.LOOK) LookPreviews()
    }
}

/**
 * One section opened in the detail pane on a wide window (FR-UX-008): the section's title, then its content. A section
 * id that no feature contributes any more closes itself through [onBack] rather than showing an empty pane.
 *
 * Since R.13 a room opens in its own page ([SettingsGroupScreen]); this stays for the section route a saved stack may still hold.
 */
@Composable
internal fun SettingsSectionDetail(
    section: SettingsSection?,
    highlightEntryId: String?,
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
            .verticalScroll(scroll)
            // A room page draws edge to edge like every screen: its heading clears the status bar (N1).
            .statusBarsPadding(),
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
            section.Content(Modifier.fillMaxWidth(), highlightEntryId)
        }
        // The last row scrolls clear of the navigation bar and the keyboard (N1).
        Spacer(Modifier.navigationBarsPadding().imePadding().height(32.dp))
    }
}

/** Whether the window is compact, where a room page is a full screen with a Back button. */
@Composable
internal fun isCompactWindow(): Boolean = LocalOsWindowSize.current.width == OsWindowClass.COMPACT

/**
 * The four looks as tiny paper cards, each in its own family's colours, so the Look tile shows what each one is like before the page is
 * opened (R.13b). They are decoration: the tile's status line names the look in use, so they carry no words of their own.
 */
@Composable
private fun LookPreviews() {
    val dark = OsTheme.isDark
    Row(
        Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemeRegistry.all.forEach { family ->
            val colours = family.variant(dark)
            Box(
                Modifier
                    .size(width = 40.dp, height = 28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colours.paper),
            ) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 5.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colours.accentFill),
                )
            }
        }
    }
}

/** The narrowest a room tile may be, in dp at 100 % text, before the tiles stack in one column. */
private val MIN_TILE_WIDTH = 150.dp
