// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.applock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockMachineTest {
    private val fifteenMinutes = 15 * 60_000L
    private val oneMinute = 60_000L

    @Test
    fun `before the settings are read nothing is known and nothing is locked`() {
        val state = AppLockMachine.Unknown
        assertFalse(state.known)
        assertFalse(state.locked)
    }

    @Test
    fun `a cold start with a lock set up starts locked`() {
        val state = AppLockMachine.coldStart(enabled = true)
        assertTrue(state.known)
        assertTrue(state.enabled)
        assertTrue(state.locked)
    }

    @Test
    fun `a cold start with no lock starts open`() {
        val state = AppLockMachine.coldStart(enabled = false)
        assertTrue(state.known)
        assertFalse(state.enabled)
        assertFalse(state.locked)
    }

    @Test
    fun `leaving the app starts the clock, and only once`() {
        val open = AppLockMachine.coldStart(enabled = true).let(AppLockMachine::unlocked)
        val away = AppLockMachine.backgrounded(open, nowMillis = 1_000L)
        assertEquals(1_000L, away.backgroundedAtMillis)
        // A second stop, without a return in between, must not move the start.
        assertEquals(1_000L, AppLockMachine.backgrounded(away, nowMillis = 9_000L).backgroundedAtMillis)
    }

    @Test
    fun `leaving the app with no lock set up starts no clock`() {
        val open = AppLockMachine.coldStart(enabled = false)
        assertNull(AppLockMachine.backgrounded(open, 1_000L).backgroundedAtMillis)
    }

    @Test
    fun `leaving the app while locked starts no clock, because there is nothing to time`() {
        val locked = AppLockMachine.coldStart(enabled = true)
        assertNull(AppLockMachine.backgrounded(locked, 1_000L).backgroundedAtMillis)
    }

    @Test
    fun `coming back before the timeout keeps the app open`() {
        val open = AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))
        val back = AppLockMachine.foregrounded(
            AppLockMachine.backgrounded(open, 0L),
            nowMillis = oneMinute - 1,
            timeoutMillis = oneMinute,
        )
        assertFalse(back.locked)
        assertNull(back.backgroundedAtMillis)
    }

    @Test
    fun `coming back exactly at the timeout locks the app`() {
        val open = AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))
        val back = AppLockMachine.foregrounded(
            AppLockMachine.backgrounded(open, 0L),
            nowMillis = oneMinute,
            timeoutMillis = oneMinute,
        )
        assertTrue(back.locked)
    }

    @Test
    fun `coming back after the timeout locks the app`() {
        val open = AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))
        val back = AppLockMachine.foregrounded(
            AppLockMachine.backgrounded(open, 0L),
            nowMillis = fifteenMinutes + 1,
            timeoutMillis = fifteenMinutes,
        )
        assertTrue(back.locked)
    }

    @Test
    fun `an immediate timeout locks on every return`() {
        val open = AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))
        val back = AppLockMachine.foregrounded(AppLockMachine.backgrounded(open, 500L), nowMillis = 500L, timeoutMillis = 0L)
        assertTrue(back.locked)
    }

    @Test
    fun `returning without a recorded departure changes nothing`() {
        val open = AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))
        assertEquals(open, AppLockMachine.foregrounded(open, nowMillis = 99_999_999L, timeoutMillis = 0L))
    }

    @Test
    fun `returning to a lock that is already up leaves it up`() {
        val locked = AppLockMachine.coldStart(enabled = true)
        assertTrue(AppLockMachine.foregrounded(locked, nowMillis = 5L, timeoutMillis = 0L).locked)
    }

    @Test
    fun `a disabled lock never locks on return`() {
        val off = AppLockMachine.coldStart(enabled = false)
        val back = AppLockMachine.foregrounded(
            AppLockMachine.backgrounded(off, 0L),
            nowMillis = fifteenMinutes * 10,
            timeoutMillis = 0L,
        )
        assertFalse(back.locked)
    }

    @Test
    fun `lock now locks an enabled lock and does nothing without one`() {
        assertTrue(AppLockMachine.lockNow(AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))).locked)
        assertFalse(AppLockMachine.lockNow(AppLockMachine.coldStart(enabled = false)).locked)
    }

    @Test
    fun `lock now also discards a running departure`() {
        val open = AppLockMachine.backgrounded(AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true)), 0L)
        assertNull(AppLockMachine.lockNow(open).backgroundedAtMillis)
    }

    @Test
    fun `an unlock opens the app and clears the departure`() {
        val locked = AppLockMachine.coldStart(enabled = true)
        val open = AppLockMachine.unlocked(locked)
        assertFalse(open.locked)
        assertNull(open.backgroundedAtMillis)
        assertTrue(open.enabled)
    }

    @Test
    fun `setting up a lock leaves the person in the app`() {
        val setUp = AppLockMachine.enabled(AppLockMachine.coldStart(enabled = false))
        assertTrue(setUp.known)
        assertTrue(setUp.enabled)
        assertFalse(setUp.locked)
    }

    @Test
    fun `turning the lock off clears everything`() {
        val off = AppLockMachine.disabled(AppLockMachine.backgrounded(AppLockMachine.unlocked(AppLockMachine.coldStart(true)), 0L))
        assertTrue(off.known)
        assertFalse(off.enabled)
        assertFalse(off.locked)
        assertNull(off.backgroundedAtMillis)
    }

    @Test
    fun `a full day of use locks and unlocks where the timeout says it should`() {
        // Set up at t=0, leave for ten minutes (open with a 15-minute timeout), leave for twenty (locked), unlock, leave again.
        var state = AppLockMachine.enabled(AppLockMachine.coldStart(enabled = false))
        state = AppLockMachine.backgrounded(state, 0L)
        state = AppLockMachine.foregrounded(state, 10 * oneMinute, fifteenMinutes)
        assertFalse(state.locked)
        state = AppLockMachine.backgrounded(state, 11 * oneMinute)
        state = AppLockMachine.foregrounded(state, 31 * oneMinute, fifteenMinutes)
        assertTrue(state.locked)
        state = AppLockMachine.unlocked(state)
        assertFalse(state.locked)
    }

    @Test
    fun `a new process always starts locked when a lock is set up, whatever the old one was doing`() {
        val beforeKill = AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true))
        assertFalse(beforeKill.locked)
        val afterRestart = AppLockMachine.coldStart(enabled = true)
        assertTrue(afterRestart.locked)
    }

    @Test
    fun `staying away for the timeout locks without a return, and the return has nothing left to time`() {
        val away = AppLockMachine.backgrounded(AppLockMachine.unlocked(AppLockMachine.coldStart(enabled = true)), 1_000L)
        assertFalse(AppLockMachine.timedOut(away, 1_000L + oneMinute - 1, oneMinute).locked)
        val timed = AppLockMachine.timedOut(away, 1_000L + oneMinute, oneMinute)
        assertTrue(timed.locked)
        assertNull(timed.backgroundedAtMillis)
        assertTrue(AppLockMachine.foregrounded(timed, 1_000L + fifteenMinutes, oneMinute).locked)
    }

    @Test
    fun `staying away with no lock set up never locks`() {
        val open = AppLockMachine.coldStart(enabled = false)
        assertFalse(AppLockMachine.timedOut(open, 10 * fifteenMinutes, 0L).locked)
    }
}
