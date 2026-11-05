// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

/**
 * The rescue on a drawn page. The expected figures for [scene] come from the reference (`audit/S3-work/six_final.py`, `fan.py`), which
 * is what was measured on photographs, so these tests also hold the port to it.
 */
class OutlineRescueTest {
    private val w = 640
    private val h = 480

    /** The page's true corners, and an outline with its bottom-right corner flown off. */
    private val page = floatArrayOf(150f, 90f, 470f, 110f, 450f, 400f, 130f, 380f)
    private val flown = floatArrayOf(150f, 90f, 470f, 110f, 560f, 450f, 130f, 380f)

    /** The same light page on a darker table, with a faint regular grain. */
    private fun scene(): LumaImage {
        val pixels = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var v = if (inside(x + 0.5f, y + 0.5f, page)) 225 else 70
                if ((x * 7 + y * 13) % 31 == 0) v = minOf(255, v + 9)
                pixels[y * w + x] = v.toByte()
            }
        }
        return LumaImage(w, h, pixels)
    }

    private fun inside(x: Float, y: Float, q: FloatArray) = (0 until 4).all { i ->
        val ax = q[i * 2]
        val ay = q[i * 2 + 1]
        val bx = q[(i + 1) % 4 * 2]
        val by = q[(i + 1) % 4 * 2 + 1]
        (bx - ax) * (y - ay) - (by - ay) * (x - ax) >= 0f
    }

    /** The scene in colour: a yellow page on a green table of the same brightness, which grey cannot tell apart. */
    private fun yellowOnGreen(): StillColour {
        val pixels = IntArray(w * h) { i ->
            val x = i % w + 0.5f
            val y = i / w + 0.5f
            if (inside(x, y, page)) 0xFFD8C040.toInt() else 0xFF50C850.toInt()
        }
        return StillColour(w, h, pixels)
    }

    @Test
    fun an_outline_on_the_page_shows_all_four_sides_and_is_not_doubted() {
        val look = OutlineRescue.Look(scene())
        assertThat(OutlineRescue.sideSupport(look, page).toList()).containsExactly(1f, 1f, 1f, 1f)
        assertThat(OutlineRescue.isDoubted(look, page)).isFalse()
        assertThat(OutlineRescue.offers(look, page)).isEmpty()
    }

    @Test
    fun the_two_sides_a_flown_corner_ends_show_no_edge() {
        val support = OutlineRescue.sideSupport(OutlineRescue.Look(scene()), flown)
        assertThat(support[0]).isEqualTo(1f)
        assertThat(support[1]).isEqualTo(0f)
        assertThat(support[2]).isWithin(0.04f).of(0.125f)
        assertThat(support[3]).isEqualTo(1f)
    }

    @Test
    fun the_fan_finds_the_corner_again_and_leaves_the_others_where_they_were() {
        val offers = OutlineRescue.offers(OutlineRescue.Look(scene()), flown)
        assertThat(offers).isNotEmpty()
        val best = offers.first()
        for (i in listOf(0, 1, 2, 3, 6, 7)) assertThat(best[i]).isEqualTo(flown[i])
        // The reference puts it at (451.6, 396.8), two or three pixels off the true corner; the corner model and the fit do the rest.
        assertThat(abs(best[4] - 450f)).isLessThan(5f)
        assertThat(abs(best[5] - 400f)).isLessThan(5f)
    }

    @Test
    fun at_most_the_best_three_offers_go_on() {
        val look = OutlineRescue.Look(scene())
        val shifted = (0 until 5).map { i -> FloatArray(8) { page[it] + i * 12f } }
        val kept = OutlineRescue.bestOffers(look, shifted)
        assertThat(kept).hasSize(OutlineRescue.OFFERS_KEPT)
        assertThat(kept.first()).isEqualTo(shifted.first())
    }

    @Test
    fun the_evidence_prefers_the_page_to_the_flown_outline_by_more_than_the_margin() {
        val evidence = OutlineRescue.Evidence(yellowOnGreen())
        val right = evidence.of(page)!!
        val wrong = evidence.of(flown)!!
        assertThat(OutlineRescue.gain(right, wrong)).isGreaterThan(OutlineRescue.SWITCH_MARGIN)
        assertThat(OutlineRescue.gain(wrong, right)).isLessThan(0f)
    }

    @Test
    fun colour_shows_a_side_that_grey_of_the_same_brightness_does_not() {
        val right = OutlineRescue.Evidence(yellowOnGreen()).of(page)!!
        assertThat(right[0]).isEqualTo(1f)
        assertThat(right[1]).isEqualTo(1f)
    }

    @Test
    fun lab_matches_the_reference_for_plain_colours() {
        val white = OutlineRescue.lab(255, 255, 255)
        assertThat(white[0]).isWithin(0.1f).of(100f)
        assertThat(white[1]).isWithin(0.1f).of(0f)
        val red = OutlineRescue.lab(255, 0, 0)
        assertThat(red[0]).isWithin(0.2f).of(53.24f)
        assertThat(red[1]).isWithin(0.3f).of(80.09f)
        assertThat(red[2]).isWithin(0.3f).of(67.2f)
    }

    @Test
    fun a_quad_that_cannot_be_a_page_is_not_offered() {
        assertThat(OutlineRescue.isPlausible(page, w, h)).isTrue()
        val sliver = floatArrayOf(100f, 100f, 500f, 100f, 500f, 110f, 100f, 110f)
        assertThat(OutlineRescue.isPlausible(sliver, w, h)).isFalse()
        val bowTie = floatArrayOf(150f, 90f, 470f, 110f, 130f, 380f, 450f, 400f)
        assertThat(OutlineRescue.isPlausible(bowTie, w, h)).isFalse()
    }

    @Test
    fun corners_that_say_nothing_about_the_focal_length_score_the_middle() {
        val square = floatArrayOf(100f, 100f, 300f, 100f, 300f, 300f, 100f, 300f)
        assertThat(OutlineRescue.focalPlausibility(square, w, h)).isEqualTo(0.5f)
    }

    @Test
    fun the_colour_kept_is_shrunk_to_the_size_the_evidence_was_measured_at() {
        val large = StillColour.of(IntArray(1280 * 960) { 0xFF808080.toInt() }, 1280, 960)
        assertThat(large.width).isEqualTo(StillColour.EDGE)
        assertThat(large.height).isEqualTo(480)
        assertThat(large.argb[0]).isEqualTo(0xFF808080.toInt())
    }
}
