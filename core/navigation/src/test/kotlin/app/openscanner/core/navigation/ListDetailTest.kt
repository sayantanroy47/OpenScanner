// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which entry the dock highlights, and where a list opens its detail (FR-UX-008, FR-VWR-011). */
class ListDetailTest {
    private val library = LibraryRoute
    private val settings = SettingsRoute
    private val document = DocumentRoute("doc-1")
    private val otherDocument = DocumentRoute("doc-2")
    private val section = SettingsSectionRoute("scanning")

    @Test
    fun the_document_and_the_settings_section_are_detail_routes_and_the_lists_are_not() {
        assertTrue(document.isDetailRoute())
        assertTrue(section.isDetailRoute())
        // A Settings room opens beside the rooms' tiles, as a section did (R.13).
        assertTrue(SettingsGroupRoute("SCANNING").isDetailRoute())
        assertFalse(SettingsSearchRoute().isDetailRoute())
        assertFalse(library.isDetailRoute())
        assertFalse(settings.isDetailRoute())
        assertFalse(CameraRoute().isDetailRoute())
    }

    @Test
    fun on_a_phone_only_the_top_entry_decides_the_dock() {
        assertEquals(DockDestination.LIBRARY, listOf<NavKey>(library).dockDestination(wide = false))
        assertNull(listOf<NavKey>(library, document).dockDestination(wide = false))
        // A bare camera on top is the Scan destination, on either window; a camera opened in a mode is not a dock destination.
        assertEquals(DockDestination.SCAN, listOf<NavKey>(library, CameraRoute()).dockDestination(wide = false))
        assertNull(listOf<NavKey>(library, CameraRoute(modeId = "receipt")).dockDestination(wide = false))
    }

    @Test
    fun on_a_wide_window_a_document_keeps_the_library_highlighted() {
        assertEquals(DockDestination.LIBRARY, listOf<NavKey>(library, document).dockDestination(wide = true))
    }

    @Test
    fun on_a_wide_window_a_section_keeps_settings_highlighted() {
        assertEquals(DockDestination.SETTINGS, listOf<NavKey>(settings, section).dockDestination(wide = true))
    }

    @Test
    fun a_camera_opened_in_a_mode_or_a_sheet_on_top_of_a_wide_list_has_no_dock_destination() {
        assertNull(listOf<NavKey>(library, CameraRoute(modeId = "receipt")).dockDestination(wide = true))
        assertNull(listOf<NavKey>(library, document, ShareRoute("doc-1")).dockDestination(wide = true))
    }

    @Test
    fun a_stack_of_several_details_still_belongs_to_its_list() {
        assertEquals(DockDestination.LIBRARY, listOf<NavKey>(library, document, document).dockDestination(wide = true))
    }

    @Test
    fun a_bare_camera_is_the_scan_destination_on_either_window() {
        assertEquals(DockDestination.SCAN, listOf<NavKey>(CameraRoute()).dockDestination(wide = false))
        assertEquals(DockDestination.SCAN, listOf<NavKey>(library, CameraRoute()).dockDestination(wide = true))
    }

    @Test
    fun an_empty_stack_has_no_dock_destination() {
        assertNull(emptyList<NavKey>().dockDestination(wide = true))
        assertNull(emptyList<NavKey>().dockDestination(wide = false))
    }

    @Test
    fun opening_a_detail_from_a_list_pushes_it() {
        val stack = backStackOf(library)
        val navigator = AppNavigatorImpl().apply { attach(stack) }

        navigator.openDetail(document)

        assertEquals(listOf<NavKey>(library, document), stack.toList())
    }

    @Test
    fun opening_another_detail_replaces_the_one_on_top_so_back_returns_to_the_list() {
        val stack = backStackOf(library, document)
        val navigator = AppNavigatorImpl().apply { attach(stack) }

        navigator.openDetail(otherDocument)

        assertEquals(listOf<NavKey>(library, otherDocument), stack.toList())
    }

    @Test
    fun opening_a_section_over_a_document_pushes_it_rather_than_replacing_the_document() {
        val stack = backStackOf(settings, document)
        val navigator = AppNavigatorImpl().apply { attach(stack) }

        navigator.openDetail(section)

        assertEquals(listOf<NavKey>(settings, document, section), stack.toList())
    }

    @Test
    fun back_from_a_detail_returns_to_the_list() {
        val stack: NavBackStack<NavKey> = backStackOf(library, document)
        val navigator = AppNavigatorImpl().apply { attach(stack) }

        assertTrue(navigator.back())

        assertEquals(listOf<NavKey>(library), stack.toList())
        assertFalse(navigator.back())
    }
}
