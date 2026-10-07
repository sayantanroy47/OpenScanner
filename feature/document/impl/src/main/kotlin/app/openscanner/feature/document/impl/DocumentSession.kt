// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.model.DocumentId

/**
 * Which document the document screen is showing.
 *
 * Navigation 3 gives every entry its own ViewModelStore, but it does not hand the route's arguments
 * to a ViewModel constructor, and `documentId` is a navigation argument rather than app state. A
 * tiny app-scoped holder bridges the two: the route sets it while it is composed, the ViewModel
 * reads it, and because the screen is keyed by document id each document gets its own instance.
 */
interface DocumentSession {
    val documentId: DocumentId?

    /** Called by the document route while it is composed. */
    fun focus(documentId: DocumentId)
}

/** The app's single session, created by the composition root. */
class DocumentSessionImpl : DocumentSession {
    override var documentId: DocumentId? = null
        private set

    override fun focus(documentId: DocumentId) {
        this.documentId = documentId
    }
}
