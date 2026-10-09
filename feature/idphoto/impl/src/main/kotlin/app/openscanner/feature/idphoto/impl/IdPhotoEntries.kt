// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.IdPhotoRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The passport and ID photo destination (ADR-0014).
 *
 * Reached from the document screen with one page selected. Leaving goes back to that document; once the result is filed in the
 * library, the saved document opens.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class IdPhotoEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 170

        override fun EntryProviderScope<NavKey>.install() {
            entry<IdPhotoRoute> { route ->
                IdPhotoScreen(
                    documentId = DocumentId(route.documentId),
                    pageId = PageId(route.pageId),
                    onDismiss = { navigator.goTo(DocumentRoute(route.documentId)) },
                    onOpenSaved = { saved -> navigator.goTo(DocumentRoute(saved.value)) },
                )
            }
        }
    }
