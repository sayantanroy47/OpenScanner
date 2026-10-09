// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageTurnPolicyTest {
    private val still = 0.95f
    private val moving = 0.1f

    /** Runs [frames] 100 ms apart; the index (1-based) of the first frame the policy fires on, or 0. */
    private fun PageTurnPolicy.run(frames: List<Pair<Float, Boolean>>, startAt: Long = 0L): Int {
        frames.forEachIndexed { i, (steadiness, ready) ->
            if (onFrame(steadiness, ready, startAt + i * 100L)) return i + 1
        }
        return 0
    }

    @Test
    fun the_first_page_needs_only_a_steady_picture() {
        val policy = PageTurnPolicy(stableFrames = 4)

        assertThat(policy.run(List(10) { still to true })).isEqualTo(4)
    }

    @Test
    fun after_a_page_is_taken_the_next_waits_for_a_burst_of_movement_and_then_for_stillness() {
        val policy = PageTurnPolicy(burstFrames = 2, stableFrames = 4)
        policy.onFrame(still, true, 0)
        policy.taken(0)

        // The page stays put: nothing, for as long as it stays.
        assertThat(policy.run(List(30) { still to true }, startAt = 100)).isEqualTo(0)

        // The hand comes, the page turns, the picture settles.
        val turn = List(3) { moving to false } + List(10) { still to true }
        assertThat(policy.run(turn, startAt = 4_000)).isEqualTo(3 + 4)
    }

    @Test
    fun a_single_shaky_frame_is_not_a_page_turn() {
        val policy = PageTurnPolicy(burstFrames = 2, stableFrames = 4)
        policy.taken(0)

        val frames = listOf(moving to false) + List(20) { still to true }

        assertThat(policy.run(frames, startAt = 100)).isEqualTo(0)
    }

    @Test
    fun a_blurred_or_dark_picture_is_never_taken_however_steady() {
        val policy = PageTurnPolicy()

        assertThat(policy.run(List(20) { still to false })).isEqualTo(0)
    }

    @Test
    fun the_timer_takes_the_page_when_no_burst_was_seen() {
        val policy = PageTurnPolicy(intervalMillis = 5_000)
        policy.taken(0)

        // Steady and ready, no movement, for ten seconds: the timer fires at five.
        val fired = policy.run(List(100) { still to true }, startAt = 0)

        assertThat(fired).isEqualTo(51)
    }

    @Test
    fun a_taken_page_restarts_the_timer_and_the_wait() {
        val policy = PageTurnPolicy(intervalMillis = 5_000)
        policy.taken(0)
        assertThat(policy.run(List(100) { still to true }, startAt = 0)).isEqualTo(51)
        policy.taken(5_100)

        // Right after, nothing: the burst is needed again and the timer has been wound back.
        assertThat(policy.run(List(30) { still to true }, startAt = 5_200)).isEqualTo(0)
    }

    @Test
    fun resetting_forgets_everything_so_the_first_page_needs_no_burst_again() {
        val policy = PageTurnPolicy(stableFrames = 3)
        policy.taken(0)

        policy.reset()

        assertThat(policy.run(List(10) { still to true })).isEqualTo(3)
    }
}
