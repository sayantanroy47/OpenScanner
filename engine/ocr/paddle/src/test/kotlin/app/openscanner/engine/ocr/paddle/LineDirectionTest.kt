// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.engine.ocr.ReadingOrder
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The page-wide direction of the lines and the reading frame built on it (A3-001, round 3). Pure geometry: no model is run.
 */
class LineDirectionTest {
    private fun line(cx: Float, cy: Float, ux: Float, uy: Float, length: Float = 200f, height: Float = 20f) =
        OrientedRect(Pt(cx, cy), Pt(ux, uy), Pt(-uy, ux), length / 2f, height / 2f)

    @Test
    fun horizontal_lines_run_rightwards() {
        val d = LineDirection.dominant(listOf(line(100f, 50f, 1f, 0f), line(100f, 90f, 1f, 0f)))
        assertThat(d.x).isWithin(1e-4f).of(1f)
        assertThat(d.y).isWithin(1e-4f).of(0f)
        assertThat(LineDirection.quarterTurn(d)).isEqualTo(0)
    }

    @Test
    fun a_line_guessed_the_other_way_counts_the_same_and_is_turned_to_agree() {
        // A page on its side: the box guesses gave one line pointing down and one pointing up.
        val lines = listOf(line(50f, 100f, 0f, 1f), line(90f, 100f, 0f, -1f))
        val d = LineDirection.dominant(lines)
        assertThat(d.x).isWithin(1e-3f).of(0f)
        assertThat(d.y).isWithin(1e-3f).of(1f)
        val aligned = LineDirection.aligned(lines, d)
        assertThat(aligned.map { it.u.y }).containsExactly(1f, 1f)
        assertThat(LineDirection.quarterTurn(d)).isEqualTo(90)
    }

    @Test
    fun a_turned_line_keeps_its_box_and_runs_the_other_way() {
        val rect = line(100f, 50f, 1f, 0f)
        val turned = rect.reversed()
        assertThat(turned.u.x).isEqualTo(-1f)
        assertThat(turned.u.y).isWithin(1e-6f).of(0f)
        // The corners are the same four points, starting from the other end: its top-left is the original's bottom-right.
        val start = turned.corners().first()
        assertThat(start.x).isWithin(1e-3f).of(rect.corners()[2].x)
        assertThat(start.y).isWithin(1e-3f).of(rect.corners()[2].y)
        assertThat(turned.length).isEqualTo(rect.length)
        assertThat(turned.height).isEqualTo(rect.height)
    }

    @Test
    fun the_turn_of_each_direction() {
        assertThat(LineDirection.quarterTurn(Pt(-1f, 0f))).isEqualTo(180)
        assertThat(LineDirection.quarterTurn(Pt(0f, -1f))).isEqualTo(270)
        assertThat(LineDirection.quarterTurn(Pt(0.999f, 0.04f))).isEqualTo(0)
    }

    @Test
    fun an_upside_down_page_is_read_from_the_top_of_its_text() {
        // Three lines of an upside-down page: the first line of the text is the lowest one on the picture.
        val first = line(500f, 900f, -1f, 0f)
        val second = line(500f, 860f, -1f, 0f)
        val third = line(500f, 820f, -1f, 0f)
        val boxes = listOf(third, first, second).map { LineDirection.readingBox(it, Pt(-1f, 0f), 1000f) }
        val order = ReadingOrder.blocks(boxes).flatMap { it.lines }
        assertThat(order).containsExactly(1, 2, 0).inOrder()
    }

    @Test
    fun an_upright_page_keeps_the_pictures_own_frame() {
        val box = LineDirection.readingBox(line(100f, 50f, 1f, 0f), Pt(1f, 0f), 1000f)
        assertThat(box.left).isWithin(1e-5f).of(0f)
        assertThat(box.top).isWithin(1e-5f).of(0.04f)
        assertThat(box.right).isWithin(1e-5f).of(0.2f)
        assertThat(box.bottom).isWithin(1e-5f).of(0.06f)
    }

    @Test
    fun the_page_is_turned_only_when_the_other_way_reads_clearly_better() {
        assertThat(PaddlePipeline.readsBetterTurned(listOf(0.42f, 0.45f), listOf(0.97f, 0.99f))).isTrue()
        assertThat(PaddlePipeline.readsBetterTurned(listOf(0.80f, 0.82f), listOf(0.85f, 0.86f))).isFalse()
        assertThat(PaddlePipeline.readsBetterTurned(listOf(0.99f), listOf(0.40f))).isFalse()
        assertThat(PaddlePipeline.readsBetterTurned(emptyList(), emptyList())).isFalse()
        // Nonsense both ways (a script the model does not have): a little less nonsense turned is not a turned page.
        assertThat(PaddlePipeline.readsBetterTurned(listOf(0.40f, 0.42f), listOf(0.55f, 0.56f))).isFalse()
    }

    @Test
    fun a_long_line_outweighs_specks_read_as_single_letters() {
        // Mendeley photo 25 (the device pass's upside-down worksheet): one readable heading, then a dash and two specks.
        val forward = listOf(0.309f, 0.491f, 0.862f, 0.227f)
        val back = listOf(0.957f, 0.463f, 0.225f, 0.298f)
        val lengths = listOf(1110f, 287f, 98f, 88f)

        assertThat(PaddlePipeline.readsBetterTurned(forward, back)).isFalse()
        assertThat(PaddlePipeline.readsBetterTurned(forward, back, lengths)).isTrue()
        assertThat(PaddlePipeline.weighted(listOf(1f, 0f), listOf(3f, 1f))).isWithin(1e-6f).of(0.75f)
    }
}
