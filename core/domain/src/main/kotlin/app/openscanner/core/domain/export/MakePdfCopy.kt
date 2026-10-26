// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Makes a PDF document from a scan, beside it (critique 2026-10-26, P0).
 *
 * A scan keeps pages, not a PDF file, and the PDF tools (Fill and sign, Edit content, Password, Make fillable…) read the file. The
 * copy is the same searchable PDF Share makes, kept in the library as a PDF document in the scan's folder, so the tool opens on it
 * and the scan is never changed. A PDF document is its own copy: it comes back as it is.
 */
class MakePdfCopy(
    private val export: ExportDocument,
    private val documents: DocumentRepository,
    private val dispatchers: AppDispatchers,
) {
    /** The PDF copy of [id], titled [title]; a failure when the scan is gone or the PDF could not be written. */
    suspend fun copyOf(id: DocumentId, title: String): OsResult<Document> {
        val scan = documents.document(id) ?: return OsResult.failure(OsError.NotFound)
        if (scan.kind == DocumentKind.PDF) return OsResult.success(scan)
        val artifact = export.export(scan, ExportSpec(format = ExportFormat.PDF, includeTextLayer = true))
            .getOrNull() ?: return OsResult.failure(OsError.Failed(FAILED))
        val cover = withContext(dispatchers.io) {
            scan.coverThumbPath?.let(::File)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
        }
        val copy = documents.createPdfDocument(
            title = title,
            source = File(artifact.path),
            pageCount = scan.pageCount,
            cover = cover,
        ) ?: return OsResult.failure(OsError.Failed(FAILED))
        scan.folder?.let { folder -> documents.moveToFolder(listOf(copy.id), folder) }
        return OsResult.success(copy.copy(folder = scan.folder))
    }

    private companion object {
        const val FAILED = "pdf_copy_failed"
    }
}
