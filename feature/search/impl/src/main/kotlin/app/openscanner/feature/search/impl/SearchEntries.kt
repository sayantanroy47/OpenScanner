// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.SearchRoute
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The search destination (ADR-0014).
 *
 * Opening a result goes to the document rather than to a page, because the extract the user saw is a
 * *page* of it and landing on the document is what lets them find the rest. The page-level jump needs the
 * reader's own scroll-to-match, which is Phase 13's work.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class SearchEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
        private val searchProvider: SearchProvider,
        private val actions: DocumentActions,
    ) : EntryInstaller {
        override val order: Int = 40

        override fun EntryProviderScope<NavKey>.install() {
            entry<SearchRoute> {
                val viewModel = osViewModel(key = "search") {
                    SearchViewModel(
                        searchProvider = searchProvider,
                        onDelete = { documentId -> actions.trash(documentId) },
                        onOpen = { documentId -> navigator.goTo(DocumentRoute(documentId)) },
                    )
                }
                SearchScreen(viewModel = viewModel)
            }
        }
    }
