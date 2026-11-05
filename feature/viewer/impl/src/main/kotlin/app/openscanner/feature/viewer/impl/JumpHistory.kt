// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

/**
 * Back and forward through the places the person has jumped from (M3 3.1, FR-VWR-003: "Back" returns to the position before a
 * link, outline or search jump).
 *
 * A jump is recorded with the place it leaves ([record]); [back] then goes to the last place recorded and remembers where it
 * was, so [forward] can come back. Making a new jump after going back clears the forward places, as a browser does. Recording
 * a place the same as the one on top of the back list does nothing. A search step passes a [sameAs] that calls two places on
 * one page the same, so a search's next and previous keep one place per page, not one per hit (A7b-013). The list is bounded
 * by [limit]; the oldest places fall off first.
 */
class JumpHistory<T : Any>(private val limit: Int = DEFAULT_LIMIT) {
    init {
        require(limit > 0) { "A history keeps at least one place" }
    }

    private val backs = ArrayDeque<T>()
    private val forwards = ArrayDeque<T>()

    val canGoBack: Boolean get() = backs.isNotEmpty()

    val canGoForward: Boolean get() = forwards.isNotEmpty()

    /**
     * Records that a jump is about to leave [from]. A place [sameAs] the one on top of the back list is not added again; the
     * default is equality.
     */
    fun record(from: T, sameAs: (top: T, from: T) -> Boolean = { top, place -> top == place }) {
        forwards.clear()
        val top = backs.lastOrNull()
        if (top != null && sameAs(top, from)) return
        backs.addLast(from)
        while (backs.size > limit) backs.removeFirst()
    }

    /** Goes back: returns the place to go to, and keeps [current] so [forward] can return to it. Null when there is none. */
    fun back(current: T): T? {
        val previous = backs.removeLastOrNull() ?: return null
        forwards.addLast(current)
        while (forwards.size > limit) forwards.removeFirst()
        return previous
    }

    /** Goes forward again: returns the place to go to, and keeps [current] so [back] can return to it. Null when there is none. */
    fun forward(current: T): T? {
        val next = forwards.removeLastOrNull() ?: return null
        backs.addLast(current)
        while (backs.size > limit) backs.removeFirst()
        return next
    }

    fun clear() {
        backs.clear()
        forwards.clear()
    }

    private companion object {
        const val DEFAULT_LIMIT = 100
    }
}
