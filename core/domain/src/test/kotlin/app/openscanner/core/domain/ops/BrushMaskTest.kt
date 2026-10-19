// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which pixels a set of brush strokes covers, for the blur brush and the eraser alike (FR-EDT-018). */
class BrushMaskTest {
    private fun stroke(radius: Int, vararg points: Pair<Int, Int>) = BrushStroke(radius, points.toList())

    @Test
    fun a_stroke_covers_the_pixels_under_it_and_nothing_far_away() {
        // A 200 by 100 picture: a radius of 50 thousandths is 10 pixels, centred on the middle.
        val mask = BrushMask.paint(listOf(stroke(50, 500 to 500)), 200, 100)!!

        assertThat(mask[50 * 200 + 100]).isTrue()
        assertThat(mask[0]).isFalse()
        assertThat(mask[99 * 200 + 199]).isFalse()
    }

    @Test
    fun no_strokes_give_no_mask() {
        assertThat(BrushMask.paint(emptyList(), 50, 50)).isNull()
    }

    @Test
    fun a_path_is_covered_all_along_with_no_gap() {
        // A horizontal path across the middle of a 200 by 100 picture, four pixels wide.
        val mask = BrushMask.paint(listOf(stroke(20, 100 to 500, 900 to 500)), 200, 100)!!

        for (x in 25 until 175) assertThat(mask[49 * 200 + x]).isTrue()
    }

    @Test
    fun a_single_point_still_covers_a_disc() {
        // A 100 by 100 picture: a radius of 100 thousandths is 10 pixels, so about 300 pixels are under the brush.
        val mask = BrushMask.paint(listOf(stroke(100, 500 to 500)), 100, 100)!!
        val covered = mask.count { it }

        assertThat(mask[50 * 100 + 50]).isTrue()
        assertThat(covered).isIn(250..400)
    }

    @Test
    fun a_stroke_at_the_bottom_right_corner_covers_the_last_pixel() {
        val mask = BrushMask.paint(listOf(stroke(1, 1000 to 1000)), 10, 10)!!

        assertThat(mask[9 * 10 + 9]).isTrue()
        assertThat(mask[0]).isFalse()
    }

    @Test
    fun a_one_pixel_picture_is_covered_by_any_stroke() {
        val mask = BrushMask.paint(listOf(stroke(1, 0 to 0)), 1, 1)!!

        assertThat(mask).asList().containsExactly(true)
    }

    @Test
    fun the_bounds_of_a_mask_hold_every_covered_pixel_and_an_empty_mask_has_none() {
        val mask = BooleanArray(10 * 10)
        mask[4 * 10 + 3] = true
        mask[9 * 10 + 7] = true

        assertThat(BrushMask.bounds(mask, 10, 10)!!.toList()).containsExactly(3, 4, 7, 9).inOrder()
        assertThat(BrushMask.bounds(BooleanArray(10 * 10), 10, 10)).isNull()
    }

    @Test
    fun the_bounds_of_one_stroke_contain_its_whole_disc() {
        val mask = BrushMask.paint(listOf(stroke(50, 500 to 500)), 200, 100)!!

        val box = BrushMask.bounds(mask, 200, 100)!!

        assertThat(box[0]).isLessThan(100)
        assertThat(box[2]).isGreaterThan(100)
        assertThat(box[1]).isLessThan(50)
        assertThat(box[3]).isGreaterThan(50)
    }
}
