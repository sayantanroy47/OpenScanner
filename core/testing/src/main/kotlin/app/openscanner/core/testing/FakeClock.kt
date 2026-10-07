// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * A clock a test moves by hand (1.1-04).
 *
 * Trash retention, the undo window, the continuation window and every "days left" label are measured
 * from a clock. A test that reads the real one can only assert a range, and a test that sleeps is
 * slow and still flaky. This one starts at a fixed instant and only moves when the test says so,
 * which makes "seven days later" an exact assertion.
 *
 * It implements [java.time.Clock] so production code can take a clock rather than call
 * `System.currentTimeMillis()`, which is what makes it injectable in the first place.
 */
class FakeClock(
    start: Instant = DEFAULT_START,
    private val zone: ZoneId = ZoneId.of("UTC"),
) : Clock() {
    private var current: Instant = start

    override fun instant(): Instant = current

    override fun getZone(): ZoneId = zone

    override fun withZone(zone: ZoneId): Clock = FakeClock(current, zone)

    /** Moves the clock forward; the only way time passes. */
    fun advanceBy(duration: Duration) {
        current = current.plus(duration)
    }

    /** Moves the clock forward by a Kotlin duration, for a call site that speaks in `kotlin.time`. */
    fun advanceBy(duration: kotlin.time.Duration) {
        current = current.plusMillis(duration.inWholeMilliseconds)
    }

    /** Jumps to an absolute instant, for a test that wants a specific calendar day. */
    fun setTo(instant: Instant) {
        current = instant
    }

    companion object {
        /** 2026-01-01T00:00:00Z: a fixed, round, non-leap start so month arithmetic is unambiguous. */
        val DEFAULT_START: Instant = Instant.parse("2026-01-01T00:00:00Z")

        val ONE_DAY: Duration = Duration.ofDays(1)
        val ONE_HOUR: Duration = Duration.ofHours(1)
    }
}
