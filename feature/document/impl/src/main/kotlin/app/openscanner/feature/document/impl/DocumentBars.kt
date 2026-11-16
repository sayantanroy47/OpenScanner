// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * What the selection can do, from how many pages are selected (Milestone R D2). Each action that needs a count is offered only
 * when the count fits it: stitching joins two or more pieces, the ID photo takes one page, and removing glare combines two to four
 * shots of one print. Pure, so the rule is tested without the bar.
 */
internal data class SelectionActions(val count: Int) {
    /** Stitch pages: two or more pieces of a long page. */
    val stitch: Boolean get() = count >= 2

    /** ID photo: one page, made into a passport or ID photo. */
    val idPhoto: Boolean get() = count == 1

    /** Remove glare: two to four shots of one print (M1 1.20-01). */
    val glare: Boolean get() = count in GLARE_SHOTS

    companion object {
        /** How many shots of one print can be combined: two to four. */
        val GLARE_SHOTS: IntRange = 2..4
    }
}

/**
 * The header while pages are selected: leaving the selection, the count, and Select all. Delete is not here: it lives on the floating
 * bar, last, so it is always in reach.
 */
@Composable
internal fun SelectionTopRow(count: Int, onClear: () -> Unit, onSelectAll: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 10.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_clear_selection),
            onClick = onClear,
        )
        Text(
            text = pluralStringResource(R.plurals.os_feature_document_impl_selected_count, count, count),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_select_all),
            onClick = onSelectAll,
        )
    }
}

/**
 * The floating bar while pages are selected: Rotate, Move, Duplicate, More (Stitch, ID photo and Remove glare, as each fits the count)
 * and Delete last. Delete goes to Trash, and the view model offers the Undo once the pages are out of the document.
 */
@Composable
internal fun SelectionBar(
    state: DocumentUiState,
    glass: GlassState,
    onAction: (DocumentAction) -> Unit,
    onMakeIdPhoto: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.selectionMode) return
    val selectedIds = state.selected.toList()
    val actions = SelectionActions(selectedIds.size)
    val pageTitleFormat = stringResource(R.string.os_feature_document_impl_trash_page_title)
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DockTool(
                icon = OsIcons.Rotate,
                label = stringResource(R.string.os_feature_document_impl_rotate_pages),
                onClick = { onAction(DocumentAction.RotateSelected(90)) },
                modifier = Modifier.weight(1f),
            )
            DockTool(
                icon = OsIcons.Folder,
                label = stringResource(R.string.os_feature_document_impl_move_pages),
                onClick = { onAction(DocumentAction.ShowMove()) },
                modifier = Modifier.weight(1f),
            )
            DockTool(
                icon = OsIcons.Copy,
                label = stringResource(R.string.os_feature_document_impl_duplicate_pages),
                onClick = { onAction(DocumentAction.DuplicateSelected(selectedIds)) },
                modifier = Modifier.weight(1f),
            )
            OsMenuButton(contentDescription = stringResource(R.string.os_feature_document_impl_cd_more_pages)) {
                if (actions.stitch) {
                    OsMenuItem(
                        label = stringResource(
                            if (state.stitching) {
                                R.string.os_feature_document_impl_stitching
                            } else {
                                R.string.os_feature_document_impl_stitch_pages
                            },
                        ),
                        onClick = { onAction(DocumentAction.StitchSelected) },
                        enabled = !state.stitching,
                    )
                }
                if (actions.idPhoto) {
                    OsMenuItem(
                        label = stringResource(R.string.os_feature_document_impl_id_photo),
                        onClick = { onMakeIdPhoto(selectedIds.single().value) },
                    )
                }
                OsMenuItem(
                    label = stringResource(R.string.os_feature_document_impl_reset_pages),
                    onClick = { onAction(DocumentAction.ResetPages(selectedIds)) },
                )
                if (actions.glare) {
                    OsMenuItem(
                        label = stringResource(
                            if (state.fusing) {
                                R.string.os_feature_document_impl_removing_glare
                            } else {
                                R.string.os_feature_document_impl_remove_glare
                            },
                        ),
                        onClick = { onAction(DocumentAction.RemoveGlareSelected) },
                        enabled = !state.fusing,
                    )
                }
            }
            DockTool(
                icon = OsIcons.Delete,
                label = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete),
                onClick = { onAction(DocumentAction.DeleteSelected(pageTitleFormat)) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The floating bar over the pages: Share (the screen's one saffron action), Edit, Text (opens the Text tab of the sheet) and
 * Do more. Rename, Delete and the rest live in the top bar or its overflow, so each action has one home.
 */
@Composable
internal fun DocumentActionBar(
    glass: GlassState,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onText: () -> Unit,
    onDoMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_document_impl_action_share),
                onClick = onShare,
                icon = OsIcons.Share,
            )
            DockTool(
                icon = OsIcons.Edit,
                label = stringResource(R.string.os_feature_document_impl_action_edit),
                onClick = onEdit,
                modifier = Modifier.weight(1f),
            )
            DockTool(
                icon = OsIcons.Text,
                label = stringResource(R.string.os_feature_document_impl_action_text),
                onClick = onText,
                modifier = Modifier.weight(1f),
            )
            DockTool(
                icon = OsIcons.Sliders,
                label = stringResource(R.string.os_feature_document_impl_action_do_more),
                onClick = onDoMore,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** One tool on a floating bar: its icon over a short label, a 52 dp target, named for a screen reader by its label. */
@Composable
internal fun DockTool(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            // At least 52 dp, and taller when a large font needs it: a fixed height cut the label off at large text sizes.
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = OsTheme.colors.inkMuted, modifier = Modifier.size(21.dp))
        // Two lines at most, then cut with an ellipsis: a label that does not fit one line (a large font) wraps instead of losing its end.
        Text(
            text = label,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
