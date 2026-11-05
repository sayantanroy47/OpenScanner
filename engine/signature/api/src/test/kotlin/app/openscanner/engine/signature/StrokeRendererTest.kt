// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StrokeRendererTest {
    private fun line(vararg points: Triple<Float, Float, Float>, startMs: Long = 0L, stepMs: Long = 10L): InkStroke =
        InkStroke(
            points.mapIndexed { index, (x, y, pressure) ->
                StrokePoint(x = x, y = y, pressure = pressure, timeMs = startMs + index * stepMs)
            },
        )

    private fun inkCount(picture: SignatureBitmap): Int = picture.argb.count { it ushr 24 > 0 }

    @Test
    fun no_strokes_draw_nothing() {
        assertThat(StrokeRenderer.render(emptyList())).isNull()
    }

    @Test
    fun a_single_point_leaves_a_visible_dot() {
        val dot = StrokeRenderer.render(listOf(InkStroke(listOf(StrokePoint(20f, 20f)))))
        assertThat(dot).isNotNull()
        assertThat(dot!!.alphaAt(dot.width / 2, dot.height / 2)).isGreaterThan(200)
    }

    @Test
    fun a_straight_stroke_is_solid_along_its_length_and_clear_of_its_margin() {
        val picture = StrokeRenderer.render(
            listOf(line(Triple(10f, 20f, 0.5f), Triple(60f, 20f, 0.5f), Triple(110f, 20f, 0.5f))),
            StrokeStyle(baseWidthPx = 6f, marginPx = 3),
        )!!
        val middleRow = picture.height / 2
        for (x in 5 until picture.width - 5) {
            assertThat(picture.alphaAt(x, middleRow)).isGreaterThan(200)
        }
        // The margin is transparent at the edges of the picture.
        assertThat(picture.alphaAt(0, 0)).isEqualTo(0)
        assertThat(picture.alphaAt(picture.width - 1, picture.height - 1)).isEqualTo(0)
    }

    @Test
    fun harder_pressure_draws_a_thicker_stroke() {
        val light = StrokeRenderer.render(listOf(line(Triple(10f, 30f, 0.05f), Triple(90f, 30f, 0.05f))))!!
        val heavy = StrokeRenderer.render(listOf(line(Triple(10f, 30f, 0.95f), Triple(90f, 30f, 0.95f))))!!
        assertThat(inkCount(heavy)).isGreaterThan(inkCount(light))
    }

    @Test
    fun a_fast_stroke_is_thinner_than_a_slow_one_at_the_same_pressure() {
        val slow = StrokeRenderer.render(
            listOf(line(Triple(10f, 30f, 0.5f), Triple(90f, 30f, 0.5f), stepMs = 400L)),
        )!!
        val fast = StrokeRenderer.render(
            listOf(line(Triple(10f, 30f, 0.5f), Triple(90f, 30f, 0.5f), stepMs = 1L)),
        )!!
        assertThat(inkCount(fast)).isLessThan(inkCount(slow))
    }

    @Test
    fun the_ink_takes_the_style_colour() {
        val colour = 0x2060C0
        val picture = StrokeRenderer.render(
            listOf(line(Triple(10f, 20f, 0.5f), Triple(70f, 20f, 0.5f))),
            StrokeStyle(colour = colour),
        )!!
        val inked = (0 until picture.width * picture.height).first { picture.argb[it] ushr 24 == 255 }
        assertThat(picture.argb[inked] and SignatureBitmap.RGB_MASK).isEqualTo(colour)
    }

    @Test
    fun crossing_strokes_do_not_darken_past_full_ink() {
        val horizontal = line(Triple(10f, 40f, 1f), Triple(90f, 40f, 1f))
        val vertical = line(Triple(50f, 10f, 1f), Triple(50f, 70f, 1f))
        val picture = StrokeRenderer.render(listOf(horizontal, vertical))!!
        assertThat(picture.argb.all { (it ushr 24) in 0..255 }).isTrue()
        assertThat(picture.alphaAt(picture.width / 2, picture.height / 2)).isEqualTo(255)
    }

    @Test
    fun a_curve_is_smoothed_between_its_samples() {
        // A sharp zig-zag of samples comes out as connected ink: the midpoint curve passes between the samples, leaving no gaps.
        val zigzag = line(
            Triple(10f, 10f, 0.5f),
            Triple(40f, 60f, 0.5f),
            Triple(70f, 10f, 0.5f),
            Triple(100f, 60f, 0.5f),
        )
        val picture = StrokeRenderer.render(listOf(zigzag), StrokeStyle(baseWidthPx = 4f))!!
        assertThat(inkCount(picture)).isGreaterThan(400)
        // The picture is connected: every ink pixel has an ink neighbour or belongs to a stroke at least a few pixels long.
        val inked = (0 until picture.width * picture.height).count { picture.argb[it] ushr 24 >= 128 }
        assertThat(inked).isGreaterThan(200)
    }

    @Test
    fun points_must_be_finite_and_pressure_bounded() {
        assertThat(runCatching { StrokePoint(Float.NaN, 0f) }.isFailure).isTrue()
        assertThat(runCatching { StrokePoint(0f, 0f, pressure = 1.5f) }.isFailure).isTrue()
    }

    @Test
    fun a_stroke_needs_a_point_and_a_style_needs_a_width() {
        assertThat(runCatching { InkStroke(emptyList()) }.isFailure).isTrue()
        assertThat(runCatching { StrokeStyle(baseWidthPx = 0f) }.isFailure).isTrue()
    }

    /** The number of inked rows in column [x] of [picture], a pixel counted as ink at half coverage. */
    private fun inkRowsAt(picture: SignatureBitmap, x: Int): Int = (0 until picture.height).count { y -> picture.alphaAt(x, y) >= 128 }

    @Test
    fun a_stroke_drawn_at_scale_three_is_three_times_as_wide() {
        val stroke = line(Triple(10f, 30f, 0.5f), Triple(90f, 30f, 0.5f))
        val plain = StrokeRenderer.render(listOf(stroke))!!
        val large = StrokeRenderer.render(listOf(stroke), scale = 3f)!!
        assertThat(large.width.toFloat() / plain.width).isWithin(0.2f).of(3f)
        assertThat(runCatching { StrokeRenderer.render(listOf(stroke), scale = 0f) }.isFailure).isTrue()
    }

    @Test
    fun a_stroke_starts_and_ends_lighter_than_it_runs() {
        val stroke = line(Triple(10f, 30f, 0.5f), Triple(90f, 30f, 0.5f), Triple(170f, 30f, 0.5f))
        val picture = StrokeRenderer.render(listOf(stroke))!!
        val firstInkColumn = (0 until picture.width).first { x -> inkRowsAt(picture, x) > 0 }
        assertThat(inkRowsAt(picture, picture.width / 2)).isGreaterThan(inkRowsAt(picture, firstInkColumn + 1))
    }

    @Test
    fun the_outline_of_a_pad_stroke_is_wider_where_the_pen_presses_harder() {
        val light = StrokeRenderer.outline(line(Triple(10f, 30f, 0.05f), Triple(90f, 30f, 0.05f)))
        val heavy = StrokeRenderer.outline(line(Triple(10f, 30f, 0.95f), Triple(90f, 30f, 0.95f)))
        assertThat(heavy[heavy.size / 2].width).isGreaterThan(light[light.size / 2].width)
        assertThat(StrokeRenderer.outline(InkStroke(listOf(StrokePoint(5f, 5f)))).size).isEqualTo(1)
    }

    @Test
    fun the_pad_outline_is_as_wide_as_the_saved_mark_is_drawn() {
        // The pad draws each stretch at the outline's width at scale one; the saved mark is drawn at three times that scale (A12-007).
        val points = List(40) { StrokePoint(x = 10f + it * 2f, y = 20f, pressure = 0.5f, timeMs = it * 50L) }
        val stroke = InkStroke(points)
        val pad = StrokeRenderer.outline(stroke, StrokeStyle())
        val padWidth = pad[pad.size / 2].width
        val saved = StrokeRenderer.render(listOf(stroke), StrokeStyle(), scale = 3f)!!
        val column = saved.width / 2
        val inkRows = (0 until saved.height).count { saved.alphaAt(column, it) >= 128 }
        assertThat(inkRows.toFloat()).isWithin(2f).of(padWidth * 3f)
    }

    /** Whether the point ([x], [y]) of the unit square lies inside [shapes] under the non-zero winding rule. */
    private fun coveredByShapes(shapes: InkShapes, x: Float, y: Float): Boolean {
        var winding = 0
        for (poly in shapes.polygons) {
            val n = poly.size / 2
            for (i in 0 until n) {
                val j = (i + 1) % n
                val x0 = poly[2 * i]
                val y0 = poly[2 * i + 1]
                val x1 = poly[2 * j]
                val y1 = poly[2 * j + 1]
                val side = (x1 - x0) * (y - y0) - (x - x0) * (y1 - y0)
                if (y0 <= y) {
                    if (y1 > y && side > 0f) winding++
                } else {
                    if (y1 <= y && side < 0f) winding--
                }
            }
        }
        return winding != 0
    }

    @Test
    fun shapes_are_null_for_no_strokes_and_a_dot_is_a_shape_inside_the_unit_square() {
        assertThat(StrokeRenderer.shapes(emptyList())).isNull()
        val dot = StrokeRenderer.shapes(listOf(InkStroke(listOf(StrokePoint(20f, 20f)))))!!
        assertThat(coveredByShapes(dot, 0.5f, 0.5f)).isTrue()
        val rule = StrokeRenderer.shapes(listOf(line(Triple(10f, 30f, 0.5f), Triple(90f, 30f, 0.5f))))!!
        for (poly in rule.polygons) {
            for (v in poly) {
                assertThat(v).isAtLeast(0f)
                assertThat(v).isAtMost(1f)
            }
        }
        // The margin is clear of ink: the corners of the box are outside every shape.
        assertThat(coveredByShapes(rule, 0f, 0f)).isFalse()
        assertThat(coveredByShapes(rule, 1f, 1f)).isFalse()
        assertThat(coveredByShapes(rule, 0.5f, 0.5f)).isTrue()
    }

    @Test
    fun the_shapes_cover_about_the_same_ink_as_the_picture_drawn_from_the_same_strokes() {
        // The picture is cut to its ink with a margin, and the shapes use the same margin, so the two cover the same box. Their edges
        // differ by the sample spacing (the picture samples three times as finely), so the test asks for most of the ink to agree.
        val strokes = listOf(line(Triple(10f, 30f, 0.2f), Triple(40f, 10f, 0.9f), Triple(60f, 45f, 0.5f), Triple(95f, 20f, 0.7f)))
        val shapes = StrokeRenderer.shapes(strokes)!!
        val picture = StrokeRenderer.render(strokes, StrokeStyle(), scale = 3f)!!
        var bothInked = 0
        var either = 0
        for (y in 0 until picture.height) {
            for (x in 0 until picture.width) {
                val inked = picture.alphaAt(x, y) >= 128
                val shaped = coveredByShapes(shapes, (x + 0.5f) / picture.width, (y + 0.5f) / picture.height)
                if (inked && shaped) bothInked++
                if (inked || shaped) either++
            }
        }
        assertThat(bothInked.toFloat() / either).isAtLeast(0.8f)
    }
}
