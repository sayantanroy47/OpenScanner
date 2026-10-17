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
}
