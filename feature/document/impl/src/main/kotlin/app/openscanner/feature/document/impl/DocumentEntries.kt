// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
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
 * The route carries the id, because "which document" is a navigation argument rather than app
 * state. Everything else arrives through the constructor, so app is still the only module that
 * knows this feature exists.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class DocumentEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
        private val session: DocumentSession,
        private val repository: DocumentRepository,
        private val actions: DocumentActions,
    ) : EntryInstaller {
        override val order: Int = 150

        override fun EntryProviderScope<NavKey>.install() {
            entry<DocumentRoute> { route ->
                DocumentScreenHost(
                    documentId = DocumentId(route.documentId),
                    session = session,
                    repository = repository,
                    actions = actions,
                    onBack = { navigator.goTo(LibraryRoute) },
                    onShare = { navigator.goTo(ShareRoute(route.documentId)) },
                )
            }
        }
    }

@Composable
private fun DocumentScreenHost(
    documentId: DocumentId,
    session: DocumentSession,
    repository: DocumentRepository,
    actions: DocumentActions,
    onBack: () -> Unit,
    onShare: () -> Unit,
) {
    DocumentScreen(
        documentId = documentId,
        session = session,
        repository = repository,
        actions = actions,
        onBack = onBack,
        onShare = onShare,
        undoHost = LocalUndoHost.current,
    )
}
