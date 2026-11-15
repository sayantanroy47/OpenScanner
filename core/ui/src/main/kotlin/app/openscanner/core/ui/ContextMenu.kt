// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlin.math.roundToInt

/*
 * The right-click menu (FR-UX-008: a mouse or trackpad on ChromeOS and DeX). A secondary press opens a menu at the
 * pointer, and a touch screen never sends one, so a phone never sees this.
 */

/** One entry of a context menu: its label and what it does. */
data class OsContextItem(
    val label: String,
    val onClick: () -> Unit,
)

/**
 * Calls [onOpen] with the pointer's position when a mouse's secondary button is pressed over this area. The press is
 * consumed, so a row under the pointer does not also act on it.
 */
@Composable
fun Modifier.onSecondaryClick(onOpen: (Offset) -> Unit): Modifier {
    val current = rememberUpdatedState(onOpen)
    return pointerInput(Unit) {
        awaitSecondaryPress { position -> current.value(position) }
    }
}

/**
 * The menu for one anchor. [offset] is where the pointer was, relative to the layout the menu is placed in; it is shown
 * while [offset] is not null, and dismissed by a tap outside it or by choosing an item.
 */
@Composable
fun OsContextMenu(
    offset: Offset?,
    onDismiss: () -> Unit,
    items: List<OsContextItem>,
) {
    if (offset == null) return
    // A menu opens below its anchor, and its offset is counted from the anchor's bottom: anchored on the whole card, a right-click
    // at the card's top opened the menu a card's height below the pointer (R02-010). The anchor is a point at the pointer instead.
    Box(Modifier.offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }.size(0.dp)) {
        ContextMenuAt(onDismiss = onDismiss, items = items)
    }
}

@Composable
private fun ContextMenuAt(onDismiss: () -> Unit, items: List<OsContextItem>) {
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        offset = DpOffset.Zero,
        containerColor = OsTheme.colors.paper,
    ) {
        items.forEach { item ->
            DropdownMenuItem(
                text = { Text(item.label, color = OsTheme.colors.ink) },
                onClick = {
                    onDismiss()
                    item.onClick()
                },
            )
        }
    }
}

/**
 * A convenience for an anchor that owns its own menu: the area, the open state and the menu, in one place. [items] is
 * read on each composition, so a row can offer different things as its state changes.
 */
@Composable
fun OsContextMenuArea(
    modifier: Modifier = Modifier,
    items: () -> List<OsContextItem>,
    content: @Composable () -> Unit,
) {
    var at by remember { mutableStateOf<Offset?>(null) }
    Box(modifier.onSecondaryClick { at = it }) {
        content()
        OsContextMenu(offset = at, onDismiss = { at = null }, items = items())
    }
}

/** Waits for each secondary-button press in this area and reports where it was. */
private suspend fun PointerInputScope.awaitSecondaryPress(onPress: (Offset) -> Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                val change = event.changes.first()
                onPress(change.position)
                change.consume()
            }
        }
    }
}
