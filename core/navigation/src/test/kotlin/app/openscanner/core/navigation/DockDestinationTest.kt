// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavKey
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The four stops, the orb between two of them, and which stop each screen belongs to (Milestone R, N2). */
class DockDestinationTest {
    @Test
    fun the_bar_draws_library_find_tools_and_settings_around_the_orb() {
        assertEquals(
            listOf(DockDestination.LIBRARY, DockDestination.FIND, DockDestination.TOOLS, DockDestination.SETTINGS),
            DockDestination.barStops,
        )
        assertEquals(
            listOf(LibraryRoute, SearchRoute, ToolsRoute, SettingsRoute),
            DockDestination.barStops.map { it.route },
        )
    }

    @Test
    fun the_top_level_keys_are_their_own_stops() {
        assertEquals(DockDestination.FIND, DockDestination.forRoute(SearchRoute))
        assertEquals(DockDestination.TOOLS, DockDestination.forRoute(ToolsRoute))
        assertEquals(DockDestination.SCAN, DockDestination.forRoute(CameraRoute()))
    }

    @Test
    fun find_sub_screens_belong_to_find_and_the_tools_to_tools() {
        assertEquals(DockDestination.FIND, TimelineRoute.dockSubStop())
        assertEquals(DockDestination.FIND, ShelfRoute.dockSubStop())
        assertEquals(DockDestination.FIND, SearchResultsRoute("invoice").dockSubStop())
        assertEquals(DockDestination.TOOLS, ImagesToPdfRoute().dockSubStop())
        assertEquals(DockDestination.TOOLS, PdfMergeRoute().dockSubStop())
        assertEquals(DockDestination.TOOLS, RuleLogRoute.dockSubStop())
    }

    @Test
    fun a_document_or_a_settings_section_has_no_stop_of_its_own() {
        assertNull(DocumentRoute("doc-1").dockSubStop())
        assertNull(SettingsSectionRoute("scanning").dockSubStop())
        assertNull(BackupRoute().dockSubStop())
    }

    @Test
    fun on_a_phone_a_find_sub_screen_does_not_take_the_dock() {
        assertNull(listOf<NavKey>(LibraryRoute, SearchRoute, TimelineRoute).dockDestination(wide = false))
        assertNull(listOf<NavKey>(LibraryRoute, ToolsRoute, ImagesToPdfRoute()).dockDestination(wide = false))
    }

    @Test
    fun on_a_wide_window_a_find_or_tool_sub_screen_keeps_its_stop_highlighted() {
        assertEquals(DockDestination.FIND, listOf<NavKey>(LibraryRoute, SearchRoute, TimelineRoute).dockDestination(wide = true))
        assertEquals(DockDestination.TOOLS, listOf<NavKey>(LibraryRoute, ToolsRoute, ImagesToPdfRoute()).dockDestination(wide = true))
    }
}
