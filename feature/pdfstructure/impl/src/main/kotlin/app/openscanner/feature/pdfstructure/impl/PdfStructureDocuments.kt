// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.io.File

/**
 * What the PDF structure tools need from the library: the PDF file of a document. A seam, so the ViewModel is tested without the
 * repository (the same shape as the other features' library seams).
 */
interface PdfStructureDocuments {
    /** The PDF file of a PDF document, or null when the document is not one or its file is missing. */
    suspend fun pdfFile(id: DocumentId): File?

    /**
     * Tells the library the file was changed in place, so its row shows the new size (R10a-010). Does nothing by default; the
     * library-backed one records the page count and the file's size.
     */
    suspend fun fileChanged(id: DocumentId, pageCount: Int) = Unit
}

/** [PdfStructureDocuments] over the app's document repository. */
@ContributesBinding(AppScope::class, binding = binding<PdfStructureDocuments>())
@SingleIn(AppScope::class)
@Inject
class RepositoryPdfStructureDocuments(private val repository: DocumentRepository) : PdfStructureDocuments {
    override suspend fun pdfFile(id: DocumentId): File? = repository.pdfFile(id)

    override suspend fun fileChanged(id: DocumentId, pageCount: Int) {
        // A failure to record the size must not fail the edit that was saved; the row keeps its old size until the next change.
        repository.refreshPdfCounts(id, pageCount)
    }
}
