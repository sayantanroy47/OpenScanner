// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.EgressPermissions
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding

/**
 * The language-pack downloads consent on the Network page (Milestone R, R.13b). The switch is the one that was in Privacy: it stays
 * owned by the Privacy view model, and this slice only draws it on the page that gathers every consent.
 */
@ContributesIntoSet(AppScope::class, binding<NetworkSlice>())
@Inject
class PrivacyNetworkSlice : NetworkSlice {
    /** First on the Network page: the consent that has always been here. */
    override val order: Int = 10

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_network_downloads_heading)

    @Composable
    override fun entries(): List<SettingEntry> = if (!EgressPermissions.isDeclared)
        emptyList()
    else
        listOf(
            SettingEntry(
                id = "privacy.downloads",
                title = stringResource(R.string.os_feature_settings_impl_privacy_allow_downloads),
                keywords = listOf("network", "model", "language pack", "download", "offline", "wifi", "internet", "consent"),
                kind = SettingKind.SWITCH,
            ),
        )

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        // A build with no INTERNET permission has no consent to draw (the Network page then hides this slice).
        if (!EgressPermissions.isDeclared) return
        val viewModel = osViewModel<PrivacyViewModel>(key = "privacy")
        val state by viewModel.state.collectAsStateWithLifecycle()
        if (state.consentNotSaved) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_consent_not_saved),
                color = OsTheme.colors.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        OsSwitchRow(
            title = stringResource(R.string.os_feature_settings_impl_privacy_allow_downloads),
            subtitle = stringResource(R.string.os_feature_settings_impl_privacy_allow_downloads_subtitle),
            checked = state.consent.allows(EgressPurpose.LANGUAGE_PACK_DOWNLOAD),
            // The switch is meaningless in a build that cannot reach the network, and offering it would suggest it could do
            // something.
            enabled = state.canReachNetwork,
            onCheckedChange = { allowed ->
                // Only downloads change: a destination the person connected keeps its consent, whichever way this goes.
                val next = if (allowed) state.consent.withDownloads() else state.consent.withoutDownloads()
                viewModel.onAction(PrivacyAction.SetConsent(next))
            },
            modifier = modifier.settingsRowHighlight("privacy.downloads", highlightEntryId),
        )
    }
}
