// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class CameraFocalTest {
    // A 1/2.55" phone sensor: 6.40 x 4.80 mm, 4000 x 3000 pixels, a 4.38 mm lens: 2,737.5 px at full resolution.
    private val focalMm = 4.38f
    private val sensorMm = 6.4f
    private val arrayPx = 4000

    @Test
    fun a_full_sensor_still_gets_the_lens_focal_in_its_own_pixels() {
        val share = CameraFocal.ofLongEdge(focalMm, sensorMm, arrayPx, cropWidthPx = 4000f, stillWidthPx = 4000, stillHeightPx = 3000)!!
        assertThat(share * 4000).isWithin(0.5f).of(2737.5f)
    }

    @Test
    fun a_cropped_and_scaled_still_gets_the_same_share_of_its_long_edge() {
        // A 16:9 crop of the full width, delivered at 1920 x 1080: the share is unchanged.
        val wide = CameraFocal.ofLongEdge(focalMm, sensorMm, arrayPx, cropWidthPx = 4000f, stillWidthPx = 1920, stillHeightPx = 1080)!!
        assertThat(wide).isWithin(1e-4f).of(2737.5f / 4000f)
        // Two-times digital zoom: half the sensor's width fills the still, so the focal is twice the share.
        val zoomed = CameraFocal.ofLongEdge(focalMm, sensorMm, arrayPx, cropWidthPx = 2000f, stillWidthPx = 4000, stillHeightPx = 3000)!!
        assertThat(zoomed).isWithin(1e-4f).of(2 * 2737.5f / 4000f)
    }

    @Test
    fun a_portrait_still_uses_its_long_edge() {
        // Turned upright the still is 3000 x 4000; the share of the long edge does not change.
        val share = CameraFocal.fromSensorPixels(2737.5f, cropWidthPx = 4000f, stillWidthPx = 4000, stillHeightPx = 3000)!!
        assertThat(share).isWithin(1e-5f).of(2737.5f / 4000f)
    }

    @Test
    fun nothing_unknown_is_guessed() {
        assertThat(CameraFocal.ofLongEdge(0f, sensorMm, arrayPx, 4000f, 4000, 3000)).isNull()
        assertThat(CameraFocal.fromSensorPixels(2737.5f, 0f, 4000, 3000)).isNull()
    }

    @Test
    fun the_share_gives_the_page_its_true_shape_through_the_warp_estimate() {
        // An A4 page 550 mm away, turned 20 degrees and tipped 35, photographed by that camera onto a 4000 x 3000 still.
        val f = 2737.5
        val pts = listOf(-105.0 to -148.5, 105.0 to -148.5, 105.0 to 148.5, -105.0 to 148.5).map { (px, py) ->
            val yaw = Math.toRadians(20.0)
            val pitch = Math.toRadians(35.0)
            val x = px * cos(yaw)
            var z = -px * sin(yaw)
            val y = py * cos(pitch) - z * sin(pitch)
            z = py * sin(pitch) + z * cos(pitch) + 550.0
            Point(((f * x / z + 2000) / 4000).toFloat(), ((f * y / z + 1500) / 3000).toFloat())
        }
        val quad = Quad(pts[0], pts[1], pts[2], pts[3])
        val share = CameraFocal.ofLongEdge(focalMm, sensorMm, arrayPx, 4000f, 4000, 3000)!!
        // The warp decodes smaller; the share scales with it.
        val decodedW = 1600
        val decodedH = 1200
        val aspect = PerspectiveGeometry.estimateAspect(quad, decodedW, decodedH, focalPx = share.toDouble() * decodedW)
        assertThat(aspect).isWithin(0.003f).of(210f / 297f)
    }
}
