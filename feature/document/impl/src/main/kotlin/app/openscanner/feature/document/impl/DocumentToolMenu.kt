// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DocumentTool
import app.openscanner.core.navigation.destinationFor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import app.openscanner.core.navigation.rankedOfferFor as rankOffer

/**
 * The [DocumentAction]s the document screen offers (phase 3.5, reachability): every contributed action that applies to the
 * document, in the order the actions give. The screen names no tool, so a new tool with a [DocumentAction] appears here too.
 *
 * [doMoreFor] is the ranked view the "Do more" sheet shows; [toolsFor] stays the flat list for any caller that wants every tool.
 * The types and the ranking live in `core:navigation` (R.fixB2), so the viewer shows the same offer; this class delegates to them.
 */
@Inject
@SingleIn(AppScope::class)
class DocumentToolMenu(
    private val documents: DocumentRepository,
    private val actions: Set<DocumentAction>,
) {
    /** The tools for [id], or none when the document is unknown. */
    suspend fun toolsFor(id: DocumentId): List<DocumentTool> = offerFor(documents.document(id), actions)

    /** The ranked "Do more" offer for [id], or an empty offer when the document is unknown. */
    suspend fun doMoreFor(id: DocumentId): DoMoreOffer = rankedOfferFor(documents.document(id), actions)

    companion object {
        /** The tools that apply to [document], in order. Pure, so the choice can be tested without a repository. */
        fun offerFor(document: Document?, actions: Set<DocumentAction>): List<DocumentTool> {
            if (document == null) return emptyList()
            return actions
                .filter { it.isAvailable(document) }
                .sortedBy { it.order }
                .map { DocumentTool(action = it, destination = it.destinationFor(document)) }
        }

        /** The "Do more" offer for [document], ranked by `core:navigation`'s table. Delegates to [rankOffer]. */
        fun rankedOfferFor(document: Document?, actions: Set<DocumentAction>): DoMoreOffer = rankOffer(document, actions)
    }
}
