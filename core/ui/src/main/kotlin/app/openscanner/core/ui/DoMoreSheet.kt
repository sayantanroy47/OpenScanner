// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.osFocusRing
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme

/** A tool the "Do more" sheet can show (R.6, R.fixB2): the label's string resource and the icon its row and tile carry. */
interface DoMoreEntry {
    /** The label's string resource, owned by the module that contributes the tool. */
    val labelRes: Int

    /** The tool's icon. */
    val icon: ImageVector

    /**
     * Why the tool cannot be used on this document now, as a string resource, or null when it can (CROSS-V2). The sheet shows such a
     * tool as a row with the reason under its name, which does not open.
     */
    val unavailableReason: Int? get() = null
}

/**
 * The "Do more" sheet of a document (R.6, T2), shared by the document screen and the viewer: the first two likely tools as tiles
 * ([top]), the rest that apply as rows ([rest]), then "All tools" with the count of tools that work on this document, and Advanced
 * last ([advanced], which opens in place).
 *
 * Picking a tool calls [onPick] with it; "All tools" calls [onAllTools], which the caller navigates from. Generic over the tool so
 * this module does not depend on the navigation contract that defines it.
 */
@Composable
fun <T : DoMoreEntry> DoMoreSheet(
    top: List<T>,
    rest: List<T>,
    advanced: List<T>,
    documentTitle: String,
    onPick: (T) -> Unit,
    onAllTools: () -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_core_ui_do_more),
        subtitle = documentTitle,
    ) {
        var showAdvanced by rememberSaveable { mutableStateOf(false) }
        if (top.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                top.forEach { tool ->
                    DoMoreTile(tool = tool, modifier = Modifier.weight(1f), onClick = { onPick(tool) })
                }
            }
        }
        rest.forEach { tool ->
            val reason = tool.unavailableReason
            if (reason == null) {
                OsListRow(
                    title = stringResource(tool.labelRes),
                    leading = tool.icon,
                    onClick = { onPick(tool) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                // A tool that cannot be used here says why, and is not a button (CROSS-V2, A7b-017). The row keeps its 58 dp height, and
                // TalkBack reads its name and then "Not available: <reason>", once.
                val title = stringResource(tool.labelRes)
                val why = stringResource(reason)
                val spoken = stringResource(R.string.os_core_ui_tool_unavailable, why)
                OsListRow(
                    title = title,
                    subtitle = why,
                    leading = tool.icon,
                    // Not faded: the reason is the words the person needs, and faint text at 60 % fell below 4.5:1. The row is not a
                    // button, so it is not drawn as one; its reason line says why.
                    modifier = Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics { contentDescription = "$title. $spoken" },
                )
            }
        }
        // "All tools" counts the tools that work on this document, so a row shown only with its reason is not counted.
        val total = (top + rest + advanced).count { it.unavailableReason == null }
        OsListRow(
            title = stringResource(R.string.os_core_ui_all_tools),
            subtitle = pluralStringResource(R.plurals.os_core_ui_all_tools_count, total, total),
            leading = OsIcons.Grid,
            onClick = onAllTools,
            modifier = Modifier.fillMaxWidth(),
        )
        if (advanced.isNotEmpty()) {
            val expandedText = stringResource(R.string.os_core_ui_expanded)
            val collapsedText = stringResource(R.string.os_core_ui_collapsed)
            AdvancedRow(
                inside = advanced.map { stringResource(it.labelRes) },
                onClick = { showAdvanced = !showAdvanced },
                // TalkBack says whether the list is open, since the row itself does not change its words when it opens.
                modifier = Modifier.semantics { stateDescription = if (showAdvanced) expandedText else collapsedText },
            )
            if (showAdvanced) {
                advanced.forEach { tool ->
                    OsListRow(
                        title = stringResource(tool.labelRes),
                        leading = tool.icon,
                        onClick = { onPick(tool) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** One of the two top tiles: the tool's icon over its name, a whole tap target at least 48 dp tall. */
@Composable
private fun <T : DoMoreEntry> DoMoreTile(tool: T, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
            .osFocusRing(interaction, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Icon(
            imageVector = tool.icon,
            contentDescription = null,
            tint = OsTheme.colors.ink,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = stringResource(tool.labelRes),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

