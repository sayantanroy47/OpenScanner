// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EditorRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ShareRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The review destination (ADR-0014).
 *
 * `EditorRoute` carries both the document and the page the user tapped, so tapping page 7 of a
 * twelve-page scan opens page 7 rather than the first one. The page id is nullable in spirit — a
 * document-level "review all" has no page — which is why the route's own page id is parsed leniently.
 *
 * ## From four constructor parameters to two (1.1-19 step 5)
 *
 * It used to take a `DocumentRepository` and a `PageRenderer` and hand both to the screen, because the
 * screen built its own ViewModel. Both now come from the graph and both route arguments travel in
 * `CreationExtras`, so the installer keeps only the navigator and the filter list — the two things that
 * are genuinely the shell's business rather than a ViewModel's dependencies.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class EditorEntries(
    private val navigator: AppNavigator,
    /** The filters the review screen's strip offers. */
    private val filters: List<FilterSpec>,
) : EntryInstaller {
    override val order: Int = 80

    override fun EntryProviderScope<NavKey>.install() {
        entry<EditorRoute> { route ->
            ReviewScreen(
                documentId = DocumentId(route.documentId),
                startPageId = route.pageId.takeIf { it.isNotBlank() }?.let(::PageId),
                filters = filters,
                onDone = { navigator.replaceTop(DocumentRoute(route.documentId)) },
                onAddPages = { navigator.goTo(CameraRoute(documentId = route.documentId)) },
                onRetake = { pageId ->
                    navigator.goTo(CameraRoute(documentId = route.documentId, retakePageId = pageId.value))
                },
                onBack = { navigator.back() },
                // Saved, then shared: the document is what the back button finds after the share (FR-UX-003).
                onShare = {
                    navigator.replaceTop(DocumentRoute(route.documentId))
                    navigator.goTo(ShareRoute(route.documentId, quick = true))
                },
            )
        }
    }
}
