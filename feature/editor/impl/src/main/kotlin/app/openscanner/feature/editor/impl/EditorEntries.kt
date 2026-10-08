// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EditorRoute
import app.openscanner.core.navigation.EntryInstaller
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The review destination (ADR-0014).
 *
 * `EditorRoute` carries both the document and the page the user tapped, so tapping page 7 of a
 * twelve-page scan opens page 7 rather than the first one. The page id is nullable in spirit - a
 * document-level "review all" has no page - which is why the route's own page id is parsed leniently.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class EditorEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
        private val repository: DocumentRepository,
        private val renderer: PageRenderer,
        /** The filters the review screen's strip offers. */
        private val filters: List<app.openscanner.core.domain.filter.FilterSpec>,
    ) : EntryInstaller {
        override val order: Int = 80

        override fun EntryProviderScope<NavKey>.install() {
            entry<EditorRoute> { route ->
                ReviewScreen(
                    documentId = DocumentId(route.documentId),
                    startPageId = route.pageId.takeIf { it.isNotBlank() }?.let(::PageId),
                    repository = repository,
                    renderer = renderer,
                    filters = filters,
                    onDone = { navigator.goTo(DocumentRoute(route.documentId)) },
                    onAddPages = { navigator.goTo(CameraRoute) },
                    onRetake = { navigator.goTo(CameraRoute) },
                )
            }
        }
    }
