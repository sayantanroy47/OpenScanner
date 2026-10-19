// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.ui.input.pointer.PointerType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Which pointer and which gesture lead to select, reorder, drag-out or nothing (FR-UX-014). The routing is pure, so every combination is
 * checked here; the pointer-following loop that feeds it is exercised on the device.
 */
class PressGesturesTest {
    // --- Which pointer a press came from ---------------------------------------------------------------------

    @Test
    fun `a mouse or trackpad press is a mouse, and a finger or stylus press is touch`() {
        assertThat(PointerType.Mouse.pointerKind()).isEqualTo(PointerKind.MOUSE)
        assertThat(PointerType.Touch.pointerKind()).isEqualTo(PointerKind.TOUCH)
        assertThat(PointerType.Stylus.pointerKind()).isEqualTo(PointerKind.TOUCH)
        assertThat(PointerType.Eraser.pointerKind()).isEqualTo(PointerKind.TOUCH)
    }

    // --- Library cards ---------------------------------------------------------------------------------------

    @Test
    fun `a touch long press selects an unselected card, and never starts a drag`() {
        assertThat(routeLibraryCard(PointerKind.TOUCH, PressGesture.LONG_PRESS, selected = false))
            .isEqualTo(LibraryCardRoute.SELECT)
    }

    @Test
    fun `a touch long press on a selected card also selects, rather than dragging`() {
        assertThat(routeLibraryCard(PointerKind.TOUCH, PressGesture.LONG_PRESS, selected = true))
            .isEqualTo(LibraryCardRoute.SELECT)
    }

    @Test
    fun `a mouse long press selects, as it always has`() {
        assertThat(routeLibraryCard(PointerKind.MOUSE, PressGesture.LONG_PRESS, selected = false))
            .isEqualTo(LibraryCardRoute.SELECT)
        assertThat(routeLibraryCard(PointerKind.MOUSE, PressGesture.LONG_PRESS, selected = true))
            .isEqualTo(LibraryCardRoute.SELECT)
    }

    @Test
    fun `a mouse press-and-drag drags the card with no long press needed`() {
        assertThat(routeLibraryCard(PointerKind.MOUSE, PressGesture.DRAG, selected = false))
            .isEqualTo(LibraryCardRoute.DRAG_DOCUMENT)
    }

    @Test
    fun `a mouse press-and-drag on a selected card drags the whole selection`() {
        assertThat(routeLibraryCard(PointerKind.MOUSE, PressGesture.DRAG, selected = true))
            .isEqualTo(LibraryCardRoute.DRAG_SELECTION)
    }

    @Test
    fun `a touch drag on a selected card drags the selection`() {
        assertThat(routeLibraryCard(PointerKind.TOUCH, PressGesture.DRAG, selected = true))
            .isEqualTo(LibraryCardRoute.DRAG_SELECTION)
    }

    @Test
    fun `a touch drag on an unselected card is left to the list, which scrolls`() {
        assertThat(routeLibraryCard(PointerKind.TOUCH, PressGesture.DRAG, selected = false))
            .isEqualTo(LibraryCardRoute.NONE)
    }

    // --- Page thumbnails -------------------------------------------------------------------------------------

    @Test
    fun `a touch long press reorders a page, inside the grid or not`() {
        assertThat(routePage(PointerKind.TOUCH, PressGesture.LONG_PRESS, outside = false, ctrl = false)).isEqualTo(PageRoute.REORDER)
        assertThat(routePage(PointerKind.TOUCH, PressGesture.LONG_PRESS, outside = true, ctrl = true)).isEqualTo(PageRoute.REORDER)
    }

    @Test
    fun `a touch drag without a long press never drags a page out, even beyond the grid`() {
        assertThat(routePage(PointerKind.TOUCH, PressGesture.DRAG, outside = false, ctrl = false)).isEqualTo(PageRoute.NONE)
        assertThat(routePage(PointerKind.TOUCH, PressGesture.DRAG, outside = true, ctrl = false)).isEqualTo(PageRoute.NONE)
        assertThat(routePage(PointerKind.TOUCH, PressGesture.DRAG, outside = false, ctrl = true)).isEqualTo(PageRoute.NONE)
    }

    @Test
    fun `a mouse drag inside the grid reorders the page`() {
        assertThat(routePage(PointerKind.MOUSE, PressGesture.DRAG, outside = false, ctrl = false)).isEqualTo(PageRoute.REORDER)
    }

    @Test
    fun `a mouse drag beyond the grid drags the page out`() {
        assertThat(routePage(PointerKind.MOUSE, PressGesture.DRAG, outside = true, ctrl = false)).isEqualTo(PageRoute.DRAG_OUT)
    }

    @Test
    fun `a mouse drag with Ctrl held drags the page out, even inside the grid`() {
        assertThat(routePage(PointerKind.MOUSE, PressGesture.DRAG, outside = false, ctrl = true)).isEqualTo(PageRoute.DRAG_OUT)
    }

    @Test
    fun `a mouse long press still reorders, whatever the position or Ctrl`() {
        assertThat(routePage(PointerKind.MOUSE, PressGesture.LONG_PRESS, outside = true, ctrl = true)).isEqualTo(PageRoute.REORDER)
    }

    @Test
    fun `a touch press never drags a page out, whatever the gesture, place or Ctrl`() {
        for (gesture in PressGesture.values()) {
            for (outside in listOf(false, true)) {
                for (ctrl in listOf(false, true)) {
                    assertThat(routePage(PointerKind.TOUCH, gesture, outside, ctrl)).isNotEqualTo(PageRoute.DRAG_OUT)
                }
            }
        }
    }
}
