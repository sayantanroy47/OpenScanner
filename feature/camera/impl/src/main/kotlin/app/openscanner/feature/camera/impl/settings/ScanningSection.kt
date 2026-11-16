// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.openscanner.core.designsystem.component.OsMenu
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.FilterIds
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import app.openscanner.feature.camera.impl.R

/**
 * Settings → Scanning (M1 task 1.2-07, FR-CAP-003, FR-CAP-011).
 *
 * Contributed by `feature:camera:impl`, which is the module that owns the behaviour these rows control: the
 * capture pipeline reads `ScanningSettings`, so the section and its reader live together and neither `app` nor
 * `core:ui` names either.
 *
 * ## Every row has a reader
 *
 * A settings row that writes a value nothing reads is a worse lie than a missing row, because it looks like it worked.
 * So every row drawn here is read: **Torch memory** by the camera, which lights the torch on start when `rememberTorch` and
 * `lastTorchOn` are set (A1c-016); the **default filter** by the camera, for the pages Document mode takes (A1c-017); and
 * **Notice codes** by Document mode's frame analysis (G-003). The continuation window and the default capture mode had no
 * reader and are gone (A1c-015, A1c-017).
 *
 * The board's **Page size** row ("Match the paper") is absent, and it belongs to the export presets rather than to
 * capture — Phase 11.
 *
 * ## Two pages (R.13b)
 *
 * The room page draws the everyday rows in [Content]. The expert rows (the timing windows, the evidence stamp, barcode
 * history and the launcher icon) are [SettingEntry.advanced] and draw in [AdvancedContent], on the room's Advanced page.
 */
class ScanningSection(
    /** Opens Sheets and labels, where the separator sheet and the numbered labels print (R.13). */
    private val onOpenSheets: () -> Unit = {},
) : SettingsSection {
    override val id: String = "scanning"

    /** After Appearance (10) and before Privacy (210): the board puts it second, after Appearance. */
    override val order: Int = 100

    /** The first room of Settings (R.13): camera behaviour and text recognition. */
    override val group: SettingsGroup = SettingsGroup.SCANNING

    override val searchKeywords: List<String> = listOf(
        "scanning", "capture", "auto", "shutter", "sound", "torch", "camera", "filter", "codes",
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_camera_impl_scanning_title)

    /** The rows search finds (R.13). The timing, evidence, barcode and icon rows are expert controls on the Advanced page; the Sheets link leads to its own screen. */
    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "scanning.auto_capture",
            title = stringResource(R.string.os_feature_camera_impl_auto_capture_title),
            keywords = listOf("capture", "steady", "sharp", "automatic", "camera"),
        ),
        SettingEntry(
            id = "scanning.shutter_sound",
            title = stringResource(R.string.os_feature_camera_impl_shutter_sound_title),
            keywords = listOf("sound", "silent", "mute", "click"),
        ),
        SettingEntry(
            id = "scanning.auto_capture_window",
            title = stringResource(R.string.os_feature_camera_impl_auto_capture_window_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("timing", "seconds", "steady"),
            advanced = true,
        ),
        SettingEntry(
            id = "scanning.hands_free",
            title = stringResource(R.string.os_feature_camera_impl_hands_free_interval_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("book", "wait", "timer", "pages"),
            advanced = true,
        ),
        SettingEntry(
            id = "scanning.torch_memory",
            title = stringResource(R.string.os_feature_camera_impl_torch_memory_title),
            keywords = listOf("torch", "flash", "light", "remember"),
        ),
        SettingEntry(
            id = "scanning.default_filter",
            title = stringResource(R.string.os_feature_camera_impl_default_filter_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("filter", "colour", "black and white", "gray", "document"),
        ),
        SettingEntry(
            id = "scanning.notice_codes",
            title = stringResource(R.string.os_feature_camera_impl_notice_codes_title),
            keywords = listOf("qr", "barcode", "link", "wi-fi", "codes"),
        ),
        SettingEntry(
            id = "scanning.crop_check",
            title = stringResource(R.string.os_feature_camera_impl_crop_check),
            keywords = listOf("crop", "corners", "edges", "straight", "review"),
        ),
        SettingEntry(
            id = "scanning.continuous",
            title = stringResource(R.string.os_feature_camera_impl_continuous_title),
            keywords = listOf("stack", "many pages", "continuous"),
        ),
        SettingEntry(
            id = "scanning.split_separators",
            title = stringResource(R.string.os_feature_camera_impl_split_title_setting),
            keywords = listOf("stack", "separator", "sheet", "split"),
        ),
        SettingEntry(
            id = "scanning.drop_blank",
            title = stringResource(R.string.os_feature_camera_impl_drop_blank_title),
            keywords = listOf("blank", "empty", "back"),
        ),
        SettingEntry(
            id = "scanning.evidence_stamp",
            title = stringResource(R.string.os_feature_camera_impl_evidence_stamp_title),
            keywords = listOf("evidence", "stamp", "legal", "dated"),
            advanced = true,
        ),
        SettingEntry(
            id = "scanning.barcode_history",
            title = stringResource(R.string.os_feature_camera_impl_barcode_history_title),
            keywords = listOf("qr", "barcode", "history", "codes"),
            advanced = true,
        ),
        SettingEntry(
            id = "scanning.sheets",
            title = stringResource(R.string.os_feature_camera_impl_sheets_title),
            kind = SettingKind.LINK,
            keywords = listOf("separator", "labels", "print", "numbered", "asn", "sheet"),
        ),
        SettingEntry(
            id = "scanning.scan_icon",
            title = stringResource(R.string.os_feature_camera_impl_scan_icon_title),
            keywords = listOf("launcher", "shortcut", "home screen", "icon"),
            advanced = true,
        ),
    )

    /** Whether auto-capture is on, read from the same store the rows write (never a copy). */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<ScanningViewModel>(key = "scanning")
        val state by viewModel.state.collectAsStateWithLifecycle()
        return stringResource(
            if (state.autoCapture) R.string.os_feature_camera_impl_summary_auto_on else R.string.os_feature_camera_impl_summary_auto_off,
        )
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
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
                    modifier = Modifier.settingsRowHighlight("scanning.auto_capture", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_shutter_sound_title),
                    // The board's own subtitle, and the honest one: the app cannot know the region, so this row
                    // cannot promise the sound is off everywhere. 1.4-12 enforces the legal floor over it.
                    subtitle = stringResource(R.string.os_feature_camera_impl_shutter_sound_subtitle),
                    checked = state.shutterSound,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetShutterSound(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.shutter_sound", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_torch_memory_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_torch_memory_subtitle),
                    checked = state.rememberTorch,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetRememberTorch(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.torch_memory", highlightEntryId),
                )
                OsDivider()
                DefaultFilterRow(
                    filterId = state.defaultFilterId,
                    onChoose = { viewModel.onAction(ScanningAction.SetDefaultFilter(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.default_filter", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_notice_codes_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_notice_codes_subtitle),
                    checked = state.noticeCodes,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetNoticeCodes(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.notice_codes", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_crop_check),
                    subtitle = stringResource(R.string.os_feature_camera_impl_crop_check_subtitle),
                    checked = state.checkCropAfterShot,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetCheckCrop(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.crop_check", highlightEntryId),
                )
                // Stacks (M1 1.16): continuous capture, cutting at separator sheets, and dropping blank backs.
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_continuous_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_continuous_subtitle),
                    checked = state.continuousMode,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetContinuousMode(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.continuous", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_split_title_setting),
                    subtitle = stringResource(R.string.os_feature_camera_impl_split_subtitle),
                    checked = state.splitAtSeparators,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetSplitAtSeparators(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.split_separators", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_drop_blank_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_drop_blank_subtitle),
                    checked = state.dropBlankBacks,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetDropBlankBacks(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.drop_blank", highlightEntryId),
                )
                // The separator sheet and the numbered labels print from their own screen (R.13): this row only links to it.
                OsDivider()
                OsListRow(
                    title = stringResource(R.string.os_feature_camera_impl_sheets_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_sheets_subtitle),
                    trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = onOpenSheets,
                    modifier = Modifier.settingsRowHighlight("scanning.sheets", highlightEntryId),
                )
            }
        }
    }

    /**
     * The expert rows (R.13b): the timing windows, the evidence stamp, barcode history and the launcher icon. Drawn on the
     * room's Advanced page, and each row lights when a search result names its entry.
     */
    @Composable
    override fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<ScanningViewModel>(key = "scanning")
        val state by viewModel.state.collectAsStateWithLifecycle()

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_camera_impl_scanning_title),
                art = PaperCutArt.CAMERA,
            ) {
                // Both windows have readers: the countdown ring and auto-capture read the first, the hands-free timer the second.
                // Half-second steps, so the 1.5 s default (A1-011) is one of the values the row can come back to.
                SecondsRow(
                    entryId = "scanning.auto_capture_window",
                    highlightEntryId = highlightEntryId,
                    title = stringResource(R.string.os_feature_camera_impl_auto_capture_window_title),
                    millis = state.autoCaptureMillis,
                    range = ScanningSettings.AUTO_CAPTURE_RANGE,
                    stepMillis = 500,
                    onChange = { viewModel.onAction(ScanningAction.SetAutoCaptureMillis(it)) },
                )
                OsDivider()
                SecondsRow(
                    entryId = "scanning.hands_free",
                    highlightEntryId = highlightEntryId,
                    title = stringResource(R.string.os_feature_camera_impl_hands_free_interval_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_hands_free_interval_subtitle),
                    millis = state.handsFreeIntervalMillis,
                    range = ScanningSettings.HANDS_FREE_RANGE,
                    stepMillis = 1000,
                    onChange = { viewModel.onAction(ScanningAction.SetHandsFreeIntervalMillis(it)) },
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_evidence_stamp_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_evidence_stamp_subtitle),
                    checked = state.evidenceStamp,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetEvidenceStamp(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.evidence_stamp", highlightEntryId),
                )
                OsDivider()
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_barcode_history_title),
                    subtitle = stringResource(R.string.os_feature_camera_impl_barcode_history_subtitle),
                    checked = state.barcodeHistory,
                    onCheckedChange = { viewModel.onAction(ScanningAction.SetBarcodeHistory(it)) },
                    modifier = Modifier.settingsRowHighlight("scanning.barcode_history", highlightEntryId),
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
                        modifier = Modifier.settingsRowHighlight("scanning.scan_icon", highlightEntryId),
                    )
                }
            }
        }
    }
}

/** The filters a Document-mode page can start on, in the order the menu lists them (A1c-017). */
private val DEFAULT_FILTERS = listOf(
    FilterIds.AUTO,
    FilterIds.ORIGINAL,
    FilterIds.MAGIC_COLOR,
    FilterIds.GRAYSCALE,
    FilterIds.BLACK_AND_WHITE,
    FilterIds.LIGHTEN,
    FilterIds.ECO,
)

/** The name a filter is shown by; an id this build does not list reads as Auto, which is what the camera then uses. */
@Composable
private fun filterName(filterId: String): String = stringResource(
    when (filterId) {
        FilterIds.ORIGINAL -> R.string.os_feature_camera_impl_filter_original
        FilterIds.MAGIC_COLOR -> R.string.os_feature_camera_impl_filter_magic_color
        FilterIds.GRAYSCALE -> R.string.os_feature_camera_impl_filter_grayscale
        FilterIds.BLACK_AND_WHITE -> R.string.os_feature_camera_impl_filter_bw
        FilterIds.LIGHTEN -> R.string.os_feature_camera_impl_filter_lighten
        FilterIds.ECO -> R.string.os_feature_camera_impl_filter_eco
        else -> R.string.os_feature_camera_impl_filter_auto
    },
)

/** The default filter (A1c-017): the row says the filter in use, and a tap lists the others. */
@Composable
private fun DefaultFilterRow(filterId: String, onChoose: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val current = filterName(filterId)
    Box(modifier) {
        OsListRow(
            title = stringResource(R.string.os_feature_camera_impl_default_filter_title),
            subtitle = stringResource(R.string.os_feature_camera_impl_default_filter_subtitle, current),
            trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { open = true },
            modifier = Modifier.semantics(mergeDescendants = true) { stateDescription = current },
        )
        OsMenu(expanded = open, onDismiss = { open = false }) {
            DEFAULT_FILTERS.forEach { id ->
                OsMenuItem(
                    label = filterName(id),
                    onClick = { onChoose(id) },
                    icon = if (id == filterId || (id == FilterIds.AUTO && filterId !in DEFAULT_FILTERS)) OsIcons.Check else null,
                )
            }
        }
    }
}

/** A duration in seconds with a step down and up, the value between them: compact enough for a settings card. */
@Composable
private fun SecondsRow(
    entryId: String,
    highlightEntryId: String?,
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
        modifier = Modifier
            .settingsRowHighlight(entryId, highlightEntryId)
            .semantics(mergeDescendants = true) { stateDescription = seconds },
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
