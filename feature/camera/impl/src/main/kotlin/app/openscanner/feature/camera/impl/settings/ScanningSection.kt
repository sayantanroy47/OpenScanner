// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.camera.impl.R

/**
 * Settings â†’ Scanning (M1 task 1.2-07, FR-CAP-003, FR-CAP-011).
 *
 * Contributed by `feature:camera:impl`, which is the module that owns the behaviour these rows control: the
 * capture pipeline reads `ScanningSettings`, so the section and its reader live together and neither `app` nor
 * `core:ui` names either.
 *
 * ## Two rows the board draws that this does not
 *
 * The board shows **Torch memory** and the **default filter**, and both exist in [ScanningSettings] â€” the rows
 * are simply not drawn yet. That is deliberate rather than an oversight: neither has a reader. The torch is
 * re-read on every camera start and nothing consults `rememberTorch`, and the default filter is applied by
 * `DocumentCaptureMode`, which carries its own `defaultFilterId` from the registry. **A settings row that
 * writes a value nothing reads is a worse lie than a missing row**, because it looks like it worked. They
 * arrive with their readers: torch memory in 1.4-12, the filter in 1.4-17.
 *
 * The board's **Page size** row ("Match the paper") is also absent for the same reason, and it belongs to the
 * export presets rather than to capture â€” Phase 11.
 */
class ScanningSection : SettingsSection {
    override val id: String = "scanning"

    /** After Appearance (10) and before Privacy (210): the board puts it second, after Appearance. */
    override val order: Int = 100

    override val searchKeywords: List<String> = listOf(
        "scanning", "capture", "auto", "shutter", "sound", "torch", "camera", "mode", "filter",
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_camera_impl_scanning_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<ScanningViewModel>(key = "scanning")
        val state by viewModel.state.collectAsStateWithLifecycle()

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_camera_impl_capture_label)) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_auto_capture_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_auto_capture_subtitle),
                    checked = state.autoCapture,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetAutoCapture(it)) },
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_shutter_sound_title),
                    // The board's own subtitle, and the honest one: the app cannot know the region, so this row
                    // cannot promise the sound is off everywhere. 1.4-12 enforces the legal floor over it.
                    subtitle = stringResource(R.string.os_feature_camera_impl_shutter_sound_subtitle),
                    checked = state.shutterSound,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetShutterSound(it)) },
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_camera_impl_window_label)) {
                val seconds = state.autoCaptureMillis / 1000f
                Text(
                    text = stringResource(R.string.os_feature_camera_impl_auto_capture_window, seconds),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
                OsDivider()
                val continuation = state.continuationMillis / 1000f
                Text(
                    text = stringResource(R.string.os_feature_camera_impl_continuation_window, continuation),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
}
