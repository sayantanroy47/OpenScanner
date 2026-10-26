// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

/**
 * Decides when to take the next page of a book without a hand on the phone (M1 1.17-02, FR-CAP-024).
 *
 * A person scanning a book holds it open with both hands and turns the pages themselves; the phone sits on a stand. What the
 * camera sees, page after page, is: a steady page, a burst of movement (the hand and the turning page), a steady page again.
 * So the policy waits for exactly that: after a page has been taken, the next one is not taken until **a burst of movement**
 * has been seen, and then not until the picture has been **steady** for a few frames. The first page of a session needs no burst:
 * steady is enough.
 *
 * **The timer is the fallback.** A fast turn can pass between two analysis frames, and a very still room gives no burst at
 * all. If [intervalMillis] have passed since the last page and the picture is ready and steady, the page is taken without the
 * burst. A page that has not changed is then caught by the duplicate guard, so the timer cannot fill a document with copies.
 *
 * "Steady" and "ready" come from the guidance engine, so a blurred, dark or page-less picture is never taken whatever this
 * policy thinks of the movement.
 */
class PageTurnPolicy(
    private val burstFrames: Int = DEFAULT_BURST_FRAMES,
    private val stableFrames: Int = DEFAULT_STABLE_FRAMES,
    private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
    private val movingBelow: Float = MOVING_BELOW,
) {
    private var needsBurst = false
    private var movingRun = 0
    private var steadyRun = 0
    private var lastTakenAt = -1L

    /**
     * Feeds one frame: its steadiness (0 for a blur of movement, 1 for a still picture), whether the guidance says it is a
     * good picture to take, and the time. True when this frame is the one to take.
     */
    @Synchronized
    fun onFrame(steadiness: Float, ready: Boolean, nowMillis: Long): Boolean {
        if (lastTakenAt < 0) lastTakenAt = nowMillis
        val moving = steadiness < movingBelow
        if (moving) {
            movingRun++
            steadyRun = 0
            if (movingRun >= burstFrames) needsBurst = false
            return false
        }
        movingRun = 0
        steadyRun++
        if (!ready || steadyRun < stableFrames) return false
        val burstSatisfied = !needsBurst
        val timerDue = nowMillis - lastTakenAt >= intervalMillis
        if (!burstSatisfied && !timerDue) return false
        return true
    }

    /** Notes that a page was taken at [nowMillis]: the next one waits for its burst. */
    @Synchronized
    fun taken(nowMillis: Long) {
        needsBurst = true
        movingRun = 0
        steadyRun = 0
        lastTakenAt = nowMillis
    }

    // The lane feeds frames while the screen resets: the three entry points share the policy's lock.
    @Synchronized
    fun reset() {
        needsBurst = false
        movingRun = 0
        steadyRun = 0
        lastTakenAt = -1L
    }

    companion object {
        const val DEFAULT_BURST_FRAMES = 2
        const val DEFAULT_STABLE_FRAMES = 4
        const val DEFAULT_INTERVAL_MILLIS = 7_000L
        const val MOVING_BELOW = 0.4f
    }
}
