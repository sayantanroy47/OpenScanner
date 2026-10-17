// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.pdf.PdfViewStateRepository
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

    /** The PDF file of the document, or null when there is none to read. */
    suspend fun pdfFile(id: DocumentId): File?

    suspend fun viewMode(id: DocumentId): PdfViewMode

    suspend fun setViewMode(id: DocumentId, mode: PdfViewMode)

    /** Keeps a copy of the PDF as it is now, as a version, before it is edited (FR-VWR-014). False when it could not be kept. */
    suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean

    /** A working copy of the PDF to edit, or null when there is none. The original is not touched by editing the copy. */
    suspend fun editCopy(id: DocumentId): File?

    /** Replaces the PDF with [edited], atomically, and removes [edited] (FR-VWR-014). False when it failed; the original is kept. */
    suspend fun replacePdf(id: DocumentId, edited: File): Boolean

    /** Removes a working copy that will not be used. */
    suspend fun discardEditCopy(copy: File)

    /** Trim margins on or off for the document, remembered with its view (FR-VWR-012). */
    suspend fun trimMargins(id: DocumentId): Boolean

    suspend fun setTrimMargins(id: DocumentId, trim: Boolean)
}

@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class DocumentViewerLibrary(
    private val documents: DocumentRepository,
    private val viewStates: PdfViewStateRepository,
) : ViewerLibrary {
    override suspend fun title(id: DocumentId): String? = documents.document(id)?.title

    override suspend fun pdfFile(id: DocumentId): File? = documents.pdfFile(id)

    override suspend fun viewMode(id: DocumentId): PdfViewMode = viewStates.viewMode(id)

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = viewStates.setViewMode(id, mode)

    override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean =
        documents.snapshotPdf(id, reason).isSuccess

    override suspend fun editCopy(id: DocumentId): File? = documents.editCopy(id)

    override suspend fun replacePdf(id: DocumentId, edited: File): Boolean =
        documents.replacePdf(id, edited).isSuccess

    override suspend fun discardEditCopy(copy: File) = documents.discardEditCopy(copy)

    override suspend fun trimMargins(id: DocumentId): Boolean = viewStates.trimMargins(id)

    override suspend fun setTrimMargins(id: DocumentId, trim: Boolean) = viewStates.setTrimMargins(id, trim)
}
