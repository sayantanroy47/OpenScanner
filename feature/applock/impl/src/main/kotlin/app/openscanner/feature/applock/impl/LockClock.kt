// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.os.SystemClock

/**
 * The two clocks the lock reads, behind one seam so tests can move time.
 *
 * - [elapsedMillis] is monotonic. The lock timeout, the authorisation window and the wrong-PIN wait use it, so setting the wall
 *   clock forward or back cannot shorten or lengthen them. It restarts at boot, which is harmless: a boot is a cold start, and a
 *   cold start locks. It counts time asleep, so a wait keeps running while the phone sleeps.
 * - [wallMillis] is the calendar time. It is for display only, and for telling one boot from another (see [bootWallMillis]).
 */
interface LockClock {
    /** Milliseconds since boot, monotonic. */
    fun elapsedMillis(): Long

    /** Milliseconds since the epoch. */
    fun wallMillis(): Long

    /**
     * Where the calendar puts the start of this boot, in milliseconds since the epoch. It moves when the wall clock is
     * corrected, and it differs between boots, so a stored monotonic time is only trusted while it stays where it was.
     */
    fun bootWallMillis(): Long = wallMillis() - elapsedMillis()
}

/** The device's clocks. */
object SystemLockClock : LockClock {
    override fun elapsedMillis(): Long = SystemClock.elapsedRealtime()

    override fun wallMillis(): Long = System.currentTimeMillis()
}
