// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsDangerButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.stack.Duplex
import app.openscanner.feature.camera.impl.facade.LensKind
import app.openscanner.feature.camera.impl.facade.LensOption

/**
 * Camera settings (Milestone R, R.10, the C1 call): the controls that used to be a row of chips, in three plain sections.
 *
 * Taking pages has Continuous, Hands-free (book modes only) and Shutter sound. Stacks of paper has Two sides, which merges
 * the Two sides and Backs chips into one choice, and Several documents. Framing has Grid, Level and Lens. Discard N pages
 * sits at the foot, and sends the session to Trash with Undo, as before.
 *
 * The rows scroll inside the sheet below its header, and the last row clears the navigation bar.
 */
@Composable
internal fun CameraSettingsSheet(
    state: CameraUiState,
    onAction: (CameraAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val session = state.session
    val mode = state.modes.firstOrNull { it.id == state.activeModeId }
    // A code reader takes no pages and a text grab keeps none, so the page controls are not offered for them.
    val takesPages = !state.readsBarcodes && mode?.createsDocument != false
    val activeTitle = modeTitle(state.activeModeId)
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_camera_impl_more_controls),
        subtitle = activeTitle,
        // The controls scroll on their own above a footer that stays put.
        scrollable = false,
    ) {
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
        ) {
            SectionLabel(stringResource(R.string.os_feature_camera_impl_group_taking_pages))
            if (takesPages) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_continuous),
                    subtitle = stringResource(R.string.os_feature_camera_impl_continuous_subtitle),
                    checked = state.continuous,
                    onCheckedChange = { onAction(CameraAction.ToggleContinuous) },
                )
            }
            if (takesPages) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_crop_check),
                    subtitle = stringResource(R.string.os_feature_camera_impl_crop_check_subtitle),
                    checked = state.checkCropAfterShot,
                    onCheckedChange = { onAction(CameraAction.ToggleCropCheck) },
                )
            }
            if (mode?.pageTurnCapture == true) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_camera_impl_hands_free),
                    subtitle = stringResource(R.string.os_feature_camera_impl_prompt_handsfree),
                    checked = state.handsFree,
                    onCheckedChange = { onAction(CameraAction.ToggleHandsFree) },
                )
            }
            OsSwitchRow(
                title = stringResource(R.string.os_feature_camera_impl_shutter_sound),
                subtitle = stringResource(R.string.os_feature_camera_impl_shutter_sound_subtitle),
                checked = session?.shutterSoundEnabled ?: true,
                onCheckedChange = { onAction(CameraAction.ToggleShutterSound) },
            )

            if (takesPages) {
                SectionLabel(stringResource(R.string.os_feature_camera_impl_group_stacks))
                SectionLabel(stringResource(R.string.os_feature_camera_impl_two_sides))
                val turned = state.duplexPhase != DuplexPhase.OFF
                val locked = state.duplexPhase == DuplexPhase.BACKS
                TwoSidesOption(
                    label = stringResource(R.string.os_feature_camera_impl_two_sides_one),
                    selected = !turned,
                    enabled = !locked,
                    onClick = { onAction(CameraAction.SetTwoSides(TwoSides.ONE_SIDE)) },
                )
                TwoSidesOption(
                    label = stringResource(R.string.os_feature_camera_impl_two_sides_stack),
                    selected = turned && state.backOrder == Duplex.BackOrder.REVERSED,
                    enabled = !locked,
                    onClick = { onAction(CameraAction.SetTwoSides(TwoSides.TURN_STACK)) },
                )
                TwoSidesOption(
                    label = stringResource(R.string.os_feature_camera_impl_two_sides_each),
                    selected = turned && state.backOrder == Duplex.BackOrder.SAME,
                    enabled = !locked,
                    onClick = { onAction(CameraAction.SetTwoSides(TwoSides.SHEET_BY_SHEET)) },
                )
                if (state.canSplit) {
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_camera_impl_several),
                        // What the switch does (DT2-019): each page becomes a document. The separator sheets are another setting.
                        subtitle = stringResource(R.string.os_feature_camera_impl_several_subtitle),
                        checked = state.multiDocument,
                        onCheckedChange = { onAction(CameraAction.ToggleMultiDocument) },
                    )
                }
            }

            SectionLabel(stringResource(R.string.os_feature_camera_impl_group_framing))
            OsSwitchRow(
                title = stringResource(R.string.os_feature_camera_impl_grid),
                checked = session?.gridVisible == true,
                onCheckedChange = { onAction(CameraAction.ToggleGrid) },
            )
            OsSwitchRow(
                title = stringResource(R.string.os_feature_camera_impl_level),
                // What the circle over the viewfinder means: it is not a button, and nothing else says what it shows (D2).
                subtitle = stringResource(R.string.os_feature_camera_impl_level_subtitle),
                checked = session?.levelVisible == true,
                onCheckedChange = { onAction(CameraAction.ToggleLevel) },
            )
            if (state.lenses.size > 1) {
                // The row says which lens is in use (A1b-015): a tap changes the lens and restarts the viewfinder, so the
                // person should not have to guess what they are leaving.
                OsListRow(
                    title = stringResource(R.string.os_feature_camera_impl_lens),
                    subtitle = lensLabel(state.lenses, state.activeLensId),
                    onClick = { onAction(CameraAction.NextLens) },
                )
            }

            if (state.addedCount > 0) {
                Spacer(Modifier.height(16.dp))
                val count = state.addedCount
                OsDangerButton(
                    text = pluralStringResource(R.plurals.os_feature_camera_impl_discard_count, count, count),
                    onClick = { onAction(CameraAction.Discard) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** The lens in use in a few words: its kind and its equivalent focal length, or its place in the list when unknown. */
@Composable
private fun lensLabel(lenses: List<LensOption>, activeId: String?): String {
    val index = lenses.indexOfFirst { it.id == activeId }
    val lens = lenses.getOrNull(index) ?: return stringResource(R.string.os_feature_camera_impl_lens_automatic)
    val mm = lens.equivalentMm?.let { kotlin.math.round(it).toInt() }
    return when {
        mm == null -> stringResource(R.string.os_feature_camera_impl_lens_numbered, index + 1, lenses.size)
        lens.kind == LensKind.ULTRA_WIDE -> stringResource(R.string.os_feature_camera_impl_lens_ultra_wide, mm)
        lens.kind == LensKind.TELEPHOTO -> stringResource(R.string.os_feature_camera_impl_lens_telephoto, mm)
        else -> stringResource(R.string.os_feature_camera_impl_lens_main, mm)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = OsTheme.colors.inkFaint,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

/** One of the three ways a stack is taken, as a radio choice at least 48dp tall. */
@Composable
private fun TwoSidesOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}
