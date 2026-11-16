// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * More modes (Milestone R, R.10, the C1 call): every mode the carousel does not hold, grouped, each with a short line.
 *
 * A tap chooses the mode. Holding a tile puts it on the carousel in place of the least used mode there, and says so to
 * TalkBack as a custom action. The line under the title is "Hold a mode to put it on the carousel" until the first pin,
 * which is the one-time hint for a mode that moved off the carousel.
 */
@Composable
internal fun MoreModesSheet(
    state: CameraUiState,
    onPick: (String) -> Unit,
    onPin: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val offCarousel = state.modes.map { it.id }.filter { it !in state.pinnedModeIds }
    val groups = CameraModeGroups.grouped(offCarousel)
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_camera_impl_more_modes),
        subtitle = if (state.pinHintSeen) null else stringResource(R.string.os_feature_camera_impl_more_modes_hint),
    ) {
        groups.forEach { (group, ids) ->
            if (ids.isNotEmpty()) {
                Text(
                    text = groupTitle(group),
                    style = MaterialTheme.typography.labelLarge,
                    color = OsTheme.colors.inkFaint,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
                ids.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { id ->
                            ModeTile(
                                modeId = id,
                                selected = id == state.activeModeId,
                                onPick = { onPick(id) },
                                onPin = { onPin(id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** One mode in More modes: its title, and its short line. At least 48dp tall; a tap chooses, a hold pins. */
@Composable
private fun ModeTile(
    modeId: String,
    selected: Boolean,
    onPick: () -> Unit,
    onPin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = modeTitle(modeId)
    val line = modeLine(modeId)
    val pinLabel = stringResource(R.string.os_feature_camera_impl_pin_mode, title)
    val shape = RoundedCornerShape(OsTheme.shape.card)
    Column(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .border(1.dp, OsTheme.colors.rim, shape)
            .combinedClickable(
                role = Role.Button,
                onClick = onPick,
                onLongClickLabel = pinLabel,
                onLongClick = onPin,
            )
            .semantics {
                this.selected = selected
                customActions = listOf(
                    CustomAccessibilityAction(label = pinLabel) {
                        onPin()
                        true
                    },
                )
            }
            .padding(12.dp),
    ) {
        Text(
            text = title,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
        )
        if (line != null) {
            Text(
                text = line,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun groupTitle(group: ModeGroup): String = stringResource(
    when (group) {
        ModeGroup.PAPER -> R.string.os_feature_camera_impl_group_paper
        ModeGroup.CARDS_AND_IDS -> R.string.os_feature_camera_impl_group_cards
        ModeGroup.TEXT_AND_CODES -> R.string.os_feature_camera_impl_group_text
        ModeGroup.SPECIAL -> R.string.os_feature_camera_impl_group_special
    },
)
