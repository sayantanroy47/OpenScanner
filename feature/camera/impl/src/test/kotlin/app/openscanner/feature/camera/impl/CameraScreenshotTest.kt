// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.util.Size
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
import app.openscanner.feature.camera.impl.facade.CameraFacade
import app.openscanner.feature.camera.impl.facade.CameraStartResult
import app.openscanner.feature.camera.impl.facade.CaptureResult
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The camera chrome in every variant of the matrix (M1 plan 1.1-11).
 *
 * The plan asks for "Camera chrome (fake facade)", and the fake is what makes this testable without a
 * camera: `CameraScreen` takes a `(Context) -> CameraFacade`, so the whole CameraX stack is replaced by
 * [FakeCameraFacade] and the screen composes exactly as it does on a device. Nothing about the chrome
 * depends on a real preview — the dock, the mode row, the grid and the shutter are all drawn over a
 * `PreviewView` that stays black in a screenshot either way.
 *
 * ## Why the full matrix, when the camera is always dark
 *
 * `ThemeVariant.darkOnly` exists for screens that are always dark (PRD §12) and would halve this test's
 * images. **The full matrix is used instead, deliberately**, because "the camera is always dark" is a
 * *requirement* rather than a fact about the fixture: if a light variant ever renders a light camera, that
 * is a defect, and `darkOnly` would hide it by never running the case. So the light variants are not
 * duplicates here — they are the assertion.
 *
 * The preview itself is black in both, which is expected and not a gap: Robolectric has no camera frames,
 * and the chrome is what this lane exists to pin.
 *
 * ## The permission has to be granted, and forgetting it is silent
 *
 * `CameraScreen` gates everything behind a runtime CAMERA permission, so **without granting it the
 * screenshot is the permission card and nothing else** — and both states of this test produced byte-identical
 * images the first time they ran, which is how it was noticed. A duplicated baseline is worse than a missing
 * one: `verifyRoborazzi` compares each against itself and passes. [grantCameraPermission] is therefore called
 * by every state, and `cameraUnavailable` differing from `cameraChrome` is the evidence that the chrome is
 * really being drawn.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    /**
     * Grants CAMERA, because the screen draws a permission card instead of its chrome without it.
     *
     * `ShadowApplication` is Robolectric's own record of what the package has been granted, so this is the
     * same state a user reaches by tapping Allow — not a stubbed-out check.
     */
    private fun grantCameraPermission() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.CAMERA)
    }

    private fun camera() {
        grantCameraPermission()
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
        val modes = CaptureModeRegistry(listOf(ScreenshotCaptureMode))

        screenshot.setContent {
            CameraScreen(
                requestedModeId = null,
                persistence = CapturePersistence(repository, temp.store, dispatchers),
                repository = repository,
                actions = DocumentActions(repository, dispatchers),
                modes = modes,
                // The seam the plan names: the whole CameraX stack, replaced by one object.
                facadeFactory = { FakeCameraFacade() },
                onFinished = {},
                onDismiss = {},
                detectors = null,
            )
        }
    }

    @Test
    fun cameraChrome() {
        camera()
        screenshot.capture("camera_chrome")
    }

    /**
     * A camera that never starts, which is a real state on a device without one.
     *
     * This state is why 1.1-08 changed `CameraViewModel` to record `lastErrorKey`: the failure used to be
     * silent, so a black viewfinder said nothing about why it was black. The baseline pins the banner.
     */
    @Test
    fun cameraUnavailable() {
        grantCameraPermission()
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
        val modes = CaptureModeRegistry(listOf(ScreenshotCaptureMode))

        screenshot.setContent {
            CameraScreen(
                requestedModeId = null,
                persistence = CapturePersistence(repository, temp.store, dispatchers),
                repository = repository,
                actions = DocumentActions(repository, dispatchers),
                modes = modes,
                facadeFactory = { FakeCameraFacade(fails = true) },
                onFinished = {},
                onDismiss = {},
                detectors = null,
            )
        }
        screenshot.capture("camera_unavailable")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

/**
 * The one mode this test registers.
 *
 * A `ConfigOnlyCaptureMode` rather than a `capture:*` module's mode, and the module graph is why: a
 * `feature-impl` may not depend on a `capture` module (ADR-0014), and `checkModuleGraph` refused the test
 * dependency that was tried first. That refusal is correct rather than inconvenient — the camera core is
 * supposed to work with *any* registered mode, so a chrome test that needed one specific mode would be
 * testing the wrong thing. The chrome shows the mode's title and nothing else about it.
 */
private object ScreenshotCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = "document",
        titleKey = "capture_mode_document",
        defaultFilterId = "auto",
        defaultDocType = DocumentType.DOCUMENT,
        sourceMode = SourceMode.DOCUMENT,
    ),
)

/**
 * A [CameraFacade] with no camera behind it.
 *
 * Every method is a no-op or a recorded value, because the chrome under test only reads *whether* the
 * camera started and what it reported about itself. `start` returns [CameraStartResult.Started] with
 * plausible values so the screen takes its normal path, or [CameraStartResult.Failed] when [fails] is set.
 */
private class FakeCameraFacade(
    private val fails: Boolean = false,
) : CameraFacade {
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

    override suspend fun stop() = Unit

    override suspend fun takePicture(onImage: (ByteArray, Int, Int) -> Unit): CaptureResult =
        CaptureResult.Failed("camera_not_started")

    override fun setAnalyzer(analyzer: ((ImageProxy) -> Unit)?) = Unit

    override fun setTorch(enabled: Boolean) = Unit

    override fun setZoom(ratio: Float) = Unit

    override fun currentZoom(): Float = 1f

    override fun maxZoom(): Float = 4f

    override fun hasTorch(): Boolean = true
}
