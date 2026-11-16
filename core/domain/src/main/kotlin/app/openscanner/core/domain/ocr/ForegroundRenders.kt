// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * "A page on screen is waiting to be drawn": the one signal between the PDF viewer and the background reading of text (R4 FR1).
 *
 * Both sides want the same few CPU slots. The recogniser runs a whole page on the app's CPU dispatcher, which a two-core or Lite
 * phone bounds to one job at a time, and the viewer turns every drawn tile into a picture on that dispatcher too. While the reading
 * went from page to page, the viewer's tiles queued behind it and the page on screen stayed blank for as long as the reading took.
 *
 * The viewer [claim]s while it has a tile in flight and lets go when it has none; the reading loop calls [giveWay] between pages,
 * which waits while any claim is held. The wait is bounded ([giveWay]'s limit), so a viewer that keeps drawing (a long fling) slows
 * the reading and never stops it. Nothing about what the reading produces or the order it reads in changes: it only starts its next
 * page a little later.
 */
class ForegroundRenders {
    private val lock = ReentrantLock()

    /** Signalled when the last claim is released. */
    private val idle = lock.newCondition()

    /** Guarded by [lock]: how many claims are held now. */
    private var held = 0

    /** True while some page on screen is waiting for its picture. */
    val isWaiting: Boolean get() = lock.withLock { held > 0 }

    /** Says a page on screen is waiting for its picture, until [Claim.release] is called. */
    fun claim(): Claim {
        lock.withLock { held++ }
        return Claim()
    }

    /**
     * Waits, between two pages of background work, while a page on screen is waiting to be drawn: at most [maxMillis], and no longer
     * once [stop] says the work is stopping. Returns at once when nothing waits. Blocks the calling thread, so it is called from a
     * reading loop on the IO dispatcher, never from the main thread.
     *
     * @return how long it waited, in milliseconds.
     */
    fun giveWay(maxMillis: Long = MAX_GIVE_WAY_MILLIS, stop: () -> Boolean = { false }): Long {
        val start = System.nanoTime()
        val elapsed = { (System.nanoTime() - start) / NANOS_PER_MILLI }
        lock.withLock {
            while (held > 0 && !stop()) {
                val left = maxMillis - elapsed()
                if (left <= 0) break
                // In short slices, so a stop asked for while waiting is heard soon.
                idle.await(minOf(left, STOP_CHECK_MILLIS), TimeUnit.MILLISECONDS)
            }
        }
        return elapsed()
    }

    /** One page's claim. Releasing it twice is harmless: a renderer that is reset and then closed releases once. */
    inner class Claim internal constructor() {
        private var released = false

        fun release() {
            lock.withLock {
                if (released) return
                released = true
                held--
                if (held == 0) idle.signalAll()
            }
        }
    }

    companion object {
        /** The app's one signal: the viewer claims it, the background reading gives way to it. */
        val Shared: ForegroundRenders = ForegroundRenders()

        /**
         * The longest one gap between pages of reading may last. A page on screen draws in well under this on any phone once the
         * recogniser has let go of the CPU; a viewer that keeps asking for tiles past it is moving, not waiting for one page.
         */
        const val MAX_GIVE_WAY_MILLIS: Long = 10_000L

        /** How often a wait looks at whether the work is stopping. */
        private const val STOP_CHECK_MILLIS: Long = 200L

        private const val NANOS_PER_MILLI: Long = 1_000_000L
    }
}
