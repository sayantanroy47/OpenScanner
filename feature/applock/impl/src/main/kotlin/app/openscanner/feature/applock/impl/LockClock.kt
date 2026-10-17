// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.os.SystemClock

/**
 * The two clocks the lock reads, behind one seam so tests can move time.
 *
 * - [elapsedMillis] is monotonic. The lock timeout and the authorisation window use it, so setting the wall clock forward
 *   or back cannot shorten or lengthen them. It restarts at boot, which is harmless: a boot is a cold start, and a cold
 *   start locks.
 * - [wallMillis] survives a reboot. The wrong-PIN wait is stored, so it must mean the same thing after a restart.
 */
interface LockClock {
    /** Milliseconds since boot, monotonic. */
    fun elapsedMillis(): Long

    /** Milliseconds since the epoch. */
    fun wallMillis(): Long
}

/** The device's clocks. */
object SystemLockClock : LockClock {
    override fun elapsedMillis(): Long = SystemClock.elapsedRealtime()

    override fun wallMillis(): Long = System.currentTimeMillis()
}
