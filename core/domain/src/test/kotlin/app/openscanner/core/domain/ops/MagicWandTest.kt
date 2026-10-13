// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The eraser's magic wand (M1 1.19-02). */
class MagicWandTest {
    private val paper = 0xFFF2F0EA.toInt()
    private val ink = 0xFF2040A0.toInt()

    /** A 200 x 200 page with a blue blot at 60..100 x 80..120, and a second blot at 150..170 x 20..40 not touching it. */
    private val page = IntArray(200 * 200) { i ->
        val x = i % 200
        val y = i / 200
        when {
            x in 60..100 && y in 80..120 -> ink
            x in 150..170 && y in 20..40 -> ink
            else -> paper
        }
    }

    @Test
    fun a_tap_on_a_blot_covers_that_blot_and_not_the_other() {
        val strokes = MagicWand.select(200, 200, page, seedX = 400, seedY = 500)

        assertThat(strokes).isNotEmpty()
        val xs = strokes.flatMap { s -> s.points.map { it.first } }
        val ys = strokes.flatMap { s -> s.points.map { it.second } }
        // In thousandths: the blot is 300..503 across and 402..603 down.
        assertThat(xs.min()).isAtLeast(290)
        assertThat(xs.max()).isAtMost(510)
        assertThat(ys.min()).isAtLeast(395)
        assertThat(ys.max()).isAtMost(610)
        // Nothing reaches the other blot.
        assertThat(xs.any { it > 700 }).isFalse()
    }

    @Test
    fun a_tap_on_the_paper_selects_too_much_and_gives_nothing() {
        assertThat(MagicWand.select(200, 200, page, seedX = 10, seedY = 10)).isEmpty()
    }

    @Test
    fun the_strokes_round_trip_through_the_recipe_text() {
        val strokes = MagicWand.select(200, 200, page, seedX = 400, seedY = 500)

        val text = BrushPaths.encode(strokes)

        assertThat(text.length).isLessThan(BrushPaths.MAX_LENGTH)
        assertThat(BrushPaths.decode(text)).hasSize(strokes.size)
    }
}
