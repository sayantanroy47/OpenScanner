// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.keyboard

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A shortcut goes to the newest screen that claims it, and falls through a screen that does not (FR-UX-008). */
class ShortcutDispatcherTest {
    @Test
    fun the_newest_claimant_gets_the_shortcut_first() {
        val dispatcher = ShortcutDispatcher()
        val seen = mutableListOf<String>()
        dispatcher.register {
            seen += "library"
            true
        }
        dispatcher.register {
            seen += "sheet"
            true
        }

        assertTrue(dispatcher.dispatch(OsShortcut.DELETE))
        assertEquals(listOf("sheet"), seen)
    }

    @Test
    fun a_handler_that_declines_lets_the_shortcut_fall_through() {
        val dispatcher = ShortcutDispatcher()
        val seen = mutableListOf<String>()
        dispatcher.register {
            seen += "library"
            true
        }
        dispatcher.register {
            seen += "empty-list"
            false
        }

        assertTrue(dispatcher.dispatch(OsShortcut.DELETE))
        assertEquals(listOf("empty-list", "library"), seen)
    }

    @Test
    fun nobody_claiming_it_means_the_key_is_not_used() {
        val dispatcher = ShortcutDispatcher()
        dispatcher.register { false }

        assertFalse(dispatcher.dispatch(OsShortcut.DELETE))
    }

    @Test
    fun a_removed_claimant_no_longer_receives_shortcuts() {
        val dispatcher = ShortcutDispatcher()
        var calls = 0
        val remove = dispatcher.register {
            calls++
            true
        }

        remove()

        assertFalse(dispatcher.dispatch(OsShortcut.SEARCH))
        assertEquals(0, calls)
    }

    @Test
    fun a_handler_that_leaves_its_screen_while_it_runs_does_not_break_the_walk() {
        // A handler that unregisters itself (and a newer one) mid-dispatch: the walk works on a copy, so it does not throw.
        val dispatcher = ShortcutDispatcher()
        val seen = mutableListOf<String>()
        lateinit var removeOlder: () -> Unit
        lateinit var removeNewer: () -> Unit
        removeOlder = dispatcher.register {
            seen += "older"
            true
        }
        removeNewer = dispatcher.register {
            seen += "newer"
            removeNewer()
            false
        }

        assertTrue(dispatcher.dispatch(OsShortcut.UNDO))
        assertEquals(listOf("newer", "older"), seen)
        removeOlder()
    }
}
