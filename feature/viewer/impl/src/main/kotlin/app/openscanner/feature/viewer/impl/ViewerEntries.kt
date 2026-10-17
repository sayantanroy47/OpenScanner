// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ExternalViewerRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.ViewerRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The viewer destinations (M3 3.1, M3 3.2): one PDF document from the library, or one PDF another app shared, read in place.
 *
 * Only the navigator comes in. The route carries what to open, and the screen's ViewModel reads everything else, as the
 * document screen does.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ViewerEntries(
    private val navigator: AppNavigator,
    private val toolMenu: ViewerToolMenu,
) : EntryInstaller {
    override val order: Int = 155

    override fun EntryProviderScope<NavKey>.install() {
        entry<ViewerRoute> { route ->
            PdfViewerScreen(
                source = ViewerSource.Library(DocumentId(route.documentId)),
                onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
            )
        }
        entry<ExternalViewerRoute> { route ->
            PdfViewerScreen(
                source = ViewerSource.External(route.uri),
                onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                toolMenu = toolMenu,
                onOpenTool = { destination -> navigator.goTo(destination) },
            )
        }
    }
}
