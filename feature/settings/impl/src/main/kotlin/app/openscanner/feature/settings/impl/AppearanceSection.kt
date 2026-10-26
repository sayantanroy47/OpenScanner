// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.ThemeSwatch
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeFamily
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.designsystem.theme.ThemeRegistry
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings -> Appearance (FR-UX-018, FR-UX-001, FR-UX-002).
 *
 * A contributed section like any other: the Settings screen renders what it is given, in order, so this
 * file is the entire change a new settings area requires.
 *
 * **It no longer takes a `SettingsStoreFactory` (1.1-19 step 5).** `AppearanceViewModel` carries
 * `@Inject`/`@ViewModelKey` and the graph supplies its store, so a section whose job is to draw controls
 * now takes nothing at all — the clearest way to see what the migration bought.
 *
 * R.13b: the glass choice is an expert control, so it is drawn on the Look room's Advanced page.
 */
class AppearanceSection : SettingsSection {
    override val id: String = "appearance"
    // After Scanning and Text recognition, as on the board: what the app does comes before how it looks.
    override val order: Int = 200
    override val searchKeywords: List<String> =
        listOf(
            "theme", "dark", "light", "glass", "blur", "motion", "haptics", "appearance", "look", "lamplight",
            "night", "ink", "black", "oled", "contrast", "linen",
        )

    /** The Look and about room (R.13): the look, motion and haptics, the performance tier and About. */
    override val group: SettingsGroup = SettingsGroup.LOOK

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_appearance_title)

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "appearance.look",
            title = stringResource(R.string.os_feature_settings_impl_family_label),
            kind = SettingKind.CHOICE,
            keywords = listOf("lamplight", "ink", "linen", "quiet glass", "theme", "dark", "paper"),
        ),
        SettingEntry(
            id = "appearance.theme",
            title = stringResource(R.string.os_feature_settings_impl_theme_label),
            kind = SettingKind.CHOICE,
            keywords = listOf("dark", "light", "system", "night", "black", "appearance", "colour"),
        ),
        SettingEntry(
            id = "appearance.glass",
            title = stringResource(R.string.os_feature_settings_impl_glass_label),
            kind = SettingKind.CHOICE,
            keywords = listOf("blur", "frosted", "transparent", "glass", "reduced"),
            advanced = true,
        ),
        SettingEntry(
            id = "appearance.reduce_motion",
            title = stringResource(R.string.os_feature_settings_impl_reduce_motion_title),
            keywords = listOf("motion", "animation", "decorative", "still"),
        ),
        SettingEntry(
            id = "appearance.haptics",
            title = stringResource(R.string.os_feature_settings_impl_haptics_title),
            keywords = listOf("vibrate", "vibration", "tap", "buzz"),
        ),
    )

    /** The look in use, by its name and its theme mode: "Quiet glass · System". */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<AppearanceViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val family = ThemeRegistry.byId(state.themeFamily)
        return stringResource(family.nameRes()) + STATUS_SEPARATOR +
            stringResource(ThemeMode.fromId(state.themeMode).labelRes())
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<AppearanceViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        // The board's Appearance card: Look and Theme, then the two switches. Glass is an expert choice (see AdvancedContent).
        OsSettingsSectionFrame(title = title(), modifier = modifier, art = PaperCutArt.APPEARANCE) {
            if (ThemeRegistry.hasChoice) {
                // The families as tiny phones in their own colours (idea board 29), in the variant the app is showing now.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .settingsRowHighlight("appearance.look", highlightEntryId),
                ) {
                    Text(
                        text = stringResource(R.string.os_feature_settings_impl_family_label),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    val dark = OsTheme.isDark
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemeRegistry.all.forEach { family ->
                            // Every preview sits on the same raised card (R.13 fix): a family whose paper is the section's own black
                            // (Ink) would otherwise draw a bare orb with no phone around it.
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(OsTheme.colors.surfaceRaised)
                                    .border(1.dp, OsTheme.colors.outline, RoundedCornerShape(18.dp))
                                    .padding(horizontal = 6.dp),
                            ) {
                                ThemeSwatch(
                                    colors = family.variant(dark),
                                    orb = family.dark.accent,
                                    name = stringResource(family.nameRes()),
                                    detail = stringResource(family.detailRes()),
                                    selected = family.id == ThemeRegistry.byId(state.themeFamily).id,
                                    onClick = { viewModel.onAction(AppearanceAction.SetThemeFamily(family.id)) },
                                )
                            }
                        }
                    }
                }
                OsDivider()
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .settingsRowHighlight("appearance.theme", highlightEntryId),
            ) {
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_theme_label),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                )
                OsSegmentedControl(
                    options = ThemeMode.entries,
                    selected = ThemeMode.fromId(state.themeMode),
                    onSelect = { viewModel.onAction(AppearanceAction.SetThemeMode(it)) },
                    label = { mode -> stringResource(mode.labelRes()) },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
            }
            OsDivider()
            OsSwitchRow(
                title = stringResource(R.string.os_feature_settings_impl_reduce_motion_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_reduce_motion_subtitle),
                checked = state.reduceMotion,
                onCheckedChange = { viewModel.onAction(AppearanceAction.SetReduceMotion(it)) },
                modifier = Modifier.settingsRowHighlight("appearance.reduce_motion", highlightEntryId),
            )
            OsDivider()
            OsSwitchRow(
                title = stringResource(R.string.os_feature_settings_impl_haptics_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_haptics_subtitle),
                checked = state.hapticsEnabled,
                onCheckedChange = { viewModel.onAction(AppearanceAction.SetHaptics(it)) },
                modifier = Modifier.settingsRowHighlight("appearance.haptics", highlightEntryId),
            )
        }
    }

    /** The glass choice (R.13b, W2): an expert control, drawn on the Look room's Advanced page. */
    @Composable
    override fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<AppearanceViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val glassPreference = GlassTierPreference.fromId(state.glassTier)
        Column(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .settingsRowHighlight("appearance.glass", highlightEntryId),
        ) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_glass_label),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(glassPreference.subtitleRes()),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
            OsSegmentedControl(
                options = GlassTierPreference.entries,
                selected = glassPreference,
                onSelect = { viewModel.onAction(AppearanceAction.SetGlassTier(it)) },
                label = { tier -> stringResource(tier.labelRes()) },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
    }
}

internal fun ThemeFamily.nameRes(): Int = when (id) {
    ThemeRegistry.LAMPLIGHT -> R.string.os_feature_settings_impl_family_lamplight
    ThemeRegistry.INK -> R.string.os_feature_settings_impl_family_ink
    ThemeRegistry.LINEN -> R.string.os_feature_settings_impl_family_linen
    else -> R.string.os_feature_settings_impl_family_quiet_glass
}

internal fun ThemeFamily.detailRes(): Int = when (id) {
    ThemeRegistry.LAMPLIGHT -> R.string.os_feature_settings_impl_family_lamplight_detail
    ThemeRegistry.INK -> R.string.os_feature_settings_impl_family_ink_detail
    ThemeRegistry.LINEN -> R.string.os_feature_settings_impl_family_linen_detail
    else -> R.string.os_feature_settings_impl_family_quiet_glass_detail
}

internal fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.os_feature_settings_impl_theme_system
    ThemeMode.DARK -> R.string.os_feature_settings_impl_theme_dark
    ThemeMode.LIGHT -> R.string.os_feature_settings_impl_theme_light
}

internal fun GlassTierPreference.labelRes(): Int = when (this) {
    GlassTierPreference.AUTO -> R.string.os_feature_settings_impl_glass_auto
    GlassTierPreference.FULL -> R.string.os_feature_settings_impl_glass_full
    GlassTierPreference.REDUCED -> R.string.os_feature_settings_impl_glass_reduced
    GlassTierPreference.FROSTED -> R.string.os_feature_settings_impl_glass_frosted
}

internal fun GlassTierPreference.subtitleRes(): Int = when (this) {
    GlassTierPreference.AUTO -> R.string.os_feature_settings_impl_glass_auto_subtitle
    GlassTierPreference.FULL -> R.string.os_feature_settings_impl_glass_full_subtitle
    GlassTierPreference.REDUCED -> R.string.os_feature_settings_impl_glass_reduced_subtitle
    GlassTierPreference.FROSTED -> R.string.os_feature_settings_impl_glass_frosted_subtitle
}
