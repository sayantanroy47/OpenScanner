// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class DeskewTest {
    private val w = 480
    private val h = 640

    /** Ruled text lines, each a run of short ink dashes, the whole page turned clockwise by [degrees]. */
    private fun page(degrees: Double): LumaImage {
        val radians = Math.toRadians(degrees)
        val c = cos(radians)
        val s = sin(radians)
        val pixels = ByteArray(w * h) { 235.toByte() }
        for (line in 0 until 28) {
            val y0 = 70.0 + line * 18.0
            for (dash in 0 until 40) {
                val x0 = 50.0 + dash * 9.2
                for (dx in 0 until 6) {
                    for (dy in 0 until 4) {
                        // Turn the point about the page centre by `degrees` clockwise (y grows downward).
                        val px = x0 + dx - w / 2.0
                        val py = y0 + dy - h / 2.0
                        val x = (px * c - py * s + w / 2.0).toInt()
                        val y = (px * s + py * c + h / 2.0).toInt()
                        if (x in 0 until w && y in 0 until h) pixels[y * w + x] = 40
                    }
                }
            }
        }
        return LumaImage(w, h, pixels)
    }

    @Test
    fun a_level_page_needs_no_turn() {
        assertThat(Deskew.estimate(page(0.0))).isNull()
    }

    @Test
    fun a_page_tilted_clockwise_is_turned_back_counter_clockwise() {
        // The page is turned 4 degrees clockwise, so levelling it is a turn of about -4.
        val turn = Deskew.estimate(page(4.0))!!
        assertThat(turn).isWithin(0.6f).of(-4f)
    }

    @Test
    fun a_page_tilted_the_other_way_is_turned_the_other_way() {
        val turn = Deskew.estimate(page(-6.0))!!
        assertThat(turn).isWithin(0.7f).of(6f)
    }

    @Test
    fun a_blank_page_has_nothing_to_deskew() {
        assertThat(Deskew.estimate(LumaImage(w, h, ByteArray(w * h) { 240.toByte() }))).isNull()
    }

    @Test
    fun a_tilt_beyond_the_small_angle_is_not_this_jobs_to_fix() {
        val turn = Deskew.estimate(page(25.0))
        // Whatever it says, it never asks for more than the limit.
        if (turn != null) assertThat(kotlin.math.abs(turn)).isAtMost(Deskew.MAX_DEGREES)
    }

    @Test
    fun a_profile_still_rising_at_the_end_of_the_search_is_not_a_tilt() {
        // Ink in one tall diagonal band: the row profile only gets sharper the further it is turned, so its best score is at
        // the end of the search, which is not a tilt of text lines.
        val pixels = ByteArray(w * h) { 235.toByte() }
        for (y in 0 until h) {
            for (x in 0 until w) if (kotlin.math.abs(x - (w / 2 + (y - h / 2) * 3)) < 30) pixels[y * w + x] = 40
        }
        val turn = Deskew.estimate(LumaImage(w, h, pixels))
        if (turn != null) assertThat(kotlin.math.abs(turn)).isLessThan(Deskew.MAX_DEGREES - 0.1f)
    }
}
