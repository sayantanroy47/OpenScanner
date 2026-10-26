// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.security.EgressPermissions
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import app.openscanner.feature.document.impl.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding

/**
 * The language packs' consent on the Network page (R.13b): whether a pack may download on mobile data. It reads and writes the
 * same preference the Text recognition page always has, through [RecognitionViewModel].
 */
@ContributesIntoSet(AppScope::class, binding<NetworkSlice>())
@Inject
class DocumentNetworkSlice : NetworkSlice {
    /** After the cloud sends (100): the language packs' mobile data follows them on the Network page. */
    override val order: Int = 200

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_document_impl_network_slice_title)

    @Composable
    override fun entries(): List<SettingEntry> = if (EgressPermissions.isDeclared) {
        listOf(
            SettingEntry(
                id = "document.mobile_data",
                title = stringResource(R.string.os_feature_document_impl_packs_mobile_title),
                keywords = listOf("mobile data", "cellular", "network", "wifi", "wi-fi", "download"),
            ),
        )
    } else {
        emptyList()
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        // A build with no INTERNET permission (`fossOffline`, M7 7.6) cannot download, so there is no consent to draw.
        if (!EgressPermissions.isDeclared) return
        val viewModel = osViewModel<RecognitionViewModel>(key = "recognition")
        val state by viewModel.state.collectAsStateWithLifecycle()
        Column(modifier.fillMaxWidth()) {
            OsSwitchRow(
                title = stringResource(R.string.os_feature_document_impl_packs_mobile_title),
                subtitle = stringResource(R.string.os_feature_document_impl_packs_mobile_subtitle),
                checked = state.mobileData,
                onCheckedChange = { viewModel.onAction(RecognitionAction.SetMobileData(it)) },
                modifier = Modifier.settingsRowHighlight("document.mobile_data", highlightEntryId),
            )
        }
    }
}
