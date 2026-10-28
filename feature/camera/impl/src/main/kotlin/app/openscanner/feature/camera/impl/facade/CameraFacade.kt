// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalZeroShutterLag
import androidx.camera.core.FocusMeteringAction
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
import java.util.concurrent.TimeUnit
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

    /**
     * Unbinds the camera, so the viewfinder stops and the camera indicator goes off. It is a plain call on the main thread,
     * because CameraX binds and unbinds there, and it can be made from a ViewModel that is already being cleared.
     */
    fun stop()

    /**
     * Asks for a larger analysis stream at the next [start] (M1 1.7-08): the barcode mode reads codes that are small or far away,
     * which a 640 x 480 frame cannot resolve. The page detector keeps the small stream, which is all it needs.
     */
    fun setHighDetailAnalysis(enabled: Boolean) {}

    /**
     * Takes a still. [onImage] receives the JPEG and what it needs to be understood, on the camera's still thread.
     *
     * With [refocus] a focus that has not been set for a few seconds is set again in the middle of the frame first, which
     * a press of the shutter wants. Auto-capture passes false for a frame it has already judged sharp: the refocus would
     * delay the shot by up to half a second and photograph a later, possibly softer, moment than the one it chose.
     */
    suspend fun takePicture(refocus: Boolean = true, onImage: (CapturedStill) -> Unit): CaptureResult

    /**
     * Streams the viewfinder's picture to [listener] as upright, cropped luminance (M1 1.3-02).
     *
     * Frames are copied into buffers from [pool] on a dedicated analysis thread. When the pool is dry the
     * frame is dropped, so a detector that falls behind sees the newest picture rather than a queue of old
     * ones. The listener owns the frame and returns it with `pool.release(frame)`. Null stops the stream.
     */
    fun setFrameListener(pool: LumaPool?, listener: ((LumaImage) -> Unit)?)

    /**
     * Focuses and meters at a point of the viewfinder, given as fractions of its width and height (FR-CAP-006).
     * With [lock] the focus and exposure stay where they are until the next tap, which is what the viewfinder's
     * long press asks for; without it they release after a few seconds and autofocus carries on.
     */
    fun focusAt(xFraction: Float, yFraction: Float, lock: Boolean)

    /**
     * Chooses which back camera the next [start] binds, by id from [CameraStartResult.Started.lenses]; null goes
     * back to the app's own choice of the best close-focus lens.
     */
    fun selectLens(id: String?)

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
        /** The back lenses that can focus, closest first, for the viewfinder's lens control. */
        val lenses: List<LensOption> = emptyList(),
        /** The id of the lens that is bound now, or null when the platform chose. */
        val activeLensId: String? = null,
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
@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class, ExperimentalZeroShutterLag::class])
class CameraXFacade(
    private val context: Context,
    private val lensFacing: Int = CameraSelector.LENS_FACING_BACK,
) : CameraFacade {
    private var provider: ProcessCameraProvider? = null
    private var camera: androidx.camera.core.Camera? = null
    private var imageCapture: ImageCapture? = null
    private var analysis: androidx.camera.core.ImageAnalysis? = null
    private var preview: Preview? = null
    private var previewViewRef: java.lang.ref.WeakReference<PreviewView>? = null
    private var selectedLensId: String? = null

    /** When focus was last set, from the monotonic clock, and whether the user locked it. */
    private var lastFocusAtMillis = 0L
    private var focusLocked = false
    private var executor: Executor = ContextCompat.getMainExecutor(context)

    /** One thread for analysis: detection must never share a thread with the UI (NFR-PERF-002). */
    private val analysisExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "os-analysis").apply { isDaemon = true }
    }

    /**
     * One thread for stills: copying a JPEG of several megabytes, and rewriting its orientation tag through a file when the
     * device wrote the wrong one, must not hold up the viewfinder's frames, which the analysis thread copies.
     */
    private val stillExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "os-still").apply { isDaemon = true }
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
            // The back camera that suits a page held close, not the one that suits a landscape (FR-CAP-006).
            val candidates = available.mapNotNull(::candidateOf)
            val chosenId =
                selectedLensId?.takeIf { id -> candidates.any { it.id == id } } ?: LensChoice.pick(candidates)
            val selector = if (chosenId == null) {
                requested
            } else {
                CameraSelector.Builder()
                    .requireLensFacing(lensFacing)
                    .addCameraFilter { infos -> infos.filter { Camera2CameraInfo.from(it).cameraId == chosenId } }
                    .build()
            }
            previewViewRef = java.lang.ref.WeakReference(previewView)

            val previewUseCase = Preview.Builder().build().also { useCase ->
                useCase.surfaceProvider = previewView.surfaceProvider
            }

            // A small analysis stream: the detector runs at 10-15 Hz on the Y plane and a bigger
            // frame would only cost time without improving the quad (ARD 8 frame budget).
            val analysisUseCase = androidx.camera.core.ImageAnalysis.Builder()
                .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(androidx.camera.core.ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .apply {
                    if (highDetail) {
                        val strategy = androidx.camera.core.resolutionselector.ResolutionStrategy(
                            Size(DETAIL_WIDTH, DETAIL_HEIGHT),
                            androidx.camera.core.resolutionselector.ResolutionStrategy
                                .FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        )
                        setResolutionSelector(
                            androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                                .setResolutionStrategy(strategy)
                                .build(),
                        )
                    }
                }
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
                zslSupported = characteristics.isZslSupported,
                lenses = LensChoice.options(candidates),
                activeLensId = chosenId,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // A start that was superseded (a lens or mode change restarts it) is not a failure to report.
            throw cancelled
        } catch (t: Throwable) {
            // Logged before being reported. The screen can only show a sentence, and without the throwable
            // in logcat "the camera could not start" is undiagnosable - which is exactly what it was: a
            // failure with no record of whether it was a missing camera, a bind conflict or a bad surface.
            android.util.Log.e("OpenScannerCamera", "CameraX start failed", t)
            CameraStartResult.Failed("camera_start_failed", t)
        }
    }

    private var highDetail = false

    override fun setHighDetailAnalysis(enabled: Boolean) {
        highDetail = enabled
    }

    override fun stop() {
        runCatching { provider?.unbindAll() }
        camera = null
        imageCapture = null
        analysis = null
        preview = null
    }

    override suspend fun takePicture(refocus: Boolean, onImage: (CapturedStill) -> Unit): CaptureResult {
        if (refocus) refocusIfStale()
        return captureStill(onImage)
    }

    /**
     * Refocuses in the middle of the frame when focus has not been set for a while and the user has not locked it.
     * A page that was sharp three seconds ago is not necessarily sharp now, and a shutter that fires on a stale focus
     * produces exactly the soft scan auto-capture exists to avoid. Bounded, so a camera that never answers cannot
     * hold the shutter.
     */
    private suspend fun refocusIfStale() {
        if (focusLocked || nowMillis() - lastFocusAtMillis < STALE_FOCUS_MILLIS) return
        val view = previewViewRef?.get() ?: return
        val action = withContext(Dispatchers.Main) {
            FocusMeteringAction.Builder(
                view.meteringPointFactory.createPoint(view.width / 2f, view.height / 2f),
            ).build()
        }
        val pending = camera?.cameraControl?.startFocusAndMetering(action) ?: return
        kotlinx.coroutines.withTimeoutOrNull(REFOCUS_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                pending.addListener({ if (continuation.isActive) continuation.resume(Unit) }, executor)
            }
        }
        lastFocusAtMillis = nowMillis()
    }

    override fun focusAt(xFraction: Float, yFraction: Float, lock: Boolean) {
        val view = previewViewRef?.get() ?: return
        val control = camera?.cameraControl ?: return
        val point = view.meteringPointFactory.createPoint(xFraction * view.width, yFraction * view.height)
        val builder = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        )
        if (lock) builder.disableAutoCancel() else builder.setAutoCancelDuration(AUTO_CANCEL_SECONDS, TimeUnit.SECONDS)
        control.startFocusAndMetering(builder.build())
        focusLocked = lock
        lastFocusAtMillis = nowMillis()
    }

    override fun selectLens(id: String?) {
        selectedLensId = id
    }

    private fun nowMillis(): Long = System.nanoTime() / NANOS_PER_MILLI

    /** The three numbers the lens choice needs, read from the camera's characteristics. */
    private fun candidateOf(info: CameraInfo): LensCandidate? = runCatching {
        val camera2 = Camera2CameraInfo.from(info)
        val diopters = camera2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val focal = camera2.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS,
        )?.firstOrNull()
        val sensorWidth = camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
        val equivalent = if (focal != null && sensorWidth != null && sensorWidth > 0f) {
            focal * FULL_FRAME_WIDTH_MM / sensorWidth
        } else {
            null
        }
        LensCandidate(camera2.cameraId, diopters, equivalent)
    }.getOrNull()

    private suspend fun captureStill(onImage: (CapturedStill) -> Unit): CaptureResult =
        suspendCancellableCoroutine { continuation ->
            val capture = imageCapture
            if (capture == null) {
                continuation.resume(CaptureResult.Failed("camera_not_started"))
                return@suspendCancellableCoroutine
            }
            // A use case caught mid-rebind can refuse the request by throwing here rather than through onError; let out of
            // this coroutine, that left the shutter marked busy, and the shutter and auto-capture dead, for the whole screen.
            try {
                takeWith(capture, continuation, onImage)
            } catch (failure: RuntimeException) {
                if (continuation.isActive) continuation.resume(CaptureResult.Failed("capture_failed", failure))
            }
        }

    private fun takeWith(
        capture: ImageCapture,
        continuation: kotlinx.coroutines.CancellableContinuation<CaptureResult>,
        onImage: (CapturedStill) -> Unit,
    ) {
        capture.takePicture(
            stillExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    // The JPEG bytes are read here and never retained: a 12 MP image is several
                    // megabytes and holding one per capture would exhaust the heap (ARD 8).
                    val still = try {
                        val bytes = image.planes.first().buffer.let { buffer ->
                            val array = ByteArray(buffer.remaining())
                            buffer.get(array)
                            array
                        }
                        val crop = image.cropRect
                        val rotation = image.imageInfo.rotationDegrees
                        CapturedStill(
                            jpeg = ExifOrientation.ensure(bytes, rotation, context.cacheDir),
                            width = image.width,
                            height = image.height,
                            rotationDegrees = rotation,
                            cropLeft = crop.left,
                            cropTop = crop.top,
                            cropRight = crop.right,
                            cropBottom = crop.bottom,
                        )
                    } catch (failure: Exception) {
                        // A still that cannot be read is a failed shot. Left unresumed, the shutter would wait for it
                        // for the rest of the session.
                        if (continuation.isActive) {
                            continuation.resume(CaptureResult.Failed("capture_failed", failure))
                        }
                        return
                    } finally {
                        image.close()
                    }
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
                val frame = try {
                    val plane = proxy.planes[0]
                    val crop = proxy.cropRect
                    LumaFrames.copyUpright(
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
                } catch (failure: RuntimeException) {
                    // A frame that cannot be copied (an empty crop from a view port caught mid-rebind) is one frame skipped.
                    // Its buffer goes back: three kept would leave the pool dry, and the outline and auto-capture gone for good.
                    pool.release(buffer)
                    app.openscanner.core.common.OsLog.w("Camera", "analysis frame not copied: ${failure::class.simpleName}")
                    return@setAnalyzer
                }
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

    companion object {
        /**
         * Starts CameraX initialisation without binding anything (M1 1.4-13, spike S12).
         *
         * `ProcessCameraProvider.getInstance` is where CameraX enumerates the cameras, and on some devices that
         * is hundreds of milliseconds. Asking for it when the process starts, off the main thread, means the
         * Scan orb finds the provider ready, which is what makes the warm path meet the 700 ms budget. It
         * opens no camera and holds no hardware, so it is safe to do for every launch.
         */
        fun warm(context: Context) {
            runCatching { ProcessCameraProvider.getInstance(context.applicationContext) }
        }

        private const val STALE_FOCUS_MILLIS = 3_000L
        const val REFOCUS_TIMEOUT_MILLIS = 500L
        const val AUTO_CANCEL_SECONDS = 4L
        const val NANOS_PER_MILLI = 1_000_000L
        const val FULL_FRAME_WIDTH_MM = 36f
        /** The barcode mode's analysis stream: four times the pixels, still cheap for the code reader. */
        const val DETAIL_WIDTH = 1280
        const val DETAIL_HEIGHT = 960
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
