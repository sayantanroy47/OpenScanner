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
        assertThat(turn).isWithin(0.05f).of(-4f)
    }

    @Test
    fun a_page_tilted_the_other_way_is_turned_the_other_way() {
        val turn = Deskew.estimate(page(-6.0))!!
        assertThat(turn).isWithin(0.05f).of(6f)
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

    @Test
    fun a_small_tilt_is_levelled_too() {
        // The whole-row profile always favoured "no turn", so a page 1.5 degrees off was left as it was (R4 F1).
        assertThat(Deskew.estimate(page(1.5))!!).isWithin(0.05f).of(-1.5f)
        assertThat(Deskew.estimate(page(0.7))!!).isWithin(0.05f).of(-0.7f)
    }

    @Test
    fun a_tilt_past_ten_degrees_is_levelled() {
        assertThat(Deskew.estimate(page(12.0))!!).isWithin(0.05f).of(-12f)
    }

    @Test
    fun the_answers_match_the_measured_python_copy() {
        // The numbers are the measured Python copy's (R4 F1 `deskew.new`) on the same generated pages.
        val fixtures = mapOf(0.7 to -0.69927f, 1.5 to -1.49880f, -2.3 to 2.29882f, 4.0 to -3.99960f, -6.0 to 5.99922f, 12.0 to -11.99913f)
        for ((degrees, expected) in fixtures) assertThat(Deskew.estimate(page(degrees))!!).isWithin(0.002f).of(expected)
    }

    /** Ruled lines as [page] makes them, the top half's turned by [topDegrees] and the bottom half's by [bottomDegrees]. */
    private fun splitPage(topDegrees: Double, bottomDegrees: Double): LumaImage {
        val pixels = ByteArray(w * h) { 235.toByte() }
        for (line in 0 until 28) {
            val y0 = 70.0 + line * 18.0
            val radians = Math.toRadians(if (y0 < h / 2.0) topDegrees else bottomDegrees)
            val c = cos(radians)
            val s = sin(radians)
            for (dash in 0 until 40) {
                val x0 = 50.0 + dash * 9.2
                for (dx in 0 until 6) {
                    for (dy in 0 until 4) {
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
    fun each_quarter_of_the_page_is_measured_on_its_own() {
        // The gate's measure: a page whose bottom lines lean 0.8 degrees while its top lines are level. The numbers are the measured
        // Python copy's (R4 F1 `deskew.bands`); the gate refuses a small turn whose quarters do not agree with it.
        val quarters = Deskew.quarterAngles(splitPage(0.0, 0.8), -0.39361)
        val expected = listOf(-0.01861, -0.01861, -0.78444, -0.79216)
        assertThat(quarters).hasSize(4)
        quarters.zip(expected).forEach { (got, want) -> assertThat(got!!).isWithin(0.002).of(want) }
    }
}
