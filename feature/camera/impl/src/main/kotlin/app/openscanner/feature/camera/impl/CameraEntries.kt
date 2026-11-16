// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.TierPolicy
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.camera.CameraModeSettings
import app.openscanner.core.datastore.onboarding.FirstSaveSettings
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.imaging.SheetComposer
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.BarcodeHistoryRoute
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.CameraTransitions
import app.openscanner.core.navigation.EditorRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.NavScoped
import app.openscanner.core.navigation.OnboardingRoute
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.feature.camera.contract.CameraLauncher
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.EvidenceCapture
import app.openscanner.feature.camera.contract.TextGrabber
import app.openscanner.feature.camera.impl.barcode.BarcodeHistoryScreen
import app.openscanner.feature.camera.impl.facade.CameraXFacade
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The camera destination (ADR-0014).
 *
 * The Scan orb and, from v1.1, the launcher shortcut both arrive here; the route replaces the whole
 * stack so nothing else composes on the way to the viewfinder (ARD 6).
 *
 * The first run (Milestone R, R.12) is the same camera in its first-run mode, on [OnboardingRoute]: the app opens there once,
 * and "Look around first" or a refused camera leads to the Library.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class CameraEntries(
    private val navigator: AppNavigator,
    private val persistence: CapturePersistence,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val modes: CaptureModeRegistry,
    private val sheets: SheetComposer,
    private val barcodes: BarcodeDecoder,
    private val barcodeHistory: BarcodeHistory,
    private val textGrabber: TextGrabber,
    private val pageMoves: PageMoves,
    private val evidence: EvidenceCapture,
    private val tier: TierPolicy,
    private val settings: SettingsStoreFactory,
    /** The page detector (FR-CAP-002). */
    private val detectors: DetectorRegistry,
    /** The one Trash (Milestone R D3), where a deleted page and a discarded scan wait. */
    private val trash: TrashRepository,
) : EntryInstaller {
    override val order: Int = 120

    private val scanningStore by lazy {
        settings.create("scanning", ScanningSettings.serializer(), ScanningSettings.Default)
    }

    /** The carousel's modes and how often each is used (R.10). */
    private val cameraModesStore by lazy {
        settings.create(CameraModeSettings.STORE, CameraModeSettings.serializer(), CameraModeSettings.Default)
    }

    /** The first-run flag (R.12): written when the first run opens, so it is shown once. */
    private val onboardingStore by lazy {
        settings.create(OnboardingSettings.STORE, OnboardingSettings.serializer(), OnboardingSettings.Default)
    }

    /** The privacy promise that waits for the first saved page (R.12). */
    private val firstSaveStore by lazy {
        settings.create(FirstSaveSettings.STORE, FirstSaveSettings.serializer(), FirstSaveSettings.Default)
    }

    override fun EntryProviderScope<NavKey>.install() {
        // The camera opens by dissolving around the orb, which travels into it as the shutter (idea board 18).
        entry<CameraRoute>(metadata = CameraTransitions) { route ->
            NavScoped {
                CameraScreen(
                    requestedModeId = route.modeId,
                    resumeDocumentId = route.documentId?.let(::DocumentId),
                    retakePageId = route.retakePageId?.let(::PageId),
                    oneDocument = route.oneDocument,
                    persistence = persistence,
                    repository = repository,
                    actions = actions,
                    modes = modes,
                    sheets = sheets,
                    barcodes = barcodes,
                    barcodeHistory = barcodeHistory,
                    textGrabber = textGrabber,
                    pageMoves = pageMoves,
                    evidence = evidence,
                    analysisIntervalMillis = tier.analysisIntervalMillis,
                    onOpenBarcodeHistory = { navigator.goTo(BarcodeHistoryRoute) },
                    facadeFactory = { context -> CameraXFacade(context) },
                    detectors = detectors,
                    scanning = scanningStore,
                    trash = trash,
                    cameraModes = cameraModesStore,
                    onFinished = { documentId ->
                        if (route.retakePageId != null) {
                            // A retake was asked for by the screen underneath (the Review), which picks up the new page
                            // itself: going back to it, rather than opening a second Review over it.
                            if (!navigator.back()) navigator.replaceTop(EditorRoute(documentId, pageId = ""))
                        } else {
                            // A scan is reviewed before it is filed away: straighten, check, then Save (FR-CAP-004).
                            navigator.replaceTop(EditorRoute(documentId, pageId = ""))
                        }
                    },
                    // Back to whatever opened the camera (the library, or the document it was adding pages to); a camera
                    // that is the whole stack, from a shortcut, closes onto the library. Pushing the library here used to
                    // leave the camera underneath it, so Back from the library reopened the viewfinder.
                    onDismiss = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                    onIdPhoto = { documentId, pageId ->
                        // The picture's document sits under the maker, so leaving the maker shows what was kept.
                        navigator.replaceTop(app.openscanner.core.navigation.DocumentRoute(documentId))
                        navigator.goTo(app.openscanner.core.navigation.IdPhotoRoute(documentId, pageId))
                    },
                )
            }
        }
        // The first run (R.12): the first scan, with the Library under it, so Back from the Review is the Library.
        entry<OnboardingRoute> {
            NavScoped {
                CameraScreen(
                    requestedModeId = null,
                    persistence = persistence,
                    repository = repository,
                    actions = actions,
                    modes = modes,
                    sheets = sheets,
                    barcodes = barcodes,
                    barcodeHistory = barcodeHistory,
                    textGrabber = textGrabber,
                    pageMoves = pageMoves,
                    evidence = evidence,
                    analysisIntervalMillis = tier.analysisIntervalMillis,
                    onOpenBarcodeHistory = { navigator.goTo(BarcodeHistoryRoute) },
                    facadeFactory = { context -> CameraXFacade(context) },
                    detectors = detectors,
                    scanning = scanningStore,
                    trash = trash,
                    cameraModes = cameraModesStore,
                    firstRun = true,
                    onFinished = { documentId ->
                        navigator.replaceAll(LibraryRoute, EditorRoute(documentId, pageId = ""))
                    },
                    onDismiss = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                    onFirstRunStarted = {
                        // Due from the first open, so the first save after it shows the promise even when the session is
                        // closed, discarded or undone before anything is finished (R.12). Written first and both out of reach
                        // of cancellation: leaving at once (Look around first, a refused camera) cancels the screen's effect,
                        // and a first run marked done without its promise would never show it.
                        withContext(NonCancellable) {
                            firstSaveStore.update { it.copy(promiseDue = true) }
                            onboardingStore.update { it.copy(done = true) }
                        }
                    },
                )
            }
        }
        entry<BarcodeHistoryRoute> {
            BarcodeHistoryScreen(onBack = { navigator.back() })
        }
    }
}

/**
 * The camera's public contract (ADR-0014).
 *
 * Another feature opens the viewfinder through this and never through the camera's implementation,
 * so the dependency stays one-directional.
 */
class CameraLauncherImpl : CameraLauncher {
    override fun captureRoute(modeId: String?): NavKey = CameraRoute(modeId = modeId)
}
