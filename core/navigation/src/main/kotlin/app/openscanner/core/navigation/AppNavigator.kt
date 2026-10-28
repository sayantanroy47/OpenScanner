// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey

/**
 * Navigation intents for the whole app.
 *
 * A feature navigates through this interface, so no feature needs to know which other feature owns a
 * destination and no feature needs a reference to the composition (ARD 5.2 rule 1). The shell
 * attaches the live back stack while it is composed; before that, calls are no-ops rather than
 * crashes, which keeps previews and isolation tests usable.
 */
interface AppNavigator {
    val current: NavKey?
    val canGoBack: Boolean

    fun attach(backStack: NavBackStack<NavKey>)

    /**
     * Stops routing to [backStack], but only while it is the one attached. A host that finishes while another host is showing
     * must not take the navigator away from that host, so a stack that was replaced since it attached is left alone. A navigator
     * that keeps no stack has nothing to detach.
     */
    fun detach(backStack: NavBackStack<NavKey>) {}

    fun goTo(key: NavKey)

    /**
     * Swaps the top entry for [key]. A step that hands over to the next (camera to review, review to the
     * saved document) uses this, so Back leaves the flow instead of walking through every stage of it —
     * and the camera, once replaced, is unbound rather than left open under the review. If [key] is already
     * the entry underneath (review opened the camera to add a page; the document opened review), the top is
     * popped instead, so the flow returns to that screen rather than stacking a second copy of it.
     */
    fun replaceTop(key: NavKey)

    /** Replaces the whole stack; used by the Scan orb and the launcher shortcut (ARD 6). */
    fun replaceAll(vararg keys: NavKey)

    /** Returns to the first entry of the current stack. */
    fun popToRoot()

    /** Pops until [key] is on top; used when a draft becomes a real document. */
    fun popUpTo(key: NavKey)

    fun back(): Boolean
}

/** The app's navigator, created once by the composition root. */
class AppNavigatorImpl : AppNavigator {
    private var backStack: NavBackStack<NavKey>? = null

    override val current: NavKey? get() = backStack?.lastOrNull()

    override val canGoBack: Boolean get() = (backStack?.size ?: 0) > 1

    override fun attach(backStack: NavBackStack<NavKey>) {
        this.backStack = backStack
    }

    override fun detach(backStack: NavBackStack<NavKey>) {
        if (this.backStack === backStack) this.backStack = null
    }

    override fun goTo(key: NavKey) {
        val stack = backStack ?: return
        if (stack.lastOrNull() == key) return
        stack.add(key)
    }

    override fun replaceTop(key: NavKey) {
        val stack = backStack ?: return
        if (stack.isEmpty()) {
            stack.add(key)
            return
        }
        if (stack.size > 1 && stack[stack.lastIndex - 1] == key) {
            stack.removeAt(stack.lastIndex)
        } else {
            stack[stack.lastIndex] = key
        }
    }

    override fun replaceAll(vararg keys: NavKey) {
        val stack = backStack ?: return
        stack.clear()
        stack.addAll(keys)
    }

    override fun popToRoot() {
        val stack = backStack ?: return
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    override fun popUpTo(key: NavKey) {
        val stack = backStack ?: return
        // Checks before it pops: a key already on top stays there, and only the entries above it go.
        while (stack.size > 1 && stack.lastOrNull() != key) {
            stack.removeAt(stack.lastIndex)
        }
    }

    override fun back(): Boolean {
        val stack = backStack ?: return false
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}

/** The destination the dock should highlight for a given stack. */
fun NavBackStack<NavKey>.activeDockDestination(): DockDestination? =
    DockDestination.forRoute(lastOrNull())
