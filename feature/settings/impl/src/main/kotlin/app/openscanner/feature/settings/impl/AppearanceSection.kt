package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.metroViewModel

/**
 * Settings → Appearance (FR-UX-018, FR-UX-001, FR-UX-002).
 *
 * A contributed [SettingsSection] like any other: the Settings screen renders what the graph
 * collected, in order, so this file is the entire change a new settings area requires.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class AppearanceSection : SettingsSection {
    override val id: String = "appearance"
    override val order: Int = 10
    override val searchKeywords: List<String> =
        listOf("theme", "dark", "light", "glass", "blur", "motion", "haptics", "appearance")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_appearance_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = metroViewModel<AppearanceViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val glassPreference = GlassTierPreference.fromId(state.glassTier)

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_settings_impl_theme_label)) {
                OsSegmentedControl(
                    options = ThemeMode.entries,
                    selected = ThemeMode.fromId(state.themeMode),
                    onSelect = { viewModel.onAction(AppearanceAction.SetThemeMode(it)) },
                    label = { mode -> stringResource(mode.labelRes()) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                )
                OsDivider()
            }

            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_settings_impl_glass_label),
                subtitle = stringResource(glassPreference.subtitleRes()),
            ) {
                OsSegmentedControl(
                    options = GlassTierPreference.entries,
                    selected = glassPreference,
                    onSelect = { viewModel.onAction(AppearanceAction.SetGlassTier(it)) },
                    label = { tier -> stringResource(tier.labelRes()) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }

            OsDivider()
            OsSwitchRow(
                title = stringResource(R.string.os_feature_settings_impl_reduce_motion_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_reduce_motion_subtitle),
                checked = state.reduceMotion,
                onCheckedChange = { viewModel.onAction(AppearanceAction.SetReduceMotion(it)) },
            )

            OsSwitchRow(
                title = stringResource(R.string.os_feature_settings_impl_haptics_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_haptics_subtitle),
                checked = state.hapticsEnabled,
                onCheckedChange = { viewModel.onAction(AppearanceAction.SetHaptics(it)) },
            )
            OsDivider()
        }
    }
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
