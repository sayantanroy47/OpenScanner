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
 * It receives exactly what its screens need, so the library depends on `core:data` and `core:domain` and
 * on no other feature. Adding this module to the build makes the screens reachable; nothing else changes.
 *
 * **The trash is registered here rather than in the shell (1.1-16)**, because the trash screen lives in this
 * module and a route belongs with the screen that answers it. The shell keeps only the destinations no
 * feature owns.
 *
 * `FlagStore` was a constructor parameter until 1.1-16, when the sample card it drove was deleted. It is
 * gone rather than left unused: a parameter nobody reads is an invitation to assume it matters.
 */
class LibraryEntries(
    private val navigator: AppNavigator,
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
) : EntryInstaller {
    override val order: Int = 100

    override fun EntryProviderScope<NavKey>.install() {
        entry<LibraryRoute> {
            LibraryScreen(
                repository = repository,
                actions = actions,
                onOpenDocument = { documentId -> navigator.goTo(DocumentRoute(documentId.value)) },
                onOpenTrash = { navigator.goTo(TrashRoute) },
                onScan = { navigator.goTo(CameraRoute) },
                onSearch = { navigator.goTo(SearchRoute) },
                undoHost = LocalUndoHost.current,
            )
        }
        entry<TrashRoute> {
            TrashScreen(
                repository = repository,
                actions = actions,
                onBack = { navigator.back() },
                undoHost = LocalUndoHost.current,
            )
        }
    }
}
