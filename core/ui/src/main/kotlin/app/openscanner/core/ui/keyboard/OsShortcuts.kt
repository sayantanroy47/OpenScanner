// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.keyboard

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import app.openscanner.core.designsystem.component.TextFieldFocus

/*
 * Hardware keyboard shortcuts (FR-UX-008: ChromeOS, DeX, a keyboard on a tablet).
 *
 * The app's shortcuts are a short, fixed list. Each one is a key chord resolved here, on plain key codes and modifier
 * flags, so the mapping is unit-tested without a window. The shell turns a key event into a shortcut, and whichever
 * screen is on top may claim the ones that act on its content (Delete on a selection, for instance).
 *
 * A focused text field keeps the keys that edit its text: while one holds focus, Undo, Delete and Escape are not routed
 * (A13b-041), so Ctrl+Z in a field never undoes an unseen delete elsewhere. The navigation chords still answer.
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
     * The shortcut for [keyCode] held with the given modifiers, or null. Shortcuts take exactly the modifiers they name:
     * Ctrl+Shift+F is not Ctrl+F, and Ctrl+Alt+N is not Ctrl+N, so a chord the app does not own goes to the focused view.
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

    /** How many text fields hold focus; the router reads it so a focused field keeps its own keys (A13b-041). */
    val textFieldFocus: TextFieldFocus = TextFieldFocus()

    /** Registers [handler]; call the returned function to remove it. */
    fun register(handler: (OsShortcut) -> Boolean): () -> Unit {
        handlers += handler
        return { handlers.remove(handler) }
    }

    /**
     * Offers [shortcut] to the handlers, newest first. True when one of them took it. The list is copied first: a handler
     * may leave its screen while it runs, and removing from the live list mid-walk would throw.
     */
    fun dispatch(shortcut: OsShortcut): Boolean = handlers.toList().asReversed().any { it(shortcut) }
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

/** The chords a focused text field keeps for its own editing: undo of its text, deleting a character, and leaving the field (A13b-041). */
private val TEXT_FIELD_KEEPS = setOf(OsShortcut.UNDO, OsShortcut.DELETE, OsShortcut.BACK)

/**
 * Answers the hardware keys an activity's focused views did not use (FR-UX-008). An activity forwards its `onKeyDown`
 * here and provides [dispatcher] to its composition (see [LocalShortcutDispatcher]), so every activity that hosts the
 * shell answers the same chords. Escape is the system back: it goes to [back] only when [canGoBack] says there is
 * somewhere to go, so it never closes the app from a root screen.
 */
class ShortcutRouter(
    private val canGoBack: () -> Boolean,
    private val back: () -> Unit,
) {
    /** The claims of the screens in this activity's composition. */
    val dispatcher = ShortcutDispatcher()

    /** True when the key was one of the app's chords and was answered. A held key does not repeat a shortcut. */
    fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event == null || event.repeatCount != 0) return false
        val shortcut = OsShortcutMap.resolve(
            keyCode = keyCode,
            ctrl = event.isCtrlPressed,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
            meta = event.isMetaPressed,
        ) ?: return false
        return handle(shortcut)
    }

    /**
     * Answers [shortcut]: Escape goes back when there is somewhere to go, and anything else goes to the claims. While a text field
     * holds focus, Undo, Delete and Escape are not answered at all: they belong to the field (A13b-041).
     */
    fun handle(shortcut: OsShortcut): Boolean {
        if (shortcut in TEXT_FIELD_KEEPS && dispatcher.textFieldFocus.active) return false
        if (shortcut != OsShortcut.BACK) return dispatcher.dispatch(shortcut)
        if (!canGoBack()) return false
        back()
        return true
    }
}
