// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.ShareRoute
import app.openscanner.core.ui.LocalUndoHost
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The document destination (ADR-0014).
 *
 * The route carries the id, because "which document" is a navigation argument rather than app state.
 * Everything else arrives through the constructor, so `app` is still the only module that knows this
 * feature exists.
 *
 * ## It went from four constructor parameters to one (1.1-19 step 5)
 *
 * It used to take a `DocumentSession`, a `DocumentRepository` and a `DocumentActions` and pass all three
 * to the screen. The screen's ViewModel is injected now, and the id travels in `CreationExtras`, so the
 * **only** thing a navigation installer needs is the navigator. That is the clearest measure of what the
 * migration bought: a class whose job is navigation now contains navigation and nothing else.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class DocumentEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 150

        override fun EntryProviderScope<NavKey>.install() {
            entry<DocumentRoute> { route ->
                DocumentScreenHost(
                    documentId = DocumentId(route.documentId),
                    onBack = { navigator.goTo(LibraryRoute) },
                    onShare = { navigator.goTo(ShareRoute(route.documentId)) },
                )
            }
        }
    }

/** A named composable for the entry, so the `entry {}` lambda stays a one-liner. */
@Composable
private fun DocumentScreenHost(
    documentId: DocumentId,
    onBack: () -> Unit,
    onShare: () -> Unit,
) {
    DocumentScreen(
        documentId = documentId,
        onBack = onBack,
        onShare = onShare,
        undoHost = LocalUndoHost.current,
    )
}
