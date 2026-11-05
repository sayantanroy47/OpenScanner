// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import app.openscanner.engine.imaging.CameraFocal
import kotlin.math.min

/**
 * What the bound camera says about its lens and sensor, read once when it is bound (S1-C05). Every size is in the sensor's own
 * pixels, in the sensor's orientation.
 */
internal data class LensOptics(
    /** `SENSOR_INFO_PHYSICAL_SIZE.width`, in millimetres: the width of the whole pixel array. */
    val sensorWidthMm: Float?,
    /** `SENSOR_INFO_PIXEL_ARRAY_SIZE.width`: the pixels [sensorWidthMm] spans. */
    val pixelArrayWidthPx: Int?,
    /** `SENSOR_INFO_ACTIVE_ARRAY_SIZE`: what a capture's crop region is measured in, and the crop when none is reported. */
    val activeArrayWidthPx: Int?,
    val activeArrayHeightPx: Int?,
    /** `LENS_INTRINSIC_CALIBRATION[0]` (API 28+): the calibrated focal length in pre-correction active-array pixels. */
    val calibratedFocalPx: Float?,
    /** `LENS_INFO_AVAILABLE_FOCAL_LENGTHS`, in millimetres. */
    val focalLengthsMm: List<Float>,
    /**
     * True for a logical multi-camera (API 28+), which can switch the lens behind it with the zoom: its own static values may
     * describe a lens other than the one that took the shot, so only what the shot's own result says is trusted.
     */
    val logicalMultiCamera: Boolean,
)

/** What one frame's capture result said: the part of the sensor it shows and the lens it was taken with. */
internal data class ShotOptics(
    /** `SENSOR_TIMESTAMP`, which is the still's own timestamp: how a still finds its result. */
    val timestampNs: Long,
    /** `SCALER_CROP_REGION`, in active-array pixels (zoomed coordinates when [zoomRatio] is in use); null when not reported. */
    val cropWidthPx: Int?,
    val cropHeightPx: Int?,
    /** `CONTROL_ZOOM_RATIO` (API 30+), 1 when absent. With it, the crop region is measured in the zoomed field of view. */
    val zoomRatio: Float = 1f,
    /** `LENS_FOCAL_LENGTH`, in millimetres. */
    val focalLengthMm: Float? = null,
    /** `LENS_INTRINSIC_CALIBRATION[0]` of this frame, which follows focus breathing and, on a logical camera, the lens in use. */
    val calibratedFocalPx: Float? = null,
)

/**
 * The camera's focal length as a share of a still's long edge, which the straighten step needs to give the page its true shape
 * (S1-C05, [CameraFocal]). The share is computed in the sensor's orientation, before the still is turned upright, and is not
 * changed by that turn or by any later decode size.
 *
 * Measured by S1: the right focal length takes the median aspect error of SmartDoc's A4 pages from 1.7 % to 0.4 %, and one
 * 10 % wrong is already worse than none. So null whenever a number would be a guess: a logical multi-camera whose shot did not
 * report its own calibration, a camera with no sensor size, a still whose shape the crop cannot explain.
 */
internal object StillFocal {
    fun of(lens: LensOptics, shot: ShotOptics?, stillWidthPx: Int, stillHeightPx: Int): Float? {
        if (stillWidthPx <= 0 || stillHeightPx <= 0) return null
        val activeWidth = lens.activeArrayWidthPx?.takeIf { it > 0 } ?: return null
        val activeHeight = lens.activeArrayHeightPx?.takeIf { it > 0 } ?: return null
        val zoom = shot?.zoomRatio?.takeIf { it > 0f } ?: 1f
        // The part of the sensor the frame shows, in sensor pixels: the crop region is in the zoomed field of view's
        // coordinates when the zoom ratio is used, so it covers 1/zoom of what its numbers say.
        val cropWidth = (shot?.cropWidthPx?.takeIf { it > 0 } ?: activeWidth) / zoom
        val cropHeight = (shot?.cropHeightPx?.takeIf { it > 0 } ?: activeHeight) / zoom
        // The still in the sensor's orientation: a JPEG the device already turned upright is turned back for this.
        val sameWay = (stillWidthPx >= stillHeightPx) == (cropWidth >= cropHeight)
        val sensorStillWidth = if (sameWay) stillWidthPx else stillHeightPx
        val sensorStillHeight = if (sameWay) stillHeightPx else stillWidthPx
        // An output stream is the largest part of the crop region with the stream's own shape, centred (Camera2's rule for
        // SCALER_CROP_REGION): a still narrower than the crop covers less than the crop's width.
        val coveredWidth = min(cropWidth, cropHeight * sensorStillWidth / sensorStillHeight)
        val focalPx = sensorFocalPx(lens, shot) ?: return null
        return CameraFocal.fromSensorPixels(focalPx, coveredWidth, sensorStillWidth, sensorStillHeight)
    }

    /** The focal length in sensor pixels, from the best source there is; null when every source would be a guess. */
    private fun sensorFocalPx(lens: LensOptics, shot: ShotOptics?): Float? {
        // The frame's own calibration follows the lens that took it, so it is right even on a logical camera.
        shot?.calibratedFocalPx?.takeIf { it > 0f }?.let { return it }
        if (lens.logicalMultiCamera) return null
        lens.calibratedFocalPx?.takeIf { it > 0f }?.let { return it }
        val focalMm = shot?.focalLengthMm?.takeIf { it > 0f } ?: lens.focalLengthsMm.singleOrNull() ?: return null
        val sensorMm = lens.sensorWidthMm?.takeIf { it > 0f } ?: return null
        val pixels = lens.pixelArrayWidthPx?.takeIf { it > 0 } ?: return null
        // The physical size describes the whole pixel array, and the active array and crop are measured in the same pixels.
        return focalMm / sensorMm * pixels
    }
}

/**
 * The last few capture results, by sensor timestamp (S1-C05). Results arrive on the camera's thread and a still is matched
 * on the still thread, so every access holds the lock. A still whose own result is not here takes the newest one: the zoom
 * and the lens do not change within the few frames before a shot.
 */
internal class ShotOpticsRing(private val capacity: Int = 16) {
    private val shots = ArrayDeque<ShotOptics>()

    fun add(shot: ShotOptics) = synchronized(shots) {
        shots.addLast(shot)
        while (shots.size > capacity) shots.removeFirst()
    }

    fun forTimestamp(timestampNs: Long): ShotOptics? = synchronized(shots) {
        shots.lastOrNull { it.timestampNs == timestampNs } ?: shots.lastOrNull()
    }

    fun clear() = synchronized(shots) { shots.clear() }
}
