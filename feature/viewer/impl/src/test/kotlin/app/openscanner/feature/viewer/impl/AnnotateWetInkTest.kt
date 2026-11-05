// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.view.SurfaceView
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The front-buffer layer while it is inactive: the path the overlay takes when the device gives no front buffer, or before one is
 * attached. Nothing here draws; the overlay draws the stroke itself, so these calls must be harmless.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.Q])
class AnnotateWetInkTest {
    @Test
    fun a_new_layer_is_inactive_so_the_overlay_draws_the_stroke() {
        assertThat(WetInkLayer().active).isFalse()
    }

    @Test
    fun drawing_clearing_and_releasing_an_inactive_layer_do_nothing() {
        val layer = WetInkLayer()
        layer.draw(WetSegment(0f, 0f, 10f, 10f, argb = 0xFF000000.toInt(), width = 2f))
        layer.clear()
        layer.release()
        assertThat(layer.active).isFalse()
    }

    @Test
    fun a_layer_can_be_released_and_is_still_inactive_afterwards() {
        val layer = WetInkLayer()
        layer.release()
        layer.release()
        assertThat(layer.active).isFalse()
    }

    @Test
    @Config(sdk = [android.os.Build.VERSION_CODES.O])
    fun before_android_ten_the_surface_is_refused_and_the_overlay_draws_the_stroke() {
        val layer = WetInkLayer()
        val attached = layer.attach(SurfaceView(RuntimeEnvironment.getApplication()))
        assertThat(attached).isFalse()
        assertThat(layer.active).isFalse()
    }

    @Test
    fun a_wet_segment_carries_its_line_colour_and_width() {
        val segment = WetSegment(1f, 2f, 3f, 4f, argb = 0x80FF0000.toInt(), width = 5f)
        assertThat(segment.copy(width = 6f).width).isEqualTo(6f)
        assertThat(segment.argb).isEqualTo(0x80FF0000.toInt())
    }
}
