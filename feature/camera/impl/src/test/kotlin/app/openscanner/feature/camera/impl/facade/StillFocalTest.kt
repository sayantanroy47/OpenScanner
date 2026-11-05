// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The focal length a still records for the straighten step (S1-C05), from the camera's numbers. The phone is a typical 12 MP
 * main camera: 4.38 mm over a 5.6 mm wide sensor of 4,032 pixels, so 3,153.6 pixels, which is 0.782 of the long edge.
 */
class StillFocalTest {
    private val lens = LensOptics(
        sensorWidthMm = 5.6f,
        pixelArrayWidthPx = 4032,
        activeArrayWidthPx = 4032,
        activeArrayHeightPx = 3024,
        calibratedFocalPx = null,
        focalLengthsMm = listOf(4.38f),
        logicalMultiCamera = false,
    )
    private val fullFrame = ShotOptics(timestampNs = 1, cropWidthPx = 4032, cropHeightPx = 3024)
    private val share = 3153.6f / 4032f

    @Test
    fun the_whole_sensor_in_a_full_size_still_is_the_focal_over_the_long_edge() {
        assertThat(StillFocal.of(lens, fullFrame, 4032, 3024)!!).isWithin(1e-4f).of(share)
    }

    @Test
    fun the_share_does_not_change_with_the_still_size_or_a_jpeg_already_turned_upright() {
        assertThat(StillFocal.of(lens, fullFrame, 2016, 1512)!!).isWithin(1e-4f).of(share)
        assertThat(StillFocal.of(lens, fullFrame, 3024, 4032)!!).isWithin(1e-4f).of(share)
    }

    @Test
    fun a_wider_still_cut_from_the_crop_keeps_its_width_and_a_narrower_one_covers_less() {
        // 16:9 from the 4:3 sensor: the full width, cut top and bottom.
        assertThat(StillFocal.of(lens, fullFrame, 4032, 2268)!!).isWithin(1e-4f).of(share)
        // 4:3 from a 16:9 crop region: the full height, cut at the sides, so 3,024 of the sensor's pixels across.
        val wideCrop = ShotOptics(timestampNs = 1, cropWidthPx = 4032, cropHeightPx = 2268)
        assertThat(StillFocal.of(lens, wideCrop, 4032, 3024)!!).isWithin(1e-4f).of(3153.6f / 3024f)
    }

    @Test
    fun a_zoom_by_crop_region_or_by_zoom_ratio_doubles_the_share() {
        val cropped = ShotOptics(timestampNs = 1, cropWidthPx = 2016, cropHeightPx = 1512)
        val ratio = ShotOptics(timestampNs = 1, cropWidthPx = 4032, cropHeightPx = 3024, zoomRatio = 2f)

        assertThat(StillFocal.of(lens, cropped, 4032, 3024)!!).isWithin(1e-4f).of(2 * share)
        assertThat(StillFocal.of(lens, ratio, 4032, 3024)!!).isWithin(1e-4f).of(2 * share)
    }

    @Test
    fun a_calibrated_focal_wins_over_the_millimetres_and_the_shot_s_own_wins_over_both() {
        val calibrated = lens.copy(calibratedFocalPx = 3200f)

        assertThat(StillFocal.of(calibrated, fullFrame, 4032, 3024)!!).isWithin(1e-4f).of(3200f / 4032f)
        assertThat(StillFocal.of(calibrated, fullFrame.copy(calibratedFocalPx = 3100f), 4032, 3024)!!)
            .isWithin(1e-4f).of(3100f / 4032f)
    }

    @Test
    fun a_logical_camera_is_trusted_only_with_its_shot_s_own_calibration() {
        val logical = lens.copy(logicalMultiCamera = true, calibratedFocalPx = 3200f)

        assertThat(StillFocal.of(logical, fullFrame, 4032, 3024)).isNull()
        assertThat(StillFocal.of(logical, fullFrame.copy(calibratedFocalPx = 3100f), 4032, 3024)!!)
            .isWithin(1e-4f).of(3100f / 4032f)
    }

    @Test
    fun nothing_is_guessed_when_a_number_is_missing() {
        assertThat(StillFocal.of(lens.copy(sensorWidthMm = null), fullFrame, 4032, 3024)).isNull()
        // An optical zoom lists more than one focal length; without the shot's own there is no telling which.
        val zoomLens = lens.copy(focalLengthsMm = listOf(4.38f, 9f))
        assertThat(StillFocal.of(zoomLens, fullFrame, 4032, 3024)).isNull()
        assertThat(StillFocal.of(zoomLens, fullFrame.copy(focalLengthMm = 4.38f), 4032, 3024)!!).isWithin(1e-4f).of(share)
        assertThat(StillFocal.of(lens.copy(activeArrayWidthPx = null), fullFrame, 4032, 3024)).isNull()
        assertThat(StillFocal.of(lens, fullFrame, 0, 3024)).isNull()
    }

    @Test
    fun a_still_finds_its_own_result_by_timestamp_or_takes_the_newest() {
        val ring = ShotOpticsRing(capacity = 2)
        ring.add(ShotOptics(timestampNs = 10, cropWidthPx = 4032, cropHeightPx = 3024))
        ring.add(ShotOptics(timestampNs = 20, cropWidthPx = 2016, cropHeightPx = 1512))
        ring.add(ShotOptics(timestampNs = 30, cropWidthPx = 1008, cropHeightPx = 756))

        assertThat(ring.forTimestamp(20)!!.cropWidthPx).isEqualTo(2016)
        // The oldest has gone, so a still from then takes the newest.
        assertThat(ring.forTimestamp(10)!!.timestampNs).isEqualTo(30)
    }
}
