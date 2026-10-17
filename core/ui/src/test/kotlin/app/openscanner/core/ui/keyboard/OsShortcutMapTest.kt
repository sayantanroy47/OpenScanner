// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.keyboard

import android.view.KeyEvent
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Each hardware chord the app answers, and the chords it must not answer (FR-UX-008). A key handler that claimed
 * Ctrl+Shift+F or a bare N would take keys from a text field the person was typing in.
 */
class OsShortcutMapTest {
    @Test
    fun ctrl_f_opens_search() {
        assertEquals(OsShortcut.SEARCH, OsShortcutMap.resolve(KeyEvent.KEYCODE_F, ctrl = true))
    }

    @Test
    fun ctrl_n_starts_a_new_scan() {
        assertEquals(OsShortcut.NEW_SCAN, OsShortcutMap.resolve(KeyEvent.KEYCODE_N, ctrl = true))
    }

    @Test
    fun ctrl_comma_opens_settings() {
        assertEquals(OsShortcut.SETTINGS, OsShortcutMap.resolve(KeyEvent.KEYCODE_COMMA, ctrl = true))
    }

    @Test
    fun ctrl_1_opens_the_library() {
        assertEquals(OsShortcut.LIBRARY, OsShortcutMap.resolve(KeyEvent.KEYCODE_1, ctrl = true))
    }

    @Test
    fun ctrl_z_undoes_and_ctrl_shift_z_is_not_undo() {
        assertEquals(OsShortcut.UNDO, OsShortcutMap.resolve(KeyEvent.KEYCODE_Z, ctrl = true))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_Z, ctrl = true, shift = true))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_Z))
    }

    @Test
    fun ctrl_1_with_shift_or_alt_is_not_the_library() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_1, ctrl = true, shift = true))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_1, ctrl = true, alt = true))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_1))
    }

    @Test
    fun delete_and_backspace_delete_the_selection() {
        assertEquals(OsShortcut.DELETE, OsShortcutMap.resolve(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals(OsShortcut.DELETE, OsShortcutMap.resolve(KeyEvent.KEYCODE_DEL))
    }

    @Test
    fun escape_goes_back() {
        assertEquals(OsShortcut.BACK, OsShortcutMap.resolve(KeyEvent.KEYCODE_ESCAPE))
    }

    @Test
    fun a_bare_letter_is_never_a_shortcut_so_typing_is_untouched() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_F))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_N))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_COMMA))
    }

    @Test
    fun ctrl_shift_f_is_not_search_and_ctrl_alt_n_is_not_new_scan() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_F, ctrl = true, shift = true))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_N, ctrl = true, alt = true))
    }

    @Test
    fun meta_ctrl_f_is_not_search_so_the_system_chord_is_left_alone() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_F, ctrl = true, meta = true))
    }

    @Test
    fun delete_with_a_modifier_is_not_the_delete_shortcut() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_FORWARD_DEL, ctrl = true))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_DEL, shift = true))
    }

    @Test
    fun escape_with_a_modifier_is_not_back() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_ESCAPE, shift = true))
    }

    @Test
    fun an_unrelated_key_is_not_a_shortcut() {
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertNull(OsShortcutMap.resolve(KeyEvent.KEYCODE_ENTER, ctrl = true))
    }
}
