// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import kotlin.math.max

/**
 * The camera's focal length as a share of a still's long edge (S1-D01): what [PerspectiveGeometry.estimateAspect] needs to
 * give a photographed page its true shape without recovering the focal length from the page's own corners.
 *
 * A share of the long edge does not change when the still is scaled, decoded smaller or turned upright, so it is what a
 * page records once at capture and every later render uses. The camera side reads, from `CameraCharacteristics` and the
 * capture:
 * - the focal length in millimetres (`CaptureResult.LENS_FOCAL_LENGTH` of the shot, or `LENS_INFO_AVAILABLE_FOCAL_LENGTHS[0]`
 *   on a fixed-focal camera), the sensor's size in millimetres (`SENSOR_INFO_PHYSICAL_SIZE`) and its pixel array
 *   (`SENSOR_INFO_PIXEL_ARRAY_SIZE`), which the physical size describes; or the calibrated focal in pixels
 *   (`LENS_INTRINSIC_CALIBRATION[0]`, API 28+, in the pre-correction active array's pixels), which is better when present;
 * - the part of the sensor the still shows (`SCALER_CROP_REGION` of the shot, or the active array when it is not cropped),
 *   in the same sensor pixels, and the still's own width in the sensor's orientation.
 *
 * Measured (`audit/S1.md`): with the right focal length SmartDoc's A4 pages come out within 0.4 % of their shape (median),
 * against 1.7 % recovered from the corners; 10 % wrong is already worse than not knowing it, so nothing guessed goes here.
 */
object CameraFocal {
    /**
     * From the lens and sensor sizes in millimetres. [cropWidthPx] is the width, in pixel-array pixels, of the part of the
     * sensor the still shows, and [stillWidthPx] that still's width in the sensor's orientation (before it is turned
     * upright); [stillHeightPx] its height. Null when any size is not positive.
     */
    @Suppress("LongParameterList")
    fun ofLongEdge(
        focalMm: Float,
        sensorWidthMm: Float,
        pixelArrayWidthPx: Int,
        cropWidthPx: Float,
        stillWidthPx: Int,
        stillHeightPx: Int,
    ): Float? {
        if (focalMm <= 0f || sensorWidthMm <= 0f || pixelArrayWidthPx <= 0) return null
        return fromSensorPixels(focalMm / sensorWidthMm * pixelArrayWidthPx, cropWidthPx, stillWidthPx, stillHeightPx)
    }

    /**
     * From a focal length already in sensor pixels ([focalSensorPx], e.g. `LENS_INTRINSIC_CALIBRATION[0]`), the crop width
     * in the same pixels, and the still's size in the sensor's orientation. Null when any size is not positive.
     */
    fun fromSensorPixels(focalSensorPx: Float, cropWidthPx: Float, stillWidthPx: Int, stillHeightPx: Int): Float? {
        if (focalSensorPx <= 0f || cropWidthPx <= 0f || stillWidthPx <= 0 || stillHeightPx <= 0) return null
        // The still is the crop scaled to its width: a sensor pixel is stillWidth / cropWidth of a still pixel.
        val focalStillPx = focalSensorPx * stillWidthPx / cropWidthPx
        return focalStillPx / max(stillWidthPx, stillHeightPx)
    }
}
