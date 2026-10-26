// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.navigation.destinationFor
import app.openscanner.core.navigation.rankedOfferFor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** One tool the viewer offers for the open document: the tool, and the screen it opens for that document. */
data class ViewerTool(val action: DocumentAction, val destination: NavKey)

/**
 * The page tools the viewer offers for the document it shows (phase 3.5, reachability).
 *
 * Every [DocumentAction] the graph contributes is asked whether it applies to the document; the ones that do are offered in the
 * viewer's overflow menu, in the order the actions give. The viewer does not name any tool, so a tool added to the app appears
 * here without a change in this module.
 */
@Inject
@SingleIn(AppScope::class)
class ViewerToolMenu(
    private val library: ViewerLibrary,
    private val actions: Set<DocumentAction>,
) {
    /** The tools that apply to [id], or none when the document is unknown. */
    suspend fun toolsFor(id: DocumentId): List<ViewerTool> {
        val document = library.document(id) ?: return emptyList()
        return actions
            .filter { it.isAvailable(document) }
            .sortedBy { it.order }
            .map { ViewerTool(action = it, destination = it.destinationFor(document)) }
    }

    /**
     * The "Do more" offer for the document [id] (R.fixB2): the same ranking the document screen's sheet shows, so the viewer's page
     * tools button opens the same sheet with the same tiles. An unknown document offers nothing.
     */
    suspend fun doMoreFor(id: DocumentId): DoMoreOffer = rankedOfferFor(library.document(id), actions)
}
