// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The routing both activities share (FR-UX-008): a shortcut goes to the claims, and Escape goes back only when there is
 * somewhere to go, so it never closes the app from a root screen.
 */
class ShortcutRouterTest {
    @Test
    fun a_claimed_shortcut_is_answered_by_its_claimant() {
        val router = ShortcutRouter(canGoBack = { true }, back = { error("not back") })
        var searched = 0
        router.dispatcher.register {
            if (it == OsShortcut.SEARCH) searched++
            it == OsShortcut.SEARCH
        }

        assertTrue(router.handle(OsShortcut.SEARCH))
        assertEquals(1, searched)
    }

    @Test
    fun an_unclaimed_shortcut_is_not_answered() {
        val router = ShortcutRouter(canGoBack = { true }, back = {})

        assertFalse(router.handle(OsShortcut.NEW_SCAN))
    }

    @Test
    fun escape_goes_back_when_there_is_somewhere_to_go() {
        var backs = 0
        val router = ShortcutRouter(canGoBack = { true }, back = { backs++ })

        assertTrue(router.handle(OsShortcut.BACK))
        assertEquals(1, backs)
    }

    @Test
    fun escape_on_a_root_screen_is_not_used_so_the_app_stays_open() {
        var backs = 0
        val router = ShortcutRouter(canGoBack = { false }, back = { backs++ })

        assertFalse(router.handle(OsShortcut.BACK))
        assertEquals(0, backs)
    }

    @Test
    fun undo_is_answered_when_no_text_field_has_focus() {
        val router = ShortcutRouter(canGoBack = { true }, back = {})
        var undone = 0
        router.dispatcher.register {
            if (it == OsShortcut.UNDO) undone++
            it == OsShortcut.UNDO
        }

        assertTrue(router.handle(OsShortcut.UNDO))
        assertEquals(1, undone)
    }

    @Test
    fun a_focused_text_field_keeps_undo_delete_and_escape() {
        var backs = 0
        val router = ShortcutRouter(canGoBack = { true }, back = { backs++ })
        var offered = 0
        router.dispatcher.register {
            offered++
            true
        }
        router.dispatcher.textFieldFocus.enter()

        assertFalse(router.handle(OsShortcut.UNDO))
        assertFalse(router.handle(OsShortcut.DELETE))
        assertFalse(router.handle(OsShortcut.BACK))
        assertEquals(0, offered)
        assertEquals(0, backs)
    }

    @Test
    fun a_focused_text_field_still_lets_the_navigation_chords_answer() {
        val router = ShortcutRouter(canGoBack = { true }, back = {})
        var searched = 0
        router.dispatcher.register {
            if (it == OsShortcut.SEARCH) searched++
            it == OsShortcut.SEARCH
        }
        router.dispatcher.textFieldFocus.enter()

        assertTrue(router.handle(OsShortcut.SEARCH))
        assertEquals(1, searched)
    }

    @Test
    fun undo_is_answered_again_once_the_field_lets_go() {
        val router = ShortcutRouter(canGoBack = { true }, back = {})
        var undone = 0
        router.dispatcher.register {
            if (it == OsShortcut.UNDO) undone++
            it == OsShortcut.UNDO
        }
        router.dispatcher.textFieldFocus.enter()
        router.dispatcher.textFieldFocus.enter()
        router.dispatcher.textFieldFocus.leave()

        assertFalse(router.handle(OsShortcut.UNDO))

        router.dispatcher.textFieldFocus.leave()

        assertTrue(router.handle(OsShortcut.UNDO))
        assertEquals(1, undone)
    }

    @Test
    fun escape_is_never_offered_to_the_claims() {
        val router = ShortcutRouter(canGoBack = { true }, back = {})
        var offered = 0
        router.dispatcher.register {
            offered++
            true
        }

        router.handle(OsShortcut.BACK)

        assertEquals(0, offered)
    }
}
