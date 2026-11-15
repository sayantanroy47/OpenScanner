// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot

class OutlineCheckTest {
    private val w = 1200
    private val h = 900
    private val truth = listOf(Point(310f, 120f), Point(905f, 170f), Point(870f, 800f), Point(260f, 760f))

    /** A light page on a grainy table, with lines of text: the scene QuadRefinerTest uses. */
    private fun scene(): LumaImage {
        val pixels = ByteArray(w * h)
        val grain = java.util.Random(0)
        val text = grown(truth, -45f)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var v = if (inside(x + 0.5f, y + 0.5f, truth)) 225 else 90 + grain.nextInt(21)
                if (inside(x + 0.5f, y + 0.5f, text) && (y / 6) % 5 == 0 && x % 9 < 6) v = 60
                pixels[y * w + x] = v.toByte()
            }
        }
        return LumaImage(w, h, pixels)
    }

    private fun inside(x: Float, y: Float, poly: List<Point>) = (0 until 4).all { i ->
        val a = poly[i]
        val b = poly[(i + 1) % 4]
        (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
    }

    /** [poly] pushed out from its centre by [by] (in by * 1.4 pixels along each corner's diagonal); negative shrinks. */
    private fun grown(poly: List<Point>, by: Float): List<Point> {
        val cx = poly.map { it.x }.average().toFloat()
        val cy = poly.map { it.y }.average().toFloat()
        return poly.map { p ->
            val d = hypot(p.x - cx, p.y - cy)
            Point(p.x - (cx - p.x) * by * 1.4f / d, p.y - (cy - p.y) * by * 1.4f / d)
        }
    }

    private fun quad(points: List<Point>) = Quad(
        Point(points[0].x / w, points[0].y / h),
        Point(points[1].x / w, points[1].y / h),
        Point(points[2].x / w, points[2].y / h),
        Point(points[3].x / w, points[3].y / h),
    )

    @Test
    fun the_page_on_its_own_edges_is_not_doubtful() {
        val detected = quad(truth.mapIndexed { i, p -> Point(p.x + if (i % 2 == 0) 8f else -6f, p.y + if (i < 2) -6f else 5f) })
        val page = quad(truth)
        val (support, weakest) = OutlineCheck.edgeSupport(scene(), page)
        assertThat(support).isAtLeast(0.95f)
        assertThat(weakest).isAtLeast(0.9f)
        assertThat(OutlineCheck.isDoubtful(scene(), detected, page, page)).isFalse()
    }

    @Test
    fun an_outline_out_on_the_table_is_doubtful() {
        // 120 px outside the page all round: no page edge anywhere along it.
        val wrong = quad(grown(truth, 120f))
        val (support, weakest) = OutlineCheck.edgeSupport(scene(), wrong)
        assertThat(support).isLessThan(0.1f)
        assertThat(weakest).isLessThan(0.1f)
        assertThat(OutlineCheck.isDoubtful(scene(), wrong, wrong, wrong)).isTrue()
        // Without the corner model the weakest side alone decides, and it says the same.
        assertThat(OutlineCheck.isDoubtful(scene(), wrong, null, wrong)).isTrue()
    }

    @Test
    fun the_score_rises_with_the_corner_models_move_and_falls_with_edge_support() {
        assertThat(OutlineCheck.score(0.05f, 0.9f, 0.75f)).isGreaterThan(OutlineCheck.score(0.01f, 0.9f, 0.75f))
        assertThat(OutlineCheck.score(0.01f, 1f, 1f)).isLessThan(OutlineCheck.score(0.01f, 0.5f, 0.2f))
        assertThat(OutlineCheck.cornerMove(quad(truth), quad(truth), w, h)).isEqualTo(0f)
    }

    @Test
    fun a_clean_page_is_doubtful_when_the_first_look_disagreed_with_itself() {
        val page = quad(truth)
        val still = scene()
        assertThat(OutlineCheck.isDoubtful(still, page, page, page, firstSpread = 0.005f)).isFalse()
        assertThat(OutlineCheck.isDoubtful(still, page, page, page, firstSpread = OutlineCheck.SPREAD_LIMIT * 2)).isTrue()
        assertThat(OutlineCheck.isDoubtful(still, page, page, page, firstSpread = null)).isFalse()
    }
}

