package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey

/**
 * Navigation intents, kept in the navigation core so any feature can navigate without knowing which
 * feature owns the destination (ARD §5.2 rule 1).
 */
class AppNavigator(private val backStack: NavBackStack<NavKey>) {
    val current: NavKey? get() = backStack.lastOrNull()

    val canGoBack: Boolean get() = backStack.size > 1

    fun goTo(key: NavKey) {
        if (backStack.lastOrNull() == key) return
        backStack.add(key)
    }

    /** Replaces the whole stack; used by the Scan orb and the launcher shortcut (ARD §6). */
    fun replaceAll(vararg keys: NavKey) {
        backStack.clear()
        backStack.addAll(keys)
    }

    /** Returns to the first entry of the current stack, e.g. after finishing a capture session. */
    fun popToRoot() {
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    /**
     * Pops until [key] is on top. Used when a draft document becomes a real one so the user never
     * sees a stale screen underneath.
     */
    fun popUpTo(key: NavKey) {
        while (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
            if (backStack.lastOrNull() == key) return
        }
    }

    fun back(): Boolean {
        if (!canGoBack) return false
        backStack.removeAt(backStack.lastIndex)
        return true
    }
}

/** Convenience: the destination the dock should highlight for a given stack. */
fun NavBackStack<NavKey>.activeDockDestination(): DockDestination? =
    DockDestination.forRoute(lastOrNull())
