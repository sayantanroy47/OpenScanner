// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.pdf.PdfViewStateRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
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

    /** One value each time the document's file is written over, so the viewer reads the pages again (M3 3.4, FR-SIG-004). */
    fun fileChanges(id: DocumentId): Flow<Unit>
}

@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class DocumentViewerLibrary(
    private val documents: DocumentRepository,
    private val viewStates: PdfViewStateRepository,
    private val changes: DocumentFileChanges,
) : ViewerLibrary {
    override suspend fun title(id: DocumentId): String? = documents.document(id)?.title

    override suspend fun pdfFile(id: DocumentId): File? = documents.pdfFile(id)

    override suspend fun viewMode(id: DocumentId): PdfViewMode = viewStates.viewMode(id)

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = viewStates.setViewMode(id, mode)

    override fun fileChanges(id: DocumentId): Flow<Unit> = changes.changes(id)
}
