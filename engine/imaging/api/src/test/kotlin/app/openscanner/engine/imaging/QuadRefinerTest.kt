// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot

class QuadRefinerTest {
    private val w = 1200
    private val h = 900

    /** The page's real corners, in pixels: a sheet seen at an angle. */
    private val truth = listOf(
        Point(310f, 120f),
        Point(905f, 170f),
        Point(870f, 800f),
        Point(260f, 760f),
    )

    /**
     * A light page on a grainy mid-grey table, with lines of dark text inside its margins. The text makes steps stronger than
     * the page's own edge, which is what a side must not snap onto.
     */
    private fun scene(ruledBox: Boolean = false): LumaImage {
        val pixels = ByteArray(w * h)
        val grain = java.util.Random(0)
        val text = shrink(truth, 45f)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = x + 0.5f
                val py = y + 0.5f
                var v = if (inside(px, py, truth)) 225 else 90 + grain.nextInt(21)
                if (inside(px, py, text) && (y / 6) % 5 == 0 && x % 9 < 6) v = 60
                pixels[y * w + x] = v.toByte()
            }
        }
        if (ruledBox) {
            // A printed frame 25 px inside the page edge, as forms and posters have.
            val inner = shrink(truth, 25f)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val px = x + 0.5f
                    val py = y + 0.5f
                    if (inside(px, py, inner) && !inside(px, py, shrink(truth, 29f))) pixels[y * w + x] = 30
                }
            }
        }
        return LumaImage(w, h, pixels)
    }

    private fun inside(x: Float, y: Float, poly: List<Point>): Boolean = (0 until 4).all { i ->
        val a = poly[i]
        val b = poly[(i + 1) % 4]
        (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
    }

    private fun shrink(poly: List<Point>, by: Float): List<Point> {
        val cx = poly.map { it.x }.average().toFloat()
        val cy = poly.map { it.y }.average().toFloat()
        return poly.map { p ->
            val d = hypot(p.x - cx, p.y - cy)
            Point(p.x + (cx - p.x) * by * 1.4f / d, p.y + (cy - p.y) * by * 1.4f / d)
        }
    }

    private fun fractions(points: List<Point>) =
        Quad(points[0], points[1], points[2], points[3]).let { q ->
            Quad.fromFloats(FloatArray(8) { i -> if (i % 2 == 0) q.toFloats()[i] / w else q.toFloats()[i] / h })
        }

    /** The worst corner's distance from the truth, in pixels. */
    private fun error(quad: Quad): Float = quad.points.zip(truth).maxOf { (p, t) -> hypot(p.x * w - t.x, p.y * h - t.y) }

    /** The detector's kind of answer: every corner a couple of percent off, in different directions. */
    private val rough = fractions(
        listOf(Point(290f, 140f), Point(930f, 150f), Point(850f, 825f), Point(275f, 735f)),
    )

    @Test
    fun a_rough_outline_lands_on_the_page_edges() {
        assertThat(error(rough)).isGreaterThan(25f)
        assertThat(error(QuadRefiner.refine(scene(), rough))).isLessThan(2.5f)
    }

    @Test
    fun a_frame_printed_inside_the_page_is_not_taken_for_its_edge() {
        assertThat(error(QuadRefiner.refine(scene(ruledBox = true), rough))).isLessThan(2.5f)
    }

    @Test
    fun a_plain_picture_keeps_the_detector_outline() {
        val flat = LumaImage(w, h, ByteArray(w * h) { 128.toByte() })
        assertThat(QuadRefiner.refine(flat, rough)).isEqualTo(rough)
    }

    @Test
    fun an_exact_outline_stays_where_it_is() {
        assertThat(error(QuadRefiner.refine(scene(), fractions(truth)))).isLessThan(2.5f)
    }
}
