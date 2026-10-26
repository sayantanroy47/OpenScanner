// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.DeviceTierDetector
import app.openscanner.core.common.TierChoice
import app.openscanner.core.common.TierOverride
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings -> Performance (M1 1.24-01, FR-UX-016).
 *
 * The app decides by itself how much to do at once from the phone's memory, and says which kind of phone it took this for. A
 * person who knows better - a phone with a lot of memory that is slow, or one that runs out of it - can pick a tier instead.
 * Nothing is taken away on a smaller tier: the same features run, with less looked at, less in memory and fewer jobs at once. The
 * choice is read when the app starts, so it says so.
 *
 * R.13b: the tier is an expert control, so it is drawn on the Look room's Advanced page and the room page has no block of its own.
 */
class PerformanceSection : SettingsSection {
    override val id: String = "performance"

    /** After Privacy (210) and before About (900). */
    override val order: Int = 250
    override val searchKeywords: List<String> = listOf("performance", "memory", "lite", "slow", "ram", "speed")

    /** The Look and about room (R.13): the performance tier sits there as an expert choice. */
    override val group: SettingsGroup = SettingsGroup.LOOK

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "performance.tier",
            title = stringResource(R.string.os_feature_settings_impl_performance_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("memory", "lite", "slow", "ram", "speed", "automatic", "standard", "full"),
            advanced = true,
        ),
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_performance_title)

    /** Nothing on the room page: the tier is an expert choice (see [AdvancedContent]). */
    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
    }

    @Composable
    override fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
        val context = LocalContext.current
        var choice by remember { mutableStateOf(TierOverride.read(context)) }
        val automatic = remember { DeviceTierDetector.automatic(context) }

        Column(
            modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp)
                .settingsRowHighlight("performance.tier", highlightEntryId),
        ) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_performance_detected, stringResource(automatic.labelRes())),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )
            OsSegmentedControl(
                options = TierChoice.entries,
                selected = choice,
                onSelect = {
                    choice = it
                    TierOverride.write(context, it)
                },
                label = { option -> stringResource(option.labelRes()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp),
            )
            Text(
                text = stringResource(R.string.os_feature_settings_impl_performance_restart),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
            )
        }
    }
}

private fun TierChoice.labelRes(): Int = when (this) {
    TierChoice.AUTO -> R.string.os_feature_settings_impl_performance_auto
    TierChoice.LITE -> R.string.os_feature_settings_impl_performance_lite
    TierChoice.STANDARD -> R.string.os_feature_settings_impl_performance_standard
    TierChoice.FULL -> R.string.os_feature_settings_impl_performance_full
}

private fun DeviceTier.labelRes(): Int = when (this) {
    DeviceTier.T0_LITE -> R.string.os_feature_settings_impl_performance_lite
    DeviceTier.T1_STANDARD -> R.string.os_feature_settings_impl_performance_standard
    DeviceTier.T2_FLAGSHIP -> R.string.os_feature_settings_impl_performance_full
}
