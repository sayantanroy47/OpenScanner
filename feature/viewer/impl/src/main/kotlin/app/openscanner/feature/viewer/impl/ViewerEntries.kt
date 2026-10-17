// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.ViewerRoute
import app.openscanner.core.ui.viewer.ViewerPageOverlay
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The viewer destination (M3 3.1): one PDF document, read in the viewer.
 *
 * The navigator comes in, and every page layer any feature contributed (M3 3.4). The route carries the document, and the screen's
 * ViewModel reads everything else, as the document screen does.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ViewerEntries(
    private val navigator: AppNavigator,
    private val overlays: Set<ViewerPageOverlay>,
) : EntryInstaller {
    override val order: Int = 155

    override fun EntryProviderScope<NavKey>.install() {
        entry<ViewerRoute> { route ->
            PdfViewerScreen(
                documentId = DocumentId(route.documentId),
                onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                overlays = overlays.toList(),
            )
        }
    }
}
