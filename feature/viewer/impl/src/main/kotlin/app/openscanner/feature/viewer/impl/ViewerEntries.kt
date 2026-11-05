// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ExternalViewerRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.PdfFillSignRoute
import app.openscanner.core.navigation.ViewerRoute
import app.openscanner.core.ui.viewer.ViewerPageOverlay
import app.openscanner.feature.signature.api.SignatureMaker
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The viewer destinations (M3 3.1, M3 3.2, M4 4.4): a PDF from the library, which opens in the workspace with its tabs and the
 * side-by-side view, and a PDF another app shared, read in place.
 *
 * The navigator, the tab store, the library, the page layers any feature contributed (M3 3.4) and the tool menu (M3 3.5) come in.
 * The route carries what to open; the screens' ViewModels read everything else.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ViewerEntries(
    private val navigator: AppNavigator,
    private val tabs: ViewerTabs,
    private val library: ViewerLibrary,
    private val overlays: Set<ViewerPageOverlay>,
    private val toolMenu: ViewerToolMenu,
    /** Fill and sign's Draw and Type: the signature feature's maker, by its contract (R.14d2). */
    private val signatureMaker: SignatureMaker,
) : EntryInstaller {
    override val order: Int = 155

    override fun EntryProviderScope<NavKey>.install() {
        // The workspace holds the tabs and the side-by-side view; a document opened from the library joins them (FR-VWR-011).
        entry<ViewerRoute> { route ->
            ViewerWorkspaceScreen(
                documentId = DocumentId(route.documentId),
                tabs = tabs,
                library = library,
                onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                overlays = overlays.toList(),
                toolMenu = toolMenu,
                onOpenTool = { destination -> navigator.goTo(destination) },
                // A search hit opens on its page with its words marked (ViewerRoute.page and query).
                startPage = route.page,
                startQuery = route.query,
            )
        }
        entry<PdfFillSignRoute> { route ->
            CompositionLocalProvider(LocalSignatureMaker provides signatureMaker) {
                PdfViewerScreen(
                    source = ViewerSource.Library(DocumentId(route.documentId)),
                    onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                    overlays = overlays.toList(),
                    toolMenu = toolMenu,
                    onOpenTool = { destination -> navigator.goTo(destination) },
                    startFillSign = true,
                )
            }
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
