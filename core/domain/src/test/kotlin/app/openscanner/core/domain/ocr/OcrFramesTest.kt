// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which recipes a corrected text's boxes can be carried across (A3-010). */
class OcrFramesTest {
    private val crop = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))

    @Test
    fun an_untouched_page_is_the_whole_frame_turned_by_nothing() {
        val frame = OcrFrames.of(Recipe())!!

        assertThat(frame.corners).isNull()
        assertThat(frame.rotation).isEqualTo(0)
    }

    @Test
    fun a_crop_and_a_turn_are_recorded_with_their_corners_in_order() {
        val frame = OcrFrames.of(Recipe(quad = crop, rotation = 90))!!

        assertThat(frame.corners).containsExactly(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f)).inOrder()
        assertThat(frame.rotation).isEqualTo(90)
    }

    @Test
    fun a_negative_turn_is_the_same_quarter_turn_as_its_positive_one() {
        assertThat(OcrFrames.of(Recipe(rotation = -90))!!.rotation).isEqualTo(270)
    }

    @Test
    fun a_crop_that_is_the_whole_frame_is_no_crop() {
        assertThat(OcrFrames.of(Recipe(quad = Quad.FULL))!!.corners).isNull()
    }

    @Test
    fun a_crop_with_a_half_turn_keeps_both_steps_of_the_frame() {
        val frame = OcrFrames.of(Recipe(quad = crop, rotation = 180))!!

        assertThat(frame.corners).hasSize(4)
        assertThat(frame.rotation).isEqualTo(180)
    }

    @Test
    fun a_straightening_has_no_frame_because_it_is_not_a_quarter_turn() {
        assertThat(OcrFrames.of(Recipe(straighten = 1.5f))).isNull()
    }

    @Test
    fun a_paper_composition_has_no_frame() {
        assertThat(OcrFrames.of(Recipe(pageSize = PageSize(preset = PaperPreset.A4)))).isNull()
    }
}
