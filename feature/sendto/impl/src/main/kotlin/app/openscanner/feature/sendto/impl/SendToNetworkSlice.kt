// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import app.openscanner.feature.sendto.impl.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding

/**
 * The cloud sends' consent on the Network page (R.13b): Wi-Fi only, and only while charging. They are the same preferences
 * [DestinationsSettingsViewModel] has always written, and the Destinations section's Network row states them in words.
 */
@ContributesIntoSet(AppScope::class, binding<NetworkSlice>())
@Inject
class SendToNetworkSlice : NetworkSlice {
    /** Cloud sends come first on the Network page; the language packs' mobile data slice follows at 200. */
    override val order: Int = 100

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_sendto_impl_network_slice_title)

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "sendto.wifi_only",
            title = stringResource(R.string.os_feature_sendto_impl_wifi_title),
            keywords = listOf("wifi", "wi-fi", "wireless", "network", "mobile data", "cellular"),
        ),
        SettingEntry(
            id = "sendto.charging_only",
            title = stringResource(R.string.os_feature_sendto_impl_charging_title),
            keywords = listOf("charging", "battery", "plugged", "power"),
        ),
    )

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<DestinationsSettingsViewModel>(key = "destinations")
        val state by viewModel.state.collectAsStateWithLifecycle()
        Column(modifier.fillMaxWidth()) {
            OsSwitchRow(
                title = stringResource(R.string.os_feature_sendto_impl_wifi_title),
                subtitle = stringResource(R.string.os_feature_sendto_impl_wifi_subtitle),
                checked = state.settings.wifiOnly,
                onCheckedChange = { viewModel.setWifiOnly(it) },
                modifier = Modifier.settingsRowHighlight("sendto.wifi_only", highlightEntryId),
            )
            OsSwitchRow(
                title = stringResource(R.string.os_feature_sendto_impl_charging_title),
                subtitle = stringResource(R.string.os_feature_sendto_impl_charging_subtitle),
                checked = state.settings.chargingOnly,
                onCheckedChange = { viewModel.setChargingOnly(it) },
                modifier = Modifier.settingsRowHighlight("sendto.charging_only", highlightEntryId),
            )
        }
    }
}
