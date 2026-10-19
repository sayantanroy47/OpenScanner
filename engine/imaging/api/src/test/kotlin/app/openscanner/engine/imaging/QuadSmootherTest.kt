// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class QuadSmootherTest {
    private fun box(left: Float, top: Float, right: Float, bottom: Float) =
        Quad(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom))

    @Test
    fun the_first_quad_is_taken_as_it_is() {
        val q = box(0.1f, 0.1f, 0.9f, 0.9f)
        assertThat(QuadSmoother().update(q)).isEqualTo(q)
    }

    @Test
    fun a_small_jitter_is_averaged_towards_the_new_quad() {
        val smoother = QuadSmoother(alpha = 0.5f)
        smoother.update(box(0.10f, 0.10f, 0.90f, 0.90f))
        val next = smoother.update(box(0.12f, 0.10f, 0.90f, 0.90f))!!
        assertThat(next.topLeft.x).isWithin(1e-5f).of(0.11f)
    }

    @Test
    fun a_big_move_snaps_instead_of_dragging_the_outline() {
        val smoother = QuadSmoother()
        smoother.update(box(0.0f, 0.0f, 0.3f, 0.3f))
        val far = box(0.6f, 0.6f, 0.95f, 0.95f)
        assertThat(smoother.update(far)).isEqualTo(far)
    }

    @Test
    fun a_missed_frame_does_not_make_the_outline_blink() {
        val smoother = QuadSmoother(holdFrames = 3)
        val q = box(0.1f, 0.1f, 0.9f, 0.9f)
        smoother.update(q)
        repeat(3) { assertThat(smoother.update(null)).isEqualTo(q) }
        assertThat(smoother.update(null)).isNull()
    }

    @Test
    fun a_reset_forgets_the_outline() {
        val smoother = QuadSmoother()
        smoother.update(box(0.1f, 0.1f, 0.9f, 0.9f))
        smoother.reset()
        assertThat(smoother.update(null)).isNull()
    }
}
