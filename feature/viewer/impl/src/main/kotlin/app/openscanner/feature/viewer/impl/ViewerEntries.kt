// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.ViewerRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The viewer destination (M3 3.1): one PDF document, read in the viewer.
 *
 * Only the navigator comes in. The route carries the document, and the screen's ViewModel reads everything else, as the
 * document screen does.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ViewerEntries(
    private val navigator: AppNavigator,
    private val tabs: ViewerTabs,
    private val library: ViewerLibrary,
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
            )
        }
    }
}
