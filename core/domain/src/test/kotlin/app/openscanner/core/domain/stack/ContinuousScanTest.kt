// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class ContinuousScanTest {
    /** A frame of [width] x [height] whose content is a function of its position and [seed]. */
    private fun frame(seed: Int, shift: Int = 0, width: Int = 96, height: Int = 128): LumaImage {
        val random = Random(seed)
        // Coarse blocks of grey, so a fingerprint of the picture is made of picture, not of noise.
        val blocks = IntArray(8 * 8) { random.nextInt(30, 230) }
        val pixels = ByteArray(width * height) { index ->
            val x = index % width
            val y = index / width
            (blocks[(y * 8 / height) * 8 + (x * 8 / width)] + shift).coerceIn(0, 255).toByte()
        }
        return LumaImage(width, height, pixels)
    }

    @Test
    fun the_same_picture_has_the_same_fingerprint_and_a_brighter_one_is_still_close() {
        val page = frame(seed = 1)
        val brighter = frame(seed = 1, shift = 20)

        assertThat(PerceptualHash.distance(PerceptualHash.of(page), PerceptualHash.of(page))).isEqualTo(0)
        assertThat(PerceptualHash.distance(PerceptualHash.of(page), PerceptualHash.of(brighter)))
            .isAtMost(DuplicateGuard.DEFAULT_DISTANCE)
    }

    @Test
    fun a_different_page_is_far_from_this_one() {
        val page = PerceptualHash.of(frame(1))
        val distances = (2..9).map { PerceptualHash.distance(page, PerceptualHash.of(frame(it))) }

        assertThat(distances.count { it > DuplicateGuard.DEFAULT_DISTANCE }).isAtLeast(7)
    }

    @Test
    fun the_guard_calls_a_page_it_has_just_seen_a_duplicate_and_a_new_page_not() {
        val guard = DuplicateGuard()
        val first = PerceptualHash.of(frame(1))
        guard.remember(first)

        assertThat(guard.isDuplicate(PerceptualHash.of(frame(1, shift = 10)))).isTrue()
        assertThat(guard.isDuplicate(PerceptualHash.of(frame(3)))).isFalse()
    }

    @Test
    fun the_guard_only_remembers_the_last_few_pages() {
        val guard = DuplicateGuard(window = 2)
        val hashes = (1..3).map { PerceptualHash.of(frame(it)) }
        hashes.forEach { guard.remember(it) }

        // The first page has dropped out of a window of two, so putting it back is a new page.
        assertThat(guard.isDuplicate(hashes[0])).isFalse()
        assertThat(guard.isDuplicate(hashes[2])).isTrue()
    }

    @Test
    fun forgetting_the_last_page_lets_it_be_scanned_again() {
        val guard = DuplicateGuard()
        val page = PerceptualHash.of(frame(4))
        guard.remember(page)

        guard.forgetLast()

        assertThat(guard.isDuplicate(page)).isFalse()
    }

    @Test
    fun the_policy_waits_for_the_top_of_the_climb_and_fires_there() {
        val policy = ContinuousPolicy(minFrames = 3, maxFrames = 12)
        // Sharpness climbs, peaks at the sixth frame and falls away.
        val sharpness = listOf(0.30f, 0.45f, 0.60f, 0.75f, 0.90f, 0.95f, 0.94f, 0.80f)

        val fired = sharpness.indexOfFirst { policy.onFrame(good = true, sharpness = it) }

        // It does not fire at the third frame, while the page is still getting sharper, and it fires on the first frame
        // that stops improving: the seventh, at 0.94, within the tolerance of the 0.95 best.
        assertThat(fired).isEqualTo(6)
    }

    @Test
    fun the_policy_does_not_wait_for_ever_on_a_page_that_keeps_climbing() {
        val policy = ContinuousPolicy(minFrames = 3, maxFrames = 6)

        val fired = (1..20).map { it * 0.04f }.indexOfFirst { policy.onFrame(good = true, sharpness = it) }

        assertThat(fired).isEqualTo(5)
    }

    @Test
    fun a_frame_that_is_not_good_starts_the_wait_again() {
        val policy = ContinuousPolicy(minFrames = 2, maxFrames = 12)
        assertThat(policy.onFrame(good = true, sharpness = 0.9f)).isFalse()
        assertThat(policy.onFrame(good = false, sharpness = 0.9f)).isFalse()

        // Two good frames are needed again, not one.
        assertThat(policy.onFrame(good = true, sharpness = 0.9f)).isFalse()
        assertThat(policy.onFrame(good = true, sharpness = 0.9f)).isTrue()
    }
}
