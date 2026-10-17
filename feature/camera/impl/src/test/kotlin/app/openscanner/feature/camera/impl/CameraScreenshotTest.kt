// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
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
import app.openscanner.core.testing.TestWindow
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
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
    /** The window class (FR-UX-008), or null for the device default the first baselines were taken at. */
    private val window: TestWindow?,
) {
    private val screenshot = OsScreenshotRule(variant, window)

    /** A baseline name, with the window class after it when the screen was taken at one. */
    private fun named(base: String): String = window?.let { "${base}_${it.name.lowercase()}" } ?: base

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
        val modes = ScreenshotModes.registry()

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
        screenshot.capture(named("camera_chrome"))
    }

    /** The mode that reads codes: no shutter, no pages, the mode row and the history chip (M1 1.7-08). */
    @Test
    fun cameraBarcodeMode() {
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
        screenshot.setContent {
            CameraScreen(
                requestedModeId = "barcode",
                persistence = CapturePersistence(repository, temp.store, dispatchers),
                repository = repository,
                actions = DocumentActions(repository, dispatchers),
                modes = ScreenshotModes.registry(),
                facadeFactory = { FakeCameraFacade() },
                onFinished = {},
                onDismiss = {},
                detectors = null,
            )
        }
        screenshot.capture(named("camera_barcode_mode"))
    }

    /** A web address as the result sheet shows it, with the host first (M1 1.7-08). */
    @Test
    fun barcodeSheetUrl() {
        barcodeSheet("https://example.org/openscanner?ref=qr")
        screenshot.capture(named("barcode_sheet_url"))
    }

    /** A Wi-Fi network: the name and security, with Join and Copy password (never the password itself). */
    @Test
    fun barcodeSheetWifi() {
        barcodeSheet("WIFI:T:WPA;S:Cafe Network;P:correct horse;;")
        screenshot.capture(named("barcode_sheet_wifi"))
    }

    private fun barcodeSheet(text: String) {
        screenshot.setContent {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black),
            ) {
                app.openscanner.feature.camera.impl.barcode.BarcodeResultSheet(
                    value = app.openscanner.engine.barcode.BarcodeValue(
                        text = text,
                        bytes = text.toByteArray(),
                        symbology = app.openscanner.engine.barcode.Symbology.QR_CODE,
                        corners = FloatArray(8),
                    ),
                    glass = app.openscanner.core.designsystem.glass.rememberGlassState(),
                    onDismiss = {},
                    modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                )
            }
        }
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
        val modes = ScreenshotModes.registry()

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
        screenshot.capture(named("camera_unavailable"))
    }

    /**
     * The outline of a found page over a black viewfinder (M1 1.3-03). Black because the preview is black in
     * a screenshot either way, and the outline is the only thing under test: its stroke, its tint and its
     * corner handles in every variant.
     */
    @Test
    fun quadOverlay() {
        val page = app.openscanner.core.model.Quad(
            app.openscanner.core.model.Point(0.12f, 0.18f),
            app.openscanner.core.model.Point(0.86f, 0.12f),
            app.openscanner.core.model.Point(0.9f, 0.82f),
            app.openscanner.core.model.Point(0.08f, 0.88f),
        )
        screenshot.setContent {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black),
            ) {
                QuadOverlay(quad = page)
            }
        }
        screenshot.capture(named("camera_quad_overlay"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun variants(): List<Array<Any?>> =
            ThemeVariant.all.map { arrayOf<Any?>(it, null) } +
                // The camera is dark in every window, so the window classes are taken in the dark theme only: a phone
                // in
                // portrait, a medium window, and a landscape window where the controls move to the trailing edge
                // (FR-UX-008).
                TestWindow.entries.map { arrayOf<Any?>(ThemeVariant.of(dark = true), it) }
    }
}

/**
 * The modes this test registers, under the ids the camera has titles for.
 *
 * `ConfigOnlyCaptureMode`s rather than the `capture:*` modules' own, and the module graph is why: a `feature-impl` may
 * not depend on a `capture` module (ADR-0014), and `checkModuleGraph` refused the test dependency that was tried first.
 * That refusal is correct rather than inconvenient - the camera core is supposed to work with *any* registered mode, so
 * a chrome test that needed specific ones would be testing the wrong thing. The chrome shows each mode's title in the
 * mode row (M1 1.7-01) and nothing else about it.
 */
private object ScreenshotModes {
    private fun mode(id: String, source: SourceMode, type: DocumentType, reads: Boolean = false) =
        object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = id,
                titleKey = "capture_mode_$id",
                defaultFilterId = "auto",
                defaultDocType = type,
                sourceMode = source,
                supportsAutoCapture = !reads,
            ),
            readsBarcodes = reads,
        ) {}

    fun registry() = CaptureModeRegistry(
        listOf(
            mode("idcard", SourceMode.ID_CARD, DocumentType.ID_CARD),
            mode("document", SourceMode.DOCUMENT, DocumentType.DOCUMENT),
            mode("book", SourceMode.BOOK, DocumentType.BOOK),
            mode("whiteboard", SourceMode.WHITEBOARD, DocumentType.WHITEBOARD),
            mode("receipt", SourceMode.RECEIPT, DocumentType.RECEIPT),
            mode("barcode", SourceMode.BARCODE, DocumentType.BARCODE, reads = true),
        ),
        defaultId = "document",
    )
}
