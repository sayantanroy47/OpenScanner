// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.applock

/**
 * How long the lock screen refuses PIN attempts after wrong ones (FR-SEC-004).
 *
 * The first [FREE_ATTEMPTS] wrong PINs cost nothing, so a fumbled entry is not punished. After that each wrong PIN waits
 * longer than the one before: [FIRST_DELAY_MILLIS], doubling, capped at [MAX_DELAY_MILLIS]. A person who is guessing
 * waits fifteen minutes between tries; the owner, who has mistyped, waits half a minute.
 */
object AttemptBackoff {
    /** Wrong PINs that are not punished. */
    const val FREE_ATTEMPTS = 4

    /** The wait after the first punished wrong PIN. */
    const val FIRST_DELAY_MILLIS = 30_000L

    /** The longest wait; every wrong PIN after the cap is reached keeps it. */
    const val MAX_DELAY_MILLIS = 15 * 60_000L

    /** The wait that follows [failures] wrong PINs in a row, in milliseconds; zero while attempts are free. */
    fun delayAfter(failures: Int): Long {
        if (failures <= FREE_ATTEMPTS) return 0L
        val doublings = failures - FREE_ATTEMPTS - 1
        // Past this many doublings the value would overflow the cap anyway, so stop before the shift does.
        if (doublings >= 30) return MAX_DELAY_MILLIS
        return minOf(FIRST_DELAY_MILLIS shl doublings, MAX_DELAY_MILLIS)
    }
}
