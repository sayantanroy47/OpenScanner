// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.TimelineRoute
import app.openscanner.core.ui.osScreenViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The timeline destination (FR-LIB-011). It sits beside search because it is one of the smart views, and it is opened from
 * the views under the search field.
 *
 * Its ViewModel takes the library's live list, so the screen is built from the same source as the library: a document that
 * is trashed or still a draft is not on it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class TimelineEntries(
    private val navigator: AppNavigator,
    private val repository: DocumentRepository,
) : EntryInstaller {
    override val order: Int = 41

    override fun EntryProviderScope<NavKey>.install() {
        entry<TimelineRoute> {
            // Built through the helper for the same reason as the search destination: a ViewModel constructed in a
            // composable is recreated on every recomposition, and lint fails the build on it.
            val viewModel = osScreenViewModel(key = "timeline") {
                TimelineViewModel(documents = repository.observeLive())
            }
            TimelineScreen(
                viewModel = viewModel,
                onBack = { navigator.back() },
                onOpenDocument = { documentId -> navigator.goTo(DocumentRoute(documentId)) },
                onRetry = { viewModel.retry() },
            )
        }
    }
}
