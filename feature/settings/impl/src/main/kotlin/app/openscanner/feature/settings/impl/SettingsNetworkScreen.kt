// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.layout.listEndClearance
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.OsBackButton
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.adaptive.LocalOsWindowSize

/**
 * The Network page (Milestone R, R.13b): every consent that lets OpenScanner use the network, in one place. Each block is one module's
 * slice, drawn under the slice's own heading, so the module that owns a preference still owns its rows. [highlightEntryId] lights the
 * row a search result named.
 */
@Composable
fun SettingsNetworkScreen(
    slices: List<NetworkSlice>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    highlightEntryId: String? = null,
) {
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
            // The Back button clears the status bar, as the room pages' top bars do (the shell draws edge to edge). Without it the
            // button sat under the clock and the battery icons. The inset is consumed for the title below, which would add its own.
            Column(Modifier.statusBarsPadding().consumeWindowInsets(WindowInsets.statusBars)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isCompactWindow()) OsBackButton(onClick = onBack)
                }
                OsLargeTitle(
                    title = stringResource(R.string.os_feature_settings_impl_network_title),
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
            }
            Text(
                text = stringResource(R.string.os_feature_settings_impl_network_status),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 8.dp),
            )
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                slices.sortedBy { it.order }.filter { it.entries().isNotEmpty() }.forEach { slice ->
                    OsSettingsSectionFrame(title = slice.title(), modifier = Modifier.fillMaxWidth()) {
                        slice.Content(Modifier.fillMaxWidth(), highlightEntryId)
                    }
                }
            }
        }
        // Room to scroll the last row clear of the floating dock, and of the navigation bar beneath it (LocalDockClearance).
        // With the keyboard up the spacer grows to its height, so the last field or result can scroll above it (N1).
        Spacer(Modifier.navigationBarsPadding().imePadding().height(listEndClearance()))
    }
}
