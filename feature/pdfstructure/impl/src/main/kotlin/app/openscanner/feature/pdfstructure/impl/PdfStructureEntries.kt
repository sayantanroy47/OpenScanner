// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.PdfStructureRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The PDF structure destination (M3 5.2): one document's searchable, bookmarks or page labels tab.
 *
 * Only the navigator comes in. The route carries the document and the tab, and the screen's ViewModel reads the rest.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class PdfStructureEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 215

    override fun EntryProviderScope<NavKey>.install() {
        entry<PdfStructureRoute> { route ->
            PdfStructureScreen(
                documentId = DocumentId(route.documentId),
                section = PdfStructureSection.fromName(route.section),
                onBack = { navigator.back() },
            )
        }
    }
}
