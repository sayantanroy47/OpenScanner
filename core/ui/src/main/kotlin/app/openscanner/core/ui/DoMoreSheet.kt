// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme

/** A tool the "Do more" sheet can show (R.6, R.fixB2): the label's string resource and the icon its row and tile carry. */
interface DoMoreEntry {
    /** The label's string resource, owned by the module that contributes the tool. */
    val labelRes: Int

    /** The tool's icon. */
    val icon: ImageVector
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
            OsListRow(
                title = stringResource(tool.labelRes),
                leading = tool.icon,
                onClick = { onPick(tool) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val total = top.size + rest.size + advanced.size
        OsListRow(
            title = stringResource(R.string.os_core_ui_all_tools),
            subtitle = pluralStringResource(R.plurals.os_core_ui_all_tools_count, total, total),
            leading = OsIcons.Grid,
            onClick = onAllTools,
            modifier = Modifier.fillMaxWidth(),
        )
        if (advanced.isNotEmpty()) {
            AdvancedRow(
                inside = advanced.map { stringResource(it.labelRes) },
                onClick = { showAdvanced = !showAdvanced },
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
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .clickable(role = Role.Button, onClick = onClick)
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
