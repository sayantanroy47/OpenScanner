// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.flags.FlagStore
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.SearchRoute
import app.openscanner.core.navigation.TrashRoute
import app.openscanner.core.ui.LocalUndoHost

/**
 * The library's navigation entries (ADR-0014).
 *
 * It receives exactly what its screen needs, so the library depends on core:data, core:domain and
 * core:flags and on no other feature. Adding this module to the build makes the screen reachable;
 * nothing else changes.
 */
class LibraryEntries(
    private val navigator: AppNavigator,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
    private val flagStore: FlagStore,
) : EntryInstaller {
    override val order: Int = 100

    override fun EntryProviderScope<NavKey>.install() {
        entry<LibraryRoute> {
            LibraryScreen(
                repository = repository,
                actions = actions,
                flagStore = flagStore,
                onOpenDocument = { documentId -> navigator.goTo(DocumentRoute(documentId.value)) },
                onOpenTrash = { navigator.goTo(TrashRoute) },
                onScan = { navigator.goTo(CameraRoute) },
                onSearch = { navigator.goTo(SearchRoute) },
                undoHost = LocalUndoHost.current,
            )
        }
    }
}
