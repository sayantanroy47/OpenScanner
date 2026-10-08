// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.feature.camera.contract.CameraLauncher
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.impl.facade.CameraFacade
import app.openscanner.feature.camera.impl.facade.CameraXFacade
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The camera destination (ADR-0014).
 *
 * The Scan orb and, from v1.1, the launcher shortcut both arrive here; the route replaces the whole
 * stack so nothing else composes on the way to the viewfinder (ARD 6).
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class CameraEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
        private val persistence: CapturePersistence,
        private val repository: DocumentRepository,
        private val actions: DocumentActions,
        private val modes: CaptureModeRegistry,
        /** The page detector (FR-CAP-002). */
        private val detectors: DetectorRegistry? = null,
    ) : EntryInstaller {
        override val order: Int = 120

        override fun EntryProviderScope<NavKey>.install() {
            entry<CameraRoute> {
                CameraScreen(
                    requestedModeId = null,
                    persistence = persistence,
                    repository = repository,
                    actions = actions,
                    modes = modes,
                    facadeFactory = { context -> CameraXFacade(context) },
                    detectors = detectors,
                    onFinished = { documentId ->
                        // The document screen owns what happens next; the camera only hands over the id.
                        navigator.goTo(app.openscanner.core.navigation.DocumentRoute(documentId))
                    },
                    onDismiss = { navigator.goTo(LibraryRoute) },
                )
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
    override fun captureRoute(modeId: String?): NavKey = CameraRoute
}

/** The camera's façade factory, injectable so a test can substitute a fake. */
fun interface CameraFacadeFactory {
    fun create(context: android.content.Context): CameraFacade
}
