// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentHistoryRoute
import app.openscanner.core.navigation.EntryInstaller
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The version history destination (FR-LIB-012, phase 5.5): one document's saved versions, with preview, restore and delete.
 *
 * Only the navigator comes in. The route carries the document, and the screen's ViewModel reads the rest.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class HistoryEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 217

    override fun EntryProviderScope<NavKey>.install() {
        entry<DocumentHistoryRoute> { route ->
            HistoryScreen(
                documentId = DocumentId(route.documentId),
                onBack = { navigator.back() },
            )
        }
    }
}
