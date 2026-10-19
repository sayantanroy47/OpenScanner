// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.camera.impl.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

        // **One card, not two, and no nested sub-headers.** The first draft split these under invented
        // "Capture" and "Timing" labels. The artboard this is compared against (`SettingsLight.dc.html`, via
        // `designFidelity`) draws a single `Scanning` card with a divider between rows — and the fidelity
        // report is what showed the difference. That is the check doing its job, so the fix is to follow the
        // board rather than to argue for the tidier grouping.
        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_camera_impl_scanning_title),
                art = PaperCutArt.CAMERA,
            ) {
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
                OsDivider()
                // The board's "Default filter" and "Page size" slots are not drawn, for the reason in this
                // class's KDoc: both write values nothing reads yet, and a row that looks like it worked is
                // worse than a row that is missing. These timing rows *do* have readers — the countdown
                // ring, the session window and the hands-free timer consume them — so they take those slots.
                SecondsRow(
                    title = stringResource(R.string.os_feature_camera_impl_auto_capture_window_title),
                    millis = state.autoCaptureMillis,
                    range = ScanningSettings.AUTO_CAPTURE_RANGE,
                    stepMillis = 400,
                    onChange = { viewModel.onAction(ScanningAction.SetAutoCaptureMillis(it)) },
                )
                OsDivider()
                SecondsRow(
                    title = stringResource(R.string.os_feature_camera_impl_continuation_window_title),
                    millis = state.continuationMillis,
                    range = ScanningSettings.CONTINUATION_RANGE,
                    stepMillis = 1000,
                    onChange = { viewModel.onAction(ScanningAction.SetContinuationMillis(it)) },
                )
                OsDivider()
                SecondsRow(
                    title = stringResource(R.string.os_feature_camera_impl_hands_free_interval_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_hands_free_interval_subtitle),
                    millis = state.handsFreeIntervalMillis,
                    range = ScanningSettings.HANDS_FREE_RANGE,
                    stepMillis = 1000,
                    onChange = { viewModel.onAction(ScanningAction.SetHandsFreeIntervalMillis(it)) },
                )
                // Stacks (M1 1.16): continuous capture, cutting at separator sheets, and dropping blank backs.
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_continuous_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_continuous_subtitle),
                    checked = state.continuousMode,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetContinuousMode(it)) },
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_split_title_setting),
                    subtitle = stringResource(R.string.os_feature_camera_impl_split_subtitle),
                    checked = state.splitAtSeparators,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetSplitAtSeparators(it)) },
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_drop_blank_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_drop_blank_subtitle),
                    checked = state.dropBlankBacks,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetDropBlankBacks(it)) },
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_evidence_stamp_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_evidence_stamp_subtitle),
                    checked = state.evidenceStamp,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetEvidenceStamp(it)) },
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_barcode_history_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_barcode_history_subtitle),
                    checked = state.barcodeHistory,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetBarcodeHistory(it)) },
                )
                OsDivider()
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                var sheetFailed by remember { mutableStateOf(false) }
                OsListRow(
                    title = stringResource(R.string.os_feature_camera_impl_separator_sheet_row),
                    subtitle = stringResource(
                        if (sheetFailed) {
                            R.string.os_feature_camera_impl_separator_sheet_failed
                        } else {
                            R.string.os_feature_camera_impl_separator_sheet_subtitle
                        },
                    ),
                    onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.Default) {
                                runCatching { SeparatorSheetPdf.write(context) }.getOrNull()
                            }
                            sheetFailed = file == null || !SeparatorSheetPdf.share(context, file)
                        }
                    },
                )
                OsDivider()
                var labelsFailed by remember { mutableStateOf(false) }
                OsListRow(
                    title = stringResource(R.string.os_feature_camera_impl_asn_labels_row),
                    subtitle = if (labelsFailed) {
                        stringResource(R.string.os_feature_camera_impl_separator_sheet_failed)
                    } else {
                        stringResource(
                            R.string.os_feature_camera_impl_asn_labels_subtitle,
                            app.openscanner.core.domain.stack.SeparatorReader.asnLabel(state.nextAsnLabel),
                        )
                    },
                    onClick = {
                        val first = state.nextAsnLabel
                        scope.launch {
                            val file = withContext(Dispatchers.Default) {
                                runCatching { AsnLabelsPdf.write(context, first) }.getOrNull()
                            }
                            labelsFailed = file == null || !SeparatorSheetPdf.share(context, file)
                            if (!labelsFailed) {
                                viewModel.onAction(ScanningAction.AsnLabelsPrinted(AsnLabelsPdf.PER_SHEET))
                            }
                        }
                    },
                )
                // The second launcher icon (M1 1.13-01): drawn only inside the shell, which is what can switch it.
                val icon = app.openscanner.core.ui.LocalScanIconControl.current
                if (icon != null) {
                    OsDivider()
                    var iconOn by remember { mutableStateOf(icon.isEnabled()) }
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_camera_impl_scan_icon_title),
                        subtitle = stringResource(R.string.os_feature_camera_impl_scan_icon_subtitle),
                        checked = iconOn,
                        onCheckedChange = {
                            icon.setEnabled(it)
                            iconOn = it
                        },
                    )
                }
            }
        }
    }
}

/** A duration in seconds with a step down and up, the value between them: compact enough for a settings card. */
@Composable
private fun SecondsRow(
    title: String,
    millis: Int,
    range: IntRange,
    stepMillis: Int,
    onChange: (Int) -> Unit,
    subtitle: String? = null,
) {
    val seconds = stringResource(R.string.os_feature_camera_impl_seconds, millis / 1000f)
    OsListRow(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.semantics(mergeDescendants = true) { stateDescription = seconds },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_cd_shorter, title),
                    enabled = millis - stepMillis >= range.first,
                    onClick = { onChange(millis - stepMillis) },
                )
                Text(
                    text = seconds,
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    modifier = Modifier.widthIn(min = 40.dp),
                    textAlign = TextAlign.Center,
                )
                OsIconButton(
                    icon = OsIcons.Add,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_cd_longer, title),
                    enabled = millis + stepMillis <= range.last,
                    onClick = { onChange(millis + stepMillis) },
                )
            }
        },
    )
}
