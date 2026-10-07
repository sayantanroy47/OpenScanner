// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.app.R
import app.openscanner.core.designsystem.component.CountdownRing
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsGap
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen

/**
 * The design-system gallery: a debug-only screen that mirrors the prototype's DesignSystem board.
 *
 * It exists so the design can be *checked* rather than trusted. The plan's own acceptance step is to
 * "compare the gallery side by side with the prototype artifact", which is only possible if the
 * gallery renders every token and every component in one place.
 *
 * Sections follow the prototype board, and each one answers a question a reviewer would otherwise have
 * to read source to answer:
 *
 * - **colour**: all nineteen tokens, drawn as swatches rather than listed as names, because a token's
 *   value is a colour and a name tells you nothing about whether it looks right.
 * - **type**: every step of the scale at its real size, so a hierarchy problem is visible.
 * - **glass**: the three tiers side by side, which is the only way to see whether the tint and rim
 *   read as glass or as a grey box.
 * - **components**: every public component in its states, including disabled and selected, because a
 *   component that only looks right when enabled is half-designed.
 *
 * Everything a reader sees is a string resource except the *names* of tokens and type steps, which are
 * identifiers from the board: translating "displayLarge" into a word would make the board useless as a
 * reference, so those stay as they are written in the design system's own source.
 */
@Composable
fun DesignGalleryScreen(modifier: Modifier = Modifier) {
    OsScreen(
        title = stringResource(R.string.os_gallery_title),
        subtitle = stringResource(R.string.os_gallery_subtitle),
        modifier = modifier,
    ) { contentModifier ->
        LazyColumn(contentModifier.fillMaxSize()) {
            item { ColourSection() }
            item { TypeSection() }
            item { GlassSection() }
            item { ButtonsSection() }
            item { RowsSection() }
            item { FeedbackSection() }
            item { OrbSection() }
            item { Spacer(Modifier.height(96.dp)) }
        }
    }
}

/** Every colour token, as a swatch with its name. */
@Composable
private fun ColourSection() {
    val colors = OsTheme.colors
    val tokens = listOf(
        "paper" to colors.paper,
        "ink" to colors.ink,
        "inkMuted" to colors.inkMuted,
        "inkFaint" to colors.inkFaint,
        "accent" to colors.accent,
        "onAccent" to colors.onAccent,
        "accentSoft" to colors.accentSoft,
        "background" to colors.background,
        "surface" to colors.surface,
        "surfaceRaised" to colors.surfaceRaised,
        "outline" to colors.outline,
        "scrim" to colors.scrim,
        "onGlass" to colors.onGlass,
        "onGlassMuted" to colors.onGlassMuted,
        "rim" to colors.rim,
        "error" to colors.error,
        "onError" to colors.onError,
        "success" to colors.success,
        "warning" to colors.warning,
    )
    OsSectionHeader(stringResource(R.string.os_gallery_section_colour))
    // Two per row: a swatch wide enough to judge a tint needs half the width, and a row of nineteen
    // tiny squares tells a reviewer nothing.
    tokens.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)) {
            pair.forEach { (name, colour) ->
                ColourSwatch(name = name, colour = colour, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ColourSwatch(name: String, colour: Color, modifier: Modifier = Modifier) {
    Row(modifier.padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(colour),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = name,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** The type scale at its real size. */
@Composable
private fun TypeSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_type))
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text("displayLarge", style = MaterialTheme.typography.displayLarge, color = OsTheme.colors.ink)
        Text("headlineMedium", style = MaterialTheme.typography.headlineMedium, color = OsTheme.colors.ink)
        Text("titleLarge", style = MaterialTheme.typography.titleLarge, color = OsTheme.colors.ink)
        Text("bodyLarge", style = MaterialTheme.typography.bodyLarge, color = OsTheme.colors.inkMuted)
        Text("labelLarge", style = MaterialTheme.typography.labelLarge, color = OsTheme.colors.inkMuted)
        Text("AppType.sectionHeader", style = AppType.sectionHeader, color = OsTheme.colors.inkFaint)
        Text("AppType.pageCounter", style = AppType.pageCounter, color = OsTheme.colors.inkMuted)
        Text("AppType.metadata", style = AppType.metadata, color = OsTheme.colors.inkFaint)
    }
}

/** The three glass tiers, side by side over a coloured field so the tint is visible. */
@Composable
private fun GlassSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_glass))
    val glassState = rememberGlassState()
    // The tier and its label together. Passing only the label is what made all three tiles look the same:
    // `GlassSurface` falls back to the theme's tier when `tierOverride` is null, so the section drew FULL
    // three times and showed a reviewer that the three tiers were identical.
    val tiers = listOf(
        GlassTier.FULL to R.string.glass_full,
        GlassTier.REDUCED to R.string.glass_reduced,
        GlassTier.FROSTED to R.string.glass_frosted,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        tiers.forEach { (tier, label) ->
            Box(
                Modifier
                    .weight(1f)
                    .height(96.dp)
                    // A checker of accent and ink behind each tier, because glass over a flat colour is
                    // indistinguishable from a flat colour.
                    .background(OsTheme.colors.accentSoft),
            ) {
                GlassSurface(
                    state = glassState,
                    modifier = Modifier.fillMaxSize(),
                    tierOverride = tier,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(label),
                            color = OsTheme.colors.onGlass,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/** Every button, including the disabled state. */
@Composable
private fun ButtonsSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_buttons))
    val disabled = stringResource(R.string.os_gallery_disabled)
    Column(Modifier.padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsPrimaryButton(text = stringResource(R.string.os_gallery_button_primary), onClick = {})
            Spacer(Modifier.width(10.dp))
            OsPrimaryButton(text = disabled, enabled = false, onClick = {})
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsSecondaryButton(
                text = stringResource(R.string.os_gallery_button_secondary),
                onClick = {},
            )
            Spacer(Modifier.width(10.dp))
            OsSecondaryButton(text = disabled, enabled = false, onClick = {})
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsTextButton(text = stringResource(R.string.os_gallery_button_text), onClick = {})
            Spacer(Modifier.width(10.dp))
            OsTextButton(text = disabled, enabled = false, onClick = {})
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsIconButton(
                icon = Icons.Filled.Search,
                contentDescription = stringResource(R.string.os_gallery_cd_search),
                onClick = {},
            )
            OsIconButton(
                icon = Icons.Filled.Add,
                contentDescription = stringResource(R.string.os_gallery_cd_add),
                onClick = {},
            )
            OsIconButton(
                icon = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.os_gallery_cd_refresh),
                onClick = {},
            )
            OsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(
                    app.openscanner.core.ui.R.string.os_core_ui_action_close,
                ),
                onClick = {},
            )
            OsIconButton(
                icon = Icons.Filled.Delete,
                contentDescription = stringResource(
                    app.openscanner.core.ui.R.string.os_core_ui_action_delete,
                ),
                onClick = {},
            )
            OsIconButton(
                icon = Icons.Filled.Check,
                contentDescription = disabled,
                enabled = false,
                onClick = {},
            )
        }
        OsGap(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsChip(
                text = stringResource(R.string.os_gallery_selected),
                selected = true,
                onClick = {},
            )
            Spacer(Modifier.width(8.dp))
            OsChip(
                text = stringResource(R.string.os_gallery_unselected),
                selected = false,
                onClick = {},
            )
        }
    }
}

/** List rows and dividers. */
@Composable
private fun RowsSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_rows))
    OsListRow(
        title = stringResource(R.string.os_gallery_row_title_only),
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    OsListRow(
        title = stringResource(R.string.os_gallery_row_title_subtitle),
        subtitle = stringResource(R.string.os_gallery_row_subtitle),
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    OsListRow(
        title = stringResource(R.string.os_gallery_row_clickable),
        subtitle = stringResource(R.string.os_gallery_row_chevron),
        onClick = {},
        modifier = Modifier.fillMaxWidth(),
    )
    OsDivider()
    OsSwitchRow(
        title = stringResource(R.string.os_gallery_row_switch_on),
        subtitle = stringResource(R.string.os_gallery_row_switch_subtitle),
        checked = true,
        onCheckedChange = {},
    )
    OsSwitchRow(
        title = stringResource(R.string.os_gallery_row_switch_off),
        checked = false,
        onCheckedChange = {},
    )
    OsSwitchRow(
        title = stringResource(R.string.os_gallery_row_switch_disabled),
        checked = true,
        enabled = false,
        onCheckedChange = {},
    )
}

/** Banners, empty state and the countdown ring. */
@Composable
private fun FeedbackSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_feedback))
    OsBanner(
        visible = true,
        modifier = Modifier.padding(horizontal = 20.dp),
    ) {
        Text(
            text = stringResource(R.string.os_gallery_banner),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
        )
    }
    OsGap(1)
    OsEmptyState(
        title = stringResource(R.string.os_gallery_empty_title),
        message = stringResource(R.string.os_gallery_empty_message),
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CountdownRing(progress = 0.25f)
        Spacer(Modifier.width(16.dp))
        CountdownRing(progress = 0.75f)
    }
}

/** The Scan orb and the dock slot. */
@Composable
private fun OrbSection() {
    OsSectionHeader(stringResource(R.string.os_gallery_section_orb))
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScanOrb(
            onClick = {},
            contentDescription = stringResource(R.string.cd_scan_orb),
        )
    }
}
