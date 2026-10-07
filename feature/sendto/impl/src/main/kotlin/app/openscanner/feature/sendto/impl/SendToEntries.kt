// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ShareRoute

/**
 * The share destination (ADR-0014).
 *
 * Reached from the document screen and from the library's long-press actions, which is why it takes a
 * document id in its route rather than a document.
 */
class SendToEntries(
    private val navigator: AppNavigator,
    private val repository: DocumentRepository,
    private val exportDocument: ExportDocument,
    /** The user's filename template; the default until Phase 11 stores a preference. */
    private val filenameTemplate: String = FilenameTemplate.DEFAULT,
) : EntryInstaller {
    override val order: Int = 160

    override fun EntryProviderScope<NavKey>.install() {
        entry<ShareRoute> { route ->
            ShareScreen(
                documentId = app.openscanner.core.model.DocumentId(route.documentId),
                repository = repository,
                exportDocument = exportDocument,
                filenameTemplate = filenameTemplate,
                onDismiss = { navigator.goTo(DocumentRoute(route.documentId)) },
            )
        }
    }
}
