// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.pdf.PdfViewStateRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File

/**
 * What the viewer needs from the library: a PDF document's title and file, and the view mode it was last shown in (M3 3.1).
 *
 * An interface so the ViewModel can be tested without a database; [DocumentViewerLibrary] is the one implementation the app
 * uses.
 */
interface ViewerLibrary {
    suspend fun title(id: DocumentId): String?

    /** The document itself, for the tools that apply to it (phase 3.5 reachability); null when there is no such document. */
    suspend fun document(id: DocumentId): Document?

    /** The PDF file of the document, or null when there is none to read. */
    suspend fun pdfFile(id: DocumentId): File?

    suspend fun viewMode(id: DocumentId): PdfViewMode

    suspend fun setViewMode(id: DocumentId, mode: PdfViewMode)
}

@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class DocumentViewerLibrary(
    private val documents: DocumentRepository,
    private val viewStates: PdfViewStateRepository,
) : ViewerLibrary {
    override suspend fun title(id: DocumentId): String? = documents.document(id)?.title

    override suspend fun document(id: DocumentId): Document? = documents.document(id)

    override suspend fun pdfFile(id: DocumentId): File? = documents.pdfFile(id)

    override suspend fun viewMode(id: DocumentId): PdfViewMode = viewStates.viewMode(id)

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = viewStates.setViewMode(id, mode)
}
