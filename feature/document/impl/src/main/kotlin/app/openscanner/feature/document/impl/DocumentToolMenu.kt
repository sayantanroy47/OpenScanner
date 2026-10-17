// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.DocumentAction
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** One tool the document screen offers for its document: the tool, and the screen it opens for that document. */
data class DocumentTool(val action: DocumentAction, val destination: NavKey)

/**
 * The [DocumentAction]s the document screen offers (phase 3.5, reachability): every contributed action that applies to the
 * document, in the order the actions give. The screen names no tool, so a new tool with a [DocumentAction] appears here too.
 */
@Inject
@SingleIn(AppScope::class)
class DocumentToolMenu(
    private val documents: DocumentRepository,
    private val actions: Set<DocumentAction>,
) {
    /** The tools for [id], or none when the document is unknown. */
    suspend fun toolsFor(id: DocumentId): List<DocumentTool> = offerFor(documents.document(id), actions)

    companion object {
        /** The tools that apply to [document], in order. Pure, so the choice can be tested without a repository. */
        fun offerFor(document: Document?, actions: Set<DocumentAction>): List<DocumentTool> {
            if (document == null) return emptyList()
            return actions
                .filter { it.isAvailable(document) }
                .sortedBy { it.order }
                .map { DocumentTool(action = it, destination = it.destination(document)) }
        }
    }
}
