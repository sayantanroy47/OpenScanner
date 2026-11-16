// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import kotlinx.coroutines.withTimeoutOrNull

/** What kind of pointer made a press: a mouse or trackpad, or a finger or stylus. */
enum class PointerKind { TOUCH, MOUSE }

/**
 * What a press became. A long press is a press held still for the long-press time. A drag is a press moved past touch slop. A press
 * that does neither, and is released, is a tap, which the element's own click handling owns.
 */
enum class PressGesture { LONG_PRESS, DRAG }

/** A press as the routing sees it: its pointer, what it became, whether Ctrl was held, and whether it is outside the element's area. */
data class PressState(
    val pointer: PointerKind,
    val gesture: PressGesture,
    val ctrl: Boolean,
    val outside: Boolean,
)

/** The pointer kind of a press. Only a mouse or trackpad counts as a mouse; every other pointer is touch-like. */
fun PointerType.pointerKind(): PointerKind = if (this == PointerType.Mouse) PointerKind.MOUSE else PointerKind.TOUCH

/**
 * Follows one press on an element (phase 4.5, FR-UX-014 gestures).
 *
 * [decide] is asked once, when the press becomes a long press or a drag, and returns whether the element takes it. If it does not, the
 * press is left alone and nothing else happens. If it does, each move goes to [onMove], which returns whether to keep taking the press:
 * a false ends the press early, and [onEnd] is then called with `cancelled = true`. When the pointer is lifted, [onEnd] is called with
 * `cancelled = false`. [onEnd] is called only for a press the element took.
 *
 * A move consumes its change, so the element's own gestures do not see it. [insideOf] says whether a point, in the element's
 * coordinates, is inside the area the press is routed against (for a page, the grid).
 */
suspend fun AwaitPointerEventScope.followPress(
    down: PointerInputChange,
    touchSlop: Float,
    longPressMillis: Long,
    insideOf: (Offset) -> Boolean,
    decide: (PressState) -> Boolean,
    onMove: (PressState, PointerInputChange) -> Boolean,
    onEnd: (cancelled: Boolean) -> Unit,
) {
    val pointer = down.type.pointerKind()
    var gesture: PressGesture? = null
    var last = down
    var ctrl = false
    while (true) {
        // Until the press is decided, wait for the long-press time: a pointer that stays still for it is a long press.
        val event: PointerEvent? = if (gesture == null) {
            val elapsed = last.uptimeMillis - down.uptimeMillis
            withTimeoutOrNull((longPressMillis - elapsed).coerceAtLeast(1L)) { awaitPointerEvent() }
        } else {
            awaitPointerEvent()
        }
        if (event == null) {
            if (!decide(PressState(pointer, PressGesture.LONG_PRESS, ctrl, outside = false))) return
            gesture = PressGesture.LONG_PRESS
            continue
        }
        val change = event.changes.firstOrNull { it.id == down.id } ?: run {
            if (gesture != null) onEnd(true)
            return
        }
        ctrl = event.keyboardModifiers.isCtrlPressed
        if (!change.pressed) {
            if (gesture != null) onEnd(false)
            return
        }
        last = change
        val outside = !insideOf(change.position)
        if (gesture == null) {
            // Within touch slop, a press is still only held; past it, the press is a drag.
            if ((change.position - down.position).getDistance() <= touchSlop) continue
            if (!decide(PressState(pointer, PressGesture.DRAG, ctrl, outside))) return
            gesture = PressGesture.DRAG
        }
        val active = gesture ?: return
        change.consume()
        if (!onMove(PressState(pointer, active, ctrl, outside), change)) {
            onEnd(true)
            return
        }
    }
}

/** What a press on a library card does (FR-UX-014, the card's gestures). */
enum class LibraryCardRoute {
    /** Chooses the card, as it always has. The card's own click handling does this; the drag routing does nothing. */
    SELECT,

    /** Drags every selected document out of the app, as one drag with a URI each. */
    DRAG_SELECTION,

    /** Drags this one document out of the app. */
    DRAG_DOCUMENT,

    /** Leaves the press to the list (a touch drag on an unselected card scrolls the list). */
    NONE,
}

/**
 * Routes a press on a library card.
 *
 * - A long press selects, for any pointer, so a touch long press on an unselected card never starts a drag.
 * - A mouse or trackpad press-and-drag needs no long press: it drags the card, or the whole selection when the card is selected.
 * - A touch drag starts a drag only on a card that is already selected, and it drags the selection.
 */
fun routeLibraryCard(pointer: PointerKind, gesture: PressGesture, selected: Boolean): LibraryCardRoute = when (gesture) {
    PressGesture.LONG_PRESS -> LibraryCardRoute.SELECT

    PressGesture.DRAG -> when {
        pointer == PointerKind.MOUSE && selected -> LibraryCardRoute.DRAG_SELECTION
        pointer == PointerKind.MOUSE -> LibraryCardRoute.DRAG_DOCUMENT
        selected -> LibraryCardRoute.DRAG_SELECTION
        else -> LibraryCardRoute.NONE
    }
}

/** What a press on a page thumbnail does (FR-UX-014, the page grid's gestures). */
enum class PageRoute {
    /** Moves the page within the document, as a long press and drag always has. */
    REORDER,

    /** Drags this page out of the app as its picture. */
    DRAG_OUT,

    /** Leaves the press alone (a touch drag without a long press scrolls the grid). */
    NONE,
}

/**
 * Routes a press on a page thumbnail.
 *
 * - A long press reorders, for either pointer, as it did before.
 * - A touch drag without a long press never drags out. It is left to the grid.
 * - A mouse drag reorders while it stays inside the grid; once it goes beyond the grid's bounds, or with Ctrl held, it drags the page out.
 */
fun routePage(pointer: PointerKind, gesture: PressGesture, outside: Boolean, ctrl: Boolean): PageRoute = when {
    gesture == PressGesture.LONG_PRESS -> PageRoute.REORDER
    pointer == PointerKind.TOUCH -> PageRoute.NONE
    ctrl || outside -> PageRoute.DRAG_OUT
    else -> PageRoute.REORDER
}
