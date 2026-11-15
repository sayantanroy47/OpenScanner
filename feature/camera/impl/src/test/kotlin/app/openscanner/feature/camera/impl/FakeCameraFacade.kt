// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.util.Size
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import app.openscanner.core.model.Point
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.LumaPool
import app.openscanner.feature.camera.impl.facade.CameraFacade
import app.openscanner.feature.camera.impl.facade.CameraStartResult
import app.openscanner.feature.camera.impl.facade.CaptureResult
import app.openscanner.feature.camera.impl.facade.CapturedStill
import kotlinx.coroutines.CompletableDeferred

/**
 * A [CameraFacade] with no camera behind it.
 *
 * `start` returns [CameraStartResult.Started] with plausible values so the screen takes its normal path, or
 * [CameraStartResult.Failed] when [fails] is set. [stillToReturn] is what a shutter press produces, which is
 * how a test drives the capture path without hardware.
 */
internal class FakeCameraFacade(
    private val fails: Boolean = false,
    var stillToReturn: CapturedStill? = null,
) : CameraFacade {
    /** When set, every picture waits for it before it is delivered: a shot held in flight, as a slow camera and save hold it. */
    var pictureHold: CompletableDeferred<Unit>? = null

    var pool: LumaPool? = null
        private set
    var listener: ((LumaImage) -> Unit)? = null
        private set

    override suspend fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
    ): CameraStartResult = if (fails) {
        CameraStartResult.Failed("camera_unavailable")
    } else {
        CameraStartResult.Started(
            sensorOrientationDegrees = 90,
            maxZoomRatio = 4f,
            torchAvailable = true,
            analysisSize = Size(640, 480),
            zslSupported = false,
        )
    }

    override fun stop() = Unit

    /** What the last shutter asked about refocusing: true for a press, false for a frame auto-capture judged sharp. */
    var lastRefocus: Boolean? = null
        private set

    /** Where the last shutter asked to refocus: the page's centre, or null for the middle of the frame. */
    var lastRefocusAt: Point? = null
        private set

    override suspend fun takePicture(refocus: Boolean, refocusAt: Point?, onImage: (CapturedStill) -> Unit): CaptureResult {
        lastRefocus = refocus
        lastRefocusAt = refocusAt
        pictureHold?.await()
        val still = stillToReturn ?: return CaptureResult.Failed("camera_not_started")
        onImage(still)
        return CaptureResult.Saved
    }

    override fun setFrameListener(pool: LumaPool?, listener: ((LumaImage) -> Unit)?) {
        this.pool = pool
        this.listener = listener
    }

    var lastFocus: Triple<Float, Float, Boolean>? = null
    var selectedLens: String? = null

    override fun focusAt(xFraction: Float, yFraction: Float, lock: Boolean) {
        lastFocus = Triple(xFraction, yFraction, lock)
    }

    /** Every page focus asked for, as the fractions of the viewfinder it was asked at, in order. */
    val pageFocuses = mutableListOf<Pair<Float, Float>>()

    /**
     * When set, a page focus reports back only once this completes, as a focus still searching does; null reports at once.
     * A test completes it to let the focus settle, and leaves it open to keep the focus waiting.
     */
    var pageFocusHold: CompletableDeferred<Boolean>? = null

    override suspend fun focusOnPage(xFraction: Float, yFraction: Float): Boolean {
        pageFocuses += xFraction to yFraction
        return pageFocusHold?.await() ?: true
    }

    override fun selectLens(id: String?) {
        selectedLens = id
    }

    override fun setTorch(enabled: Boolean) = Unit

    override fun setZoom(ratio: Float) = Unit

    override fun currentZoom(): Float = 1f

    override fun maxZoom(): Float = 4f

    override fun hasTorch(): Boolean = true
}
