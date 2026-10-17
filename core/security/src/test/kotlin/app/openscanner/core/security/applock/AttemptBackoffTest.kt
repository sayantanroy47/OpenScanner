// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.applock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttemptBackoffTest {
    @Test
    fun `the first four wrong PINs are free`() {
        (0..AttemptBackoff.FREE_ATTEMPTS).forEach { assertEquals(0L, AttemptBackoff.delayAfter(it)) }
    }

    @Test
    fun `the wait starts at thirty seconds and doubles`() {
        assertEquals(30_000L, AttemptBackoff.delayAfter(5))
        assertEquals(60_000L, AttemptBackoff.delayAfter(6))
        assertEquals(120_000L, AttemptBackoff.delayAfter(7))
        assertEquals(240_000L, AttemptBackoff.delayAfter(8))
        assertEquals(480_000L, AttemptBackoff.delayAfter(9))
    }

    @Test
    fun `the wait is capped at fifteen minutes`() {
        assertEquals(900_000L, AttemptBackoff.delayAfter(10))
        assertEquals(900_000L, AttemptBackoff.delayAfter(11))
        assertEquals(900_000L, AttemptBackoff.delayAfter(100))
    }

    @Test
    fun `a very large failure count does not overflow the shift`() {
        assertEquals(AttemptBackoff.MAX_DELAY_MILLIS, AttemptBackoff.delayAfter(Int.MAX_VALUE))
        assertEquals(AttemptBackoff.MAX_DELAY_MILLIS, AttemptBackoff.delayAfter(1_000))
    }

    @Test
    fun `the wait never shrinks as failures grow`() {
        var previous = 0L
        for (failures in 0..200) {
            val delay = AttemptBackoff.delayAfter(failures)
            assertTrue("failure $failures waits less than the one before", delay >= previous)
            previous = delay
        }
    }

    @Test
    fun `a negative count is treated as free`() {
        assertEquals(0L, AttemptBackoff.delayAfter(-3))
    }
}
