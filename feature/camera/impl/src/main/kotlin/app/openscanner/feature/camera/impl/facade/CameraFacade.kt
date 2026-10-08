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
import app.openscanner.engine.imaging.CropRect
import app.openscanner.engine.imaging.LumaFrames
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.LumaPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.concurrent.Executors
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

    /** Takes a still. [onImage] receives the JPEG and what it needs to be understood, on the analysis thread. */
    suspend fun takePicture(onImage: (CapturedStill) -> Unit): CaptureResult

    /**
     * Streams the viewfinder's picture to [listener] as upright, cropped luminance (M1 1.3-02).
     *
     * Frames are copied into buffers from [pool] on a dedicated analysis thread. When the pool is dry the
     * frame is dropped, so a detector that falls behind sees the newest picture rather than a queue of old
     * ones. The listener owns the frame and returns it with `pool.release(frame)`. Null stops the stream.
     */
    fun setFrameListener(pool: LumaPool?, listener: ((LumaImage) -> Unit)?)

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

/**
 * One captured still, with the facts needed to put it the right way up and to find the viewfinder in it.
 *
 * The JPEG is the sensor's full picture: it is turned upright by its EXIF orientation when decoded, and the
 * view port the preview showed is the crop rectangle, in the still's raw coordinates (ARD 8).
 */
class CapturedStill(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    /** How far the raw picture turns clockwise to be upright; agrees with the JPEG's EXIF orientation. */
    val rotationDegrees: Int,
    val cropLeft: Int,
    val cropTop: Int,
    val cropRight: Int,
    val cropBottom: Int,
)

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

    /** One thread for analysis: detection must never share a thread with the UI (NFR-PERF-002). */
    private val analysisExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "os-analysis").apply { isDaemon = true }
    }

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

    override suspend fun takePicture(onImage: (CapturedStill) -> Unit): CaptureResult =
        suspendCancellableCoroutine { continuation ->
            val capture = imageCapture
            if (capture == null) {
                continuation.resume(CaptureResult.Failed("camera_not_started"))
                return@suspendCancellableCoroutine
            }
            capture.takePicture(
                analysisExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        // The JPEG bytes are read here and never retained: a 12 MP image is several
                        // megabytes and holding one per capture would exhaust the heap (ARD 8).
                        val bytes = image.planes.first().buffer.let { buffer ->
                            val array = ByteArray(buffer.remaining())
                            buffer.get(array)
                            array
                        }
                        val crop = image.cropRect
                        val rotation = image.imageInfo.rotationDegrees
                        val still = CapturedStill(
                            jpeg = ExifOrientation.ensure(bytes, rotation, context.cacheDir),
                            width = image.width,
                            height = image.height,
                            rotationDegrees = rotation,
                            cropLeft = crop.left,
                            cropTop = crop.top,
                            cropRight = crop.right,
                            cropBottom = crop.bottom,
                        )
                        image.close()
                        onImage(still)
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

    override fun setFrameListener(pool: LumaPool?, listener: ((LumaImage) -> Unit)?) {
        val useCase = analysis ?: return
        if (pool == null || listener == null) {
            useCase.clearAnalyzer()
            return
        }
        useCase.setAnalyzer(analysisExecutor) { proxy ->
            try {
                val buffer = pool.acquire() ?: return@setAnalyzer
                val plane = proxy.planes[0]
                val crop = proxy.cropRect
                val frame = LumaFrames.copyUpright(
                    plane = plane.buffer,
                    width = proxy.width,
                    height = proxy.height,
                    rowStride = plane.rowStride,
                    pixelStride = plane.pixelStride,
                    crop = CropRect(
                        crop.left.coerceIn(0, proxy.width - 1),
                        crop.top.coerceIn(0, proxy.height - 1),
                        crop.right.coerceIn(1, proxy.width),
                        crop.bottom.coerceIn(1, proxy.height),
                    ),
                    rotationDegrees = proxy.imageInfo.rotationDegrees,
                    out = buffer,
                )
                listener(frame)
            } finally {
                proxy.close()
            }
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
