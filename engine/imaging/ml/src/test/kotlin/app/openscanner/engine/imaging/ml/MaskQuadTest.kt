// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.min

/** The outline read off a page mask, and the cover score (S4), on masks whose page is known exactly. */
class MaskQuadTest {
    private val n = 96

    /** A page seen at an angle, in fractions of a 640 x 480 picture. */
    private val page = listOf(Point(0.22f, 0.18f), Point(0.81f, 0.25f), Point(0.76f, 0.86f), Point(0.17f, 0.79f))

    /** Logits as a network gives them: the signed distance to the page's edge in cells, positive inside. */
    private fun logits(poly: List<Point>, cut: (Float, Float) -> Boolean = { _, _ -> false }): FloatArray =
        FloatArray(n * n) { i ->
            val x = (i % n + 0.5f) / n
            val y = (i / n + 0.5f) / n
            if (cut(x, y)) return@FloatArray -4f
            var d = Float.MAX_VALUE
            for (k in 0 until 4) {
                val a = poly[k]
                val b = poly[(k + 1) % 4]
                val len = hypot(b.x - a.x, b.y - a.y)
                d = min(d, ((b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)) / len * n)
            }
            d
        }

    /** The worst corner's distance from [truth], in grid cells. */
    private fun cells(q: Quad, truth: List<Point>) = q.points.zip(truth).maxOf { (p, t) -> hypot(p.x - t.x, p.y - t.y) * n }

    @Test
    fun a_clean_mask_gives_the_page_corners_in_order() {
        val q = MaskQuad.quad(logits(page), n, 640, 480)!!
        assertThat(cells(q, page)).isLessThan(0.35f)
    }

    @Test
    fun a_corner_the_mask_misses_comes_back_where_its_sides_meet() {
        // A thumb over the bottom-right corner: the mask has a bite out of it there (Python reference: 0.23 cells).
        val bitten = logits(page) { x, y -> hypot(x - 0.76f, y - 0.86f) < 0.07f }
        val q = MaskQuad.quad(bitten, n, 640, 480)!!
        assertThat(cells(q, page)).isLessThan(1f)
    }

    @Test
    fun the_biggest_piece_is_the_page_and_a_scrap_elsewhere_is_ignored() {
        val scrap = listOf(Point(0.88f, 0.02f), Point(0.98f, 0.02f), Point(0.98f, 0.12f), Point(0.88f, 0.12f))
        val main = logits(page)
        val other = logits(scrap)
        val both = FloatArray(n * n) { maxOf(main[it], other[it]) }
        assertThat(cells(MaskQuad.quad(both, n, 640, 480)!!, page)).isLessThan(0.35f)
    }

    @Test
    fun no_page_or_a_speck_gives_nothing() {
        assertThat(MaskQuad.quad(FloatArray(n * n) { -3f }, n, 640, 480)).isNull()
        val speck = listOf(Point(0.5f, 0.5f), Point(0.55f, 0.5f), Point(0.55f, 0.55f), Point(0.5f, 0.55f))
        assertThat(MaskQuad.quad(logits(speck), n, 640, 480)).isNull()
    }

    @Test
    fun the_hull_is_cut_to_four_sides_keeping_a_rectangle_whose_corners_were_chamfered() {
        val octagon = listOf(
            doubleArrayOf(2.0, 0.0), doubleArrayOf(8.0, 0.0), doubleArrayOf(10.0, 2.0), doubleArrayOf(10.0, 6.0),
            doubleArrayOf(8.0, 8.0), doubleArrayOf(2.0, 8.0), doubleArrayOf(0.0, 6.0), doubleArrayOf(0.0, 2.0),
        )
        val four = MaskQuad.order(MaskQuad.toFour(octagon)!!)
        val expected = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(10.0, 0.0), doubleArrayOf(10.0, 8.0), doubleArrayOf(0.0, 8.0))
        four.zip(expected).forEach { (p, e) -> assertThat(hypot(p[0] - e[0], p[1] - e[1])).isLessThan(1e-9) }
    }

    @Test
    fun the_page_covers_its_own_mask_better_than_an_outline_with_a_corner_flown_off() {
        val p = MaskQuad.probabilities(logits(page), n)
        val right = Quad(page[0], page[1], page[2], page[3])
        val flown = Quad(page[0], page[1], Point(0.95f, 0.98f), page[3])
        val onPage = MaskQuad.cover(p, n, right)
        assertThat(onPage).isGreaterThan(0.94) // Python reference 0.946; the flown one 0.863
        assertThat(MaskQuad.cover(p, n, flown)).isLessThan(onPage - 0.05)
        // Either winding scores the same.
        assertThat(MaskQuad.cover(p, n, Quad(page[3], page[2], page[1], page[0]))).isWithin(1e-9).of(onPage)
    }
}
