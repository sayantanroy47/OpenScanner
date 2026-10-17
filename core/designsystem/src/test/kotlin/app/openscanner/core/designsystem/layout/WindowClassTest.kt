// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.layout

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The window classes are Material 3's breakpoints, and every layout number follows from them (FR-UX-008). */
class WindowClassTest {
    @Test
    fun width_breakpoints_are_compact_below_600_medium_below_840_and_expanded_from_840() {
        assertEquals(OsWindowClass.COMPACT, OsWindowClass.forWidth(411f))
        assertEquals(OsWindowClass.COMPACT, OsWindowClass.forWidth(599.9f))
        assertEquals(OsWindowClass.MEDIUM, OsWindowClass.forWidth(600f))
        assertEquals(OsWindowClass.MEDIUM, OsWindowClass.forWidth(700f))
        assertEquals(OsWindowClass.MEDIUM, OsWindowClass.forWidth(839.9f))
        assertEquals(OsWindowClass.EXPANDED, OsWindowClass.forWidth(840f))
        assertEquals(OsWindowClass.EXPANDED, OsWindowClass.forWidth(1280f))
    }

    @Test
    fun height_breakpoints_are_compact_below_480_medium_below_900_and_expanded_from_900() {
        assertEquals(OsWindowClass.COMPACT, OsWindowClass.forHeight(0f))
        assertEquals(OsWindowClass.COMPACT, OsWindowClass.forHeight(479.9f))
        assertEquals(OsWindowClass.MEDIUM, OsWindowClass.forHeight(480f))
        assertEquals(OsWindowClass.MEDIUM, OsWindowClass.forHeight(891f))
        assertEquals(OsWindowClass.EXPANDED, OsWindowClass.forHeight(900f))
        // The 1280x800 landscape window is expanded wide and medium tall.
        assertEquals(OsWindowClass.MEDIUM, OsWindowClass.forHeight(800f))
    }

    @Test
    fun a_compact_phone_has_no_content_cap_and_two_library_columns() {
        assertEquals(Dp.Infinity, OsWindowLayout.contentMaxWidth(OsWindowClass.COMPACT))
        assertEquals(2, OsWindowLayout.libraryColumns(OsWindowClass.COMPACT))
        assertFalse(OsWindowLayout.usesRail(OsWindowClass.COMPACT))
    }

    @Test
    fun wider_classes_cap_reading_columns_and_add_library_columns() {
        assertEquals(640.dp, OsWindowLayout.contentMaxWidth(OsWindowClass.MEDIUM))
        assertEquals(720.dp, OsWindowLayout.contentMaxWidth(OsWindowClass.EXPANDED))
        assertEquals(3, OsWindowLayout.libraryColumns(OsWindowClass.MEDIUM))
        assertEquals(4, OsWindowLayout.libraryColumns(OsWindowClass.EXPANDED))
    }

    @Test
    fun the_dock_becomes_a_rail_on_every_window_wider_than_a_phone() {
        assertTrue(OsWindowLayout.usesRail(OsWindowClass.MEDIUM))
        assertTrue(OsWindowLayout.usesRail(OsWindowClass.EXPANDED))
    }
}
