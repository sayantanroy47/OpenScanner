// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.keyboard

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState

/*
 * Hardware keyboard shortcuts (FR-UX-008: ChromeOS, DeX, a keyboard on a tablet).
 *
 * The app's shortcuts are a short, fixed list. Each one is a key chord resolved here, on plain key codes and modifier
 * flags, so the mapping is unit-tested without a window. The shell turns a key event into a shortcut, and whichever
 * screen is on top may claim the ones that act on its content (Delete on a selection, for instance).
 *
 * Text fields are not affected: a focused field consumes the characters, Backspace and Delete it edits, and so a
 * shortcut never fires while someone is typing.
 */

/** The shortcuts the app answers. */
enum class OsShortcut {
    /** Ctrl+F: open search. */
    SEARCH,

    /** Ctrl+N: start a new scan. */
    NEW_SCAN,

    /** Ctrl+, : open settings. */
    SETTINGS,

    /** Ctrl+1: open the library, the list the other screens start from. */
    LIBRARY,

    /** Ctrl+Z: undo the most recent step that offered an undo, as its snackbar's Undo does. */
    UNDO,

    /** Delete or Backspace: remove what is selected. A screen claims it; nothing happens when no screen does. */
    DELETE,

    /** Escape: back, one step, as the system back does. */
    BACK,
}

/** Maps a key chord to the shortcut it means, or null when the chord is not one of the app's. */
object OsShortcutMap {
    /**
      * The shortcut for [keyCode] held with the given modifiers, or null. Shortcuts take exactly the modifiers they
      * name:
      * Ctrl+Shift+F is not Ctrl+F, and Ctrl+Alt+N is not Ctrl+N, so a chord the app does not own goes to the focused
      * view.
     */
    fun resolve(
        keyCode: Int,
        ctrl: Boolean = false,
        shift: Boolean = false,
        alt: Boolean = false,
        meta: Boolean = false,
    ): OsShortcut? {
        val onlyCtrl = ctrl && !shift && !alt && !meta
        val bare = !ctrl && !shift && !alt && !meta
        return when {
            onlyCtrl && keyCode == KeyEvent.KEYCODE_F -> OsShortcut.SEARCH
            onlyCtrl && keyCode == KeyEvent.KEYCODE_N -> OsShortcut.NEW_SCAN
            onlyCtrl && keyCode == KeyEvent.KEYCODE_COMMA -> OsShortcut.SETTINGS
            onlyCtrl && keyCode == KeyEvent.KEYCODE_1 -> OsShortcut.LIBRARY
            onlyCtrl && keyCode == KeyEvent.KEYCODE_Z -> OsShortcut.UNDO
            bare && (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) -> OsShortcut.DELETE
            bare && keyCode == KeyEvent.KEYCODE_ESCAPE -> OsShortcut.BACK
            else -> null
        }
    }
}

/**
 * Hands a shortcut to the screen that acts on it. The most recent registration gets it first, and a handler that
 * returns false lets it fall through, so a screen with nothing to delete does not swallow Delete.
 */
class ShortcutDispatcher {
    private val handlers = ArrayList<(OsShortcut) -> Boolean>()

    /** Registers [handler]; call the returned function to remove it. */
    fun register(handler: (OsShortcut) -> Boolean): () -> Unit {
        handlers += handler
        return { handlers.remove(handler) }
    }

    /** Offers [shortcut] to the handlers, newest first. True when one of them took it. */
    fun dispatch(shortcut: OsShortcut): Boolean = handlers.asReversed().any { it(shortcut) }
}

/** The dispatcher the shell provides; null outside the shell, where no shortcut is claimed. */
val LocalShortcutDispatcher = compositionLocalOf<ShortcutDispatcher?> { null }

/** Claims [shortcut] while this is in the composition. Return true from [handler] when the shortcut was used. */
@Composable
fun OnShortcut(shortcut: OsShortcut, handler: () -> Boolean) {
    val dispatcher = LocalShortcutDispatcher.current
    val current = rememberUpdatedState(handler)
    DisposableEffect(dispatcher, shortcut) {
        val remove = dispatcher?.register { if (it == shortcut) current.value() else false }
        onDispose { remove?.invoke() }
    }
}
