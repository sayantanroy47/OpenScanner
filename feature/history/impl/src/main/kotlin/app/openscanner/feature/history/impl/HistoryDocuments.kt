// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * What the version history needs from the library: the document it is about, for its title and for whether it still exists.
 * A seam, so the ViewModel is tested without the repository (the same shape as the other features' library seams).
 */
interface HistoryDocuments {
    /** The document, or null when it is not in the library. */
    suspend fun document(id: DocumentId): Document?
}

/** [HistoryDocuments] over the app's document repository. */
@ContributesBinding(AppScope::class, binding = binding<HistoryDocuments>())
@SingleIn(AppScope::class)
@Inject
class RepositoryHistoryDocuments(private val repository: DocumentRepository) : HistoryDocuments {
    override suspend fun document(id: DocumentId): Document? = repository.document(id)
}
