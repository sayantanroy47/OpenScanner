// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.R
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.GlassTokens
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/**
 * The anchored menu an overflow button opens (Milestone R, phase R.1): the Library's menu, a row's "More", a
 * document's overflow.
 *
 * A glass card under its anchor: the frosted glass tint over paper (a menu is a popup in its own window, so there is
 * nothing behind it to blur), the glass rim, 18 dp corners and the floating shadow. Its content is a column of
 * [OsMenuItem]s and [OsMenuDivider]s:
 *
 * ```
 * OsMenu(expanded = open, onDismiss = { open = false }) {
 *     OsMenuItem(stringResource(R.string.select), onClick = onSelect, icon = OsIcons.Check)
 *     OsMenuItem(stringResource(R.string.trash), onClick = onTrash, icon = OsIcons.Delete, trailing = "3")
 *     OsMenuDivider()
 *     OsMenuItem(stringResource(R.string.delete_folder), onClick = onDelete, danger = true)
 * }
 * ```
 *
 * Choosing an item closes the menu first and then runs the item, so a caller never has to remember to.
 * Place it in the same `Box` as its anchor, as with any dropdown; [OsMenuButton] does both in one call.
 */
@Composable
fun OsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val spec = OsTheme.spec
    val glass = remember(spec.colors, spec.dark) { GlassTokens.forTier(GlassTier.FROSTED, spec.colors, spec.dark) }
    val fill = glass.tint.copy(alpha = glass.tintAlpha).compositeOver(spec.colors.paper)
    val dismiss by rememberUpdatedState(onDismiss)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier.widthIn(min = MENU_MIN_WIDTH),
        offset = offset,
        shape = RoundedCornerShape(MENU_CORNER),
        containerColor = fill,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, glass.rim),
    ) {
        CompositionLocalProvider(LocalOsMenuDismiss provides { dismiss() }) {
            content()
        }
    }
}

/**
 * One choice in an [OsMenu]: an optional Fold [icon] at the start, the [label], and an optional [trailing] figure at
 * the end in tabular faint ink (a count such as Trash's "3", or a shortcut). [danger] draws the label and icon in the
 * error colour, for the one destructive choice a menu may hold; put it last, after an [OsMenuDivider].
 *
 * At least 48 dp tall, the whole row is the target, and TalkBack hears it as a button with its label.
 */
@Composable
fun OsMenuItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailing: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = OsTheme.colors
    val dismiss = LocalOsMenuDismiss.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = when {
        !enabled -> colors.inkFaint
        danger -> colors.error
        else -> colors.ink
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .osHoverTint(hovered)
            .osPressTint(interaction)
            .osPointer(interaction, enabled)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    dismiss()
                    onClick()
                },
            )
            .padding(horizontal = OsSpacing.md, vertical = OsSpacing.sm)
            .osFocusRing(interaction, RoundedCornerShape(OsTheme.shape.chip)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            OsIcon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(OsSpacing.sm))
        }
        Text(
            text = label,
            color = tint,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Spacer(Modifier.width(OsSpacing.md))
            Text(
                text = trailing,
                color = colors.inkFaint,
                style = MaterialTheme.typography.labelMedium.tabular(),
            )
        }
    }
}

/** A hairline between groups of an [OsMenu]'s items, inset like the board's menu rule. */
@Composable
fun OsMenuDivider(modifier: Modifier = Modifier) {
    OsDivider(modifier.padding(vertical = OsSpacing.xxs))
}

/**
 * An overflow button that owns its menu: the Fold "more" icon (or [icon]) as a 48 dp [OsIconButton], and an [OsMenu]
 * anchored under it. The open state lives here, so a screen only lists the items.
 *
 * @param contentDescription what TalkBack calls the button; "More" by default. A screen with two menus names them
 *   ("Library menu").
 */
@Composable
fun OsMenuButton(
    modifier: Modifier = Modifier,
    contentDescription: String = stringResource(R.string.os_core_designsystem_menu_more),
    icon: ImageVector = OsIcons.More,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OsIconButton(icon = icon, contentDescription = contentDescription, onClick = { open = true }, selected = open)
        OsMenu(expanded = open, onDismiss = { open = false }, content = content)
    }
}

/** How an [OsMenuItem] closes its menu before it acts. Outside an [OsMenu] it does nothing. */
private val LocalOsMenuDismiss = staticCompositionLocalOf<() -> Unit> { {} }

/** Wide enough for "Show as a list" at 100 % without wrapping, narrow enough to sit under a title bar button. */
private val MENU_MIN_WIDTH = 200.dp

private val MENU_CORNER = 18.dp
