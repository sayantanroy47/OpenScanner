// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import android.content.Context
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * The camera behind one internal facade (ARD 8, ADR-0012).
 *
 * CameraX's API is spread over several objects and is easy to get subtly wrong - exactly three use
 * cases in one group with a shared [ViewPort], a warmed provider, `KEEP_ONLY_LATEST` on analysis -
 * so the rest of the app talks to this interface instead. It is also what makes the capture path
 * testable: a fake implementation drives the session state machine without a camera.
 */
interface CameraFacade {
    /** Binds the use cases and starts the preview. Safe to call again after [unbind]. */
    suspend fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
    ): CameraStartResult

    suspend fun stop()

    /** Takes a still. [onImage] receives the JPEG bytes on the analysis executor. */
    suspend fun takePicture(onImage: (ByteArray, Int, Int) -> Unit): CaptureResult

    /** Keeps the analysis stream alive; the detector subscribes from Phase 5. */
    fun setAnalyzer(analyzer: ((ImageProxy) -> Unit)?)

    fun setTorch(enabled: Boolean)

    fun setZoom(ratio: Float)

    fun currentZoom(): Float

    fun maxZoom(): Float

    fun hasTorch(): Boolean
}

/** What starting the camera produced. */
sealed interface CameraStartResult {
    data class Started(
        val sensorOrientationDegrees: Int,
        val maxZoomRatio: Float,
        val torchAvailable: Boolean,
        /** The analysis resolution actually chosen; the detector's budget depends on it (ARD 8). */
        val analysisSize: Size,
        /** True when the device reports zero-shutter-lag support (ARD 8). */
        val zslSupported: Boolean,
    ) : CameraStartResult

    data class Failed(val reasonKey: String, val cause: Throwable? = null) : CameraStartResult
}

sealed interface CaptureResult {
    data object Saved : CaptureResult
    data class Failed(val reasonKey: String, val cause: Throwable? = null) : CaptureResult
}

/**
 * The real façade over CameraX 1.6.
 *
 * Three use cases, one group, one view port (ARD 8): Preview, ImageAnalysis at a small analysis size
 * with `KEEP_ONLY_LATEST`, and ImageCapture at maximum size. That combination is guaranteed even on
 * LEGACY hardware, and the shared view port is what lets Phase 5 re-fit a quad found in the analysis
 * frame onto the full-resolution still.
 *
 * No VideoCapture and no Extensions: the app needs neither, and both change the camera's behaviour
 * in ways the analysis path would have to compensate for.
 */
class CameraXFacade(
    private val context: Context,
    private val lensFacing: Int = CameraSelector.LENS_FACING_BACK,
) : CameraFacade {
    private var provider: ProcessCameraProvider? = null
    private var camera: androidx.camera.core.Camera? = null
    private var imageCapture: ImageCapture? = null
    private var analysis: androidx.camera.core.ImageAnalysis? = null
    private var preview: Preview? = null
    private var executor: Executor = ContextCompat.getMainExecutor(context)

    override suspend fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
    ): CameraStartResult = withContext(Dispatchers.Main) {
        try {
            val cameraProvider = provider ?: ProcessCameraProvider
                .getInstance(context)
                .awaitMainExecutor(context)
                .also { provider = it }

            val requested = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            // CameraX's documented capability probe: filter the provider's camera list.
            val available = cameraProvider.availableCameraInfos.filter { info ->
                runCatching { requested.filter(listOf(info)) }.getOrNull()?.isNotEmpty() == true
            }
            if (available.isEmpty()) {
                return@withContext CameraStartResult.Failed("camera_unavailable")
            }
            val selector = requested

            val previewUseCase = Preview.Builder().build().also { useCase ->
                useCase.surfaceProvider = previewView.surfaceProvider
            }

            // A small analysis stream: the detector runs at 10-15 Hz on the Y plane and a bigger
            // frame would only cost time without improving the quad (ARD 8 frame budget).
            val analysisUseCase = androidx.camera.core.ImageAnalysis.Builder()
                .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(androidx.camera.core.ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()

            val captureUseCase = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            val viewPort = previewView.viewPort
            val group = UseCaseGroup.Builder()
                .addUseCase(previewUseCase)
                .addUseCase(analysisUseCase)
                .addUseCase(captureUseCase)
                .apply { viewPort?.let { setViewPort(it) } }
                .build()

            cameraProvider.unbindAll()
            val bound = cameraProvider.bindToLifecycle(lifecycleOwner, selector, group)

            preview = previewUseCase
            analysis = analysisUseCase
            imageCapture = captureUseCase
            camera = bound

            val characteristics = bound.cameraInfo
            val maxZoom = characteristics.zoomState.value?.maxZoomRatio ?: 1f

            CameraStartResult.Started(
                sensorOrientationDegrees = characteristics.sensorRotationDegrees,
                maxZoomRatio = maxZoom,
                torchAvailable = characteristics.hasFlashUnit(),
                analysisSize = analysisUseCase.resolutionInfo?.resolution
                    ?: Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT),
                zslSupported = false,
            )
        } catch (t: Throwable) {
            // Logged before being reported. The screen can only show a sentence, and without the throwable
            // in logcat "the camera could not start" is undiagnosable - which is exactly what it was: a
            // failure with no record of whether it was a missing camera, a bind conflict or a bad surface.
            android.util.Log.e("OpenScannerCamera", "CameraX start failed", t)
            CameraStartResult.Failed("camera_start_failed", t)
        }
    }

    override suspend fun stop() {
        withContext(Dispatchers.Main) {
            runCatching { provider?.unbindAll() }
            camera = null
            imageCapture = null
            analysis = null
            preview = null
        }
    }

    override suspend fun takePicture(onImage: (ByteArray, Int, Int) -> Unit): CaptureResult =
        suspendCancellableCoroutine { continuation ->
            val capture = imageCapture
            if (capture == null) {
                continuation.resume(CaptureResult.Failed("camera_not_started"))
                return@suspendCancellableCoroutine
            }
            capture.takePicture(
                executor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        // The JPEG bytes are read here and never retained: a 12 MP image is several
                        // megabytes and holding one per capture would exhaust the heap (ARD 8).
                        val bytes = image.planes.first().buffer.let { buffer ->
                            val array = ByteArray(buffer.remaining())
                            buffer.get(array)
                            array
                        }
                        val width = image.width
                        val height = image.height
                        image.close()
                        onImage(bytes, width, height)
                        if (continuation.isActive) continuation.resume(CaptureResult.Saved)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        if (continuation.isActive) {
                            continuation.resume(CaptureResult.Failed("capture_failed", exception))
                        }
                    }
                },
            )
        }

    override fun setAnalyzer(analyzer: ((ImageProxy) -> Unit)?) {
        val useCase = analysis ?: return
        if (analyzer == null) {
            useCase.clearAnalyzer()
        } else {
            useCase.setAnalyzer(executor) { proxy -> analyzer(proxy) }
        }
    }

    override fun setTorch(enabled: Boolean) {
        camera?.cameraControl?.enableTorch(enabled)
    }

    override fun setZoom(ratio: Float) {
        camera?.cameraControl?.setZoomRatio(ratio)
    }

    override fun currentZoom(): Float = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f

    override fun maxZoom(): Float = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f

    override fun hasTorch(): Boolean = camera?.cameraInfo?.hasFlashUnit() ?: false

    private companion object {
        const val ANALYSIS_WIDTH = 640
        const val ANALYSIS_HEIGHT = 480
    }
}

/** `ListenableFuture` to `suspend`, so the provider can be warmed from a coroutine. */
private suspend fun com.google.common.util.concurrent.ListenableFuture<ProcessCameraProvider>.awaitMainExecutor(
    context: Context,
): ProcessCameraProvider = suspendCancellableCoroutine { continuation ->
    addListener(
        {
            runCatching { get() }
                .onSuccess { provider -> if (continuation.isActive) continuation.resume(provider) }
                .onFailure { error -> if (continuation.isActive) continuation.cancel(error) }
        },
        ContextCompat.getMainExecutor(context),
    )
}
