// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.layout.listEndClearance
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.LocalSettingsHighlight
import app.openscanner.core.ui.OsBackButton
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.SETTINGS_ROW_HIGHLIGHT_MILLIS
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsHighlight
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.titleCollapse
import kotlinx.coroutines.delay

/**
 * One room's page (Milestone R, R.13, pick S2): the wide title, one plain status sentence built from the room's sections, then each
 * section as a headed block, and at the foot the room's one Advanced row (R.13b, W2). A search result opens the page with
 * [highlightEntryId]: the page scrolls to the row and lights it for a moment.
 *
 * On a compact window it has a Back button; on a wide window it is the detail pane beside the tiles, so it has none.
 */
@Composable
fun SettingsGroupScreen(
    group: SettingsGroup,
    sections: List<SettingsSection>,
    modifier: Modifier = Modifier,
    highlightEntryId: String? = null,
    onBack: () -> Unit = {},
    onSearch: () -> Unit = {},
    onOpenAdvanced: () -> Unit = {},
) {
    val roomSections = sections.inGroup(group)
    val title = stringResource(group.titleRes())
    val scroll = rememberScrollState()
    val glass = rememberGlassState()
    val collapse by scroll.titleCollapse()
    val width = LocalOsWindowSize.current.width
    val compact = isCompactWindow()
    // The room's expert rows, named by their titles for the Advanced row's subtitle. None means no Advanced row.
    val advancedNames = roomSections.flatMap { section -> section.entries().filter { it.advanced }.map { it.title } }
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                // The scrolling area ends above the navigation bar, so a row brought into view (a PIN pad, the Languages card) is never
                // left under it. The room's end spacer below pads only the dock and the air above the last row.
                .navigationBarsPadding()
                .glassSource(glass)
                .verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier
                    .widthIn(max = OsWindowLayout.contentMaxWidth(width))
                    .fillMaxWidth(),
            ) {
                // One status-bar inset for the row and the title together. The title's own statusBarsPadding would add a second
                // gap under the row, so the inset is consumed here for the children (Compose does not consume it by itself).
                Column(Modifier.statusBarsPadding().consumeWindowInsets(WindowInsets.statusBars)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (compact) OsBackButton(onClick = onBack)
                        Spacer(Modifier.weight(1f))
                        OsIconButton(
                            icon = OsIcons.Search,
                            contentDescription = stringResource(R.string.os_feature_settings_impl_search_hint),
                            onClick = onSearch,
                        )
                    }
                    OsLargeTitle(title = title, modifier = Modifier.padding(horizontal = 22.dp))
                }
                // The status sentence: each section's live line, read again each time the page opens (never a stale copy).
                val status = roomSections.mapNotNull { section -> section.summary() }
                if (status.isNotEmpty()) {
                    Text(
                        text = status.joinToString(STATUS_SEPARATOR),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 8.dp),
                    )
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    roomSections.forEach { section ->
                        SettingsSectionBlock(section = section, highlightEntryId = highlightEntryId, advanced = false)
                    }
                    if (advancedNames.isNotEmpty()) {
                        // The room's one Advanced row is always its last row (W2), with what is inside named in its subtitle.
                        AdvancedRow(
                            inside = advancedNames,
                            onClick = onOpenAdvanced,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                }
            }
            // Room to scroll the last block clear of the floating dock (LocalDockClearance). The navigation bar is padded by the scroll area
            // above. With the keyboard up the spacer grows to its height, so the last field or result can scroll above it (N1).
            Spacer(Modifier.imePadding().height(listEndClearance()))
        }
        if (collapse > 0f) {
            OsCollapsedTitleBar(
                title = title,
                collapse = { collapse },
                glassState = glass,
                modifier = Modifier.align(Alignment.TopCenter),
                // Back and Search stay reachable once the title has collapsed.
                leading = if (compact) {
                    { OsBackButton(onClick = onBack) }
                } else {
                    null
                },
                trailing = {
                    OsIconButton(
                        icon = OsIcons.Search,
                        contentDescription = stringResource(R.string.os_feature_settings_impl_search_hint),
                        onClick = onSearch,
                    )
                },
            )
        }
    }
}

/**
 * One section as a block on a room page ([advanced] false) or on its room's Advanced page ([advanced] true). A search result that names
 * one of its rows gives the row the highlight (R.13b). When no row of the block answers the result, the whole block is lit instead, so
 * the result still shows where it is.
 */
@Composable
internal fun SettingsSectionBlock(
    section: SettingsSection,
    highlightEntryId: String?,
    advanced: Boolean,
    modifier: Modifier = Modifier,
) {
    val named = highlightEntryId != null && section.entries().any { it.id == highlightEntryId && it.advanced == advanced }
    val highlight = remember(section.id, highlightEntryId, advanced) { SettingsHighlight(highlightEntryId) }
    val requester = remember(section.id, highlightEntryId, advanced) { BringIntoViewRequester() }
    var lit by remember(section.id, highlightEntryId, advanced) { mutableStateOf(false) }
    LaunchedEffect(section.id, highlightEntryId, advanced) {
        if (named) {
            // Two frames: the rows have composed, and each one that matched has said so.
            withFrameNanos { }
            withFrameNanos { }
            if (!highlight.located) {
                requester.bringIntoView()
                lit = true
                delay(SETTINGS_ROW_HIGHLIGHT_MILLIS)
                lit = false
            }
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .bringIntoViewRequester(requester)
            .clip(RoundedCornerShape(18.dp))
            .background(if (lit) OsTheme.colors.accentSoft else Color.Transparent),
    ) {
        CompositionLocalProvider(LocalSettingsHighlight provides highlight) {
            if (advanced) {
                section.AdvancedContent(Modifier.fillMaxWidth(), highlightEntryId)
            } else {
                section.Content(Modifier.fillMaxWidth(), highlightEntryId)
            }
        }
    }
}
