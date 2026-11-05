// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ProfileEditorRoute
import app.openscanner.core.navigation.RecipesRoute
import app.openscanner.core.navigation.SendingRoute
import app.openscanner.core.navigation.ShareRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The share destination (ADR-0014).
 *
 * Reached from the document screen and from the library's long-press actions, which is why it takes a
 * document id in its route rather than a document.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class SendToEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 160

    override fun EntryProviderScope<NavKey>.install() {
        entry<ShareRoute> { route ->
            ShareScreen(
                documentId = DocumentId(route.documentId),
                quick = route.quick,
                moreDocumentIds = route.moreDocumentIds.map { DocumentId(it) },
                pageId = route.pageId,
                // Closing the sheet pops it, so Back from the document does not bring the sheet back. The document is the entry the sheet
                // was opened over, which is where the pop leaves the person.
                onDismiss = { navigator.back() },
                // The recipe list takes the sheet's place, so Back from it returns to the document and not to the sheet.
                onRunRecipe = { document -> navigator.replaceTop(recipeRouteFor(document)) },
            )
        }
        entry<SendingRoute> {
            SendingScreen(onBack = { navigator.back() })
        }
        entry<ProfileEditorRoute> { route ->
            ProfileEditorScreen(profileId = route.profileId, onBack = { navigator.back() })
        }
    }
}

/**
 * The recipe list for one shared document (FR-WFL-003): the route the library's selection opens, with the document already chosen.
 * The list leads to the run setup, because a run needs a recipe chosen first; a started run then replaces the setup, as it does from
 * the library.
 */
internal fun recipeRouteFor(documentId: DocumentId): NavKey = RecipesRoute(documentIds = listOf(documentId.value))
