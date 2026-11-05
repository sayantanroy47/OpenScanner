// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

/**
 * When auto-capture may take its shot while the page's focus and exposure are still being set (A1-010).
 *
 * The page's focus is asked for once per lock: when the outline first steadies, and again only after it has been lost. A shot
 * that is due waits for that focus to report back, for at most [capMillis] from the first frame it was due, so a slow focus
 * cannot hold the shutter. A tap or long press by the person takes the focus for itself until the next lock, and nothing is
 * waited for then. Touched only on the analysis lane.
 */
internal class PageFocusGate(private val capMillis: Long = CAP_MILLIS) {
    /** True once this lock has asked for the page's focus, or the person has focused by hand. */
    private var handled = false

    /** When the shot first came due while it was waiting for the focus, or [NOT_WAITING]. */
    private var waitingSince = NOT_WAITING

    /**
     * The page is locked on this frame. True exactly once per lock: the caller asks for the page's focus then, and not again
     * until the lock is lost.
     */
    fun onLocked(): Boolean {
        if (handled) return false
        handled = true
        return true
    }

    /** The page is not locked: the next lock asks for its focus again, and a shot that was waiting is no longer due. */
    fun onUnlocked() {
        handled = false
        waitingSince = NOT_WAITING
    }

    /** The person tapped or long-pressed the viewfinder: their focus stands until the next lock, and no shot waits for it. */
    fun onManualFocus() {
        handled = true
        waitingSince = NOT_WAITING
    }

    /**
     * A shot is due at [nowMillis], and would be taken now but for the focus. True when it may be taken: the page's focus has
     * [settled], or the wait for it has run its cap. Called only when the shot is otherwise due.
     */
    fun mayShoot(nowMillis: Long, settled: Boolean): Boolean {
        if (settled) return true
        if (waitingSince == NOT_WAITING) waitingSince = nowMillis
        return nowMillis - waitingSince >= capMillis
    }

    /** A shot was taken: the next one waits on its own focus, from its own first due frame. */
    fun onShot() {
        waitingSince = NOT_WAITING
    }

    companion object {
        /** The longest a due shot waits for the page's focus. Under the default 1.5 s window the focus has usually settled by then. */
        const val CAP_MILLIS = 1_200L

        private const val NOT_WAITING = Long.MIN_VALUE
    }
}
