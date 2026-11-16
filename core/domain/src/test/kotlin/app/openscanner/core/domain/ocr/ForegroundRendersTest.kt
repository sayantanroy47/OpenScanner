// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The viewer's "a page is waiting" signal and the background reading's bounded wait for it (R4 FR1). */
class ForegroundRendersTest {
    private val signal = ForegroundRenders()

    @Test
    fun with_nothing_waiting_the_reading_goes_on_at_once() {
        assertThat(signal.isWaiting).isFalse()

        val waited = signal.giveWay(maxMillis = 5_000)

        assertThat(waited).isLessThan(100L)
    }

    @Test
    fun the_reading_waits_while_a_page_is_waiting_and_goes_on_when_it_is_drawn() {
        val claim = signal.claim()
        assertThat(signal.isWaiting).isTrue()
        val releaser = thread {
            Thread.sleep(300)
            claim.release()
        }

        val waited = signal.giveWay(maxMillis = 5_000)
        releaser.join()

        assertThat(waited).isAtLeast(250L)
        assertThat(waited).isLessThan(5_000L)
        assertThat(signal.isWaiting).isFalse()
    }

    @Test
    fun a_page_that_keeps_waiting_never_holds_the_reading_past_the_bound() {
        signal.claim()

        val waited = signal.giveWay(maxMillis = 200)

        assertThat(waited).isAtLeast(200L)
        assertThat(waited).isLessThan(2_000L)
    }

    @Test
    fun a_stop_ends_the_wait_early() {
        signal.claim()
        val stopping = AtomicBoolean(false)
        val stopper = thread {
            Thread.sleep(100)
            stopping.set(true)
        }

        val waited = signal.giveWay(maxMillis = 10_000, stop = { stopping.get() })
        stopper.join()

        assertThat(waited).isLessThan(2_000L)
    }

    @Test
    fun every_claim_must_be_released_and_a_second_release_changes_nothing() {
        val first = signal.claim()
        val second = signal.claim()

        first.release()
        first.release()
        assertThat(signal.isWaiting).isTrue()

        second.release()
        assertThat(signal.isWaiting).isFalse()
    }
}
