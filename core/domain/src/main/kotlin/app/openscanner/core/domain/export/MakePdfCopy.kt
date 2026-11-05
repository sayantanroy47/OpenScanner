// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.document.PdfCopyLink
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
 *
 * A scan has one copy (A14-007). The copy is linked to the scan when it is made, so the next tool reuses it rather than making
 * another: as it is while the scan is unchanged, built again in place when the scan has changed since. A rebuild keeps the copy's
 * previous file as a version first, so what the person did on the copy (a signature, filled fields) can be restored.
 */
class MakePdfCopy(
    private val export: ExportDocument,
    private val documents: DocumentRepository,
    private val dispatchers: AppDispatchers,
) {
    /** The PDF copy of [id], titled [title] when it is made new; a failure when the scan is gone or the PDF could not be written. */
    suspend fun copyOf(id: DocumentId, title: String): OsResult<Document> {
        val scan = documents.document(id) ?: return OsResult.failure(OsError.NotFound)
        if (scan.kind == DocumentKind.PDF) return OsResult.success(scan)
        val existing = documents.pdfCopyOf(scan.id)
        if (existing != null && existing.isCurrent) return OsResult.success(existing.document)
        // The version of the scan the copy is built from is read before the build, so an edit made while it runs marks it stale.
        val link = PdfCopyLink(scan.id, scan.updatedAt)
        val exported = export.export(scan, ExportSpec(format = ExportFormat.PDF, includeTextLayer = true))
        val artifact = exported.getOrNull() ?: return OsResult.failure(failureOf(exported.errorOrNull()))
        val cover = withContext(dispatchers.io) {
            scan.coverThumbPath?.let(::File)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
        }
        if (existing != null) {
            refreshed(existing.document, File(artifact.path), scan.pageCount, link, cover)?.let { return OsResult.success(it) }
        }
        val copy = documents.createPdfDocument(
            title = title,
            source = File(artifact.path),
            pageCount = scan.pageCount,
            cover = cover,
            pdfCopyOf = link,
        ) ?: return OsResult.failure(OsError.Failed(FAILED))
        scan.folder?.let { folder -> documents.moveToFolder(listOf(copy.id), folder) }
        return OsResult.success(copy.copy(folder = scan.folder))
    }

    /**
     * [copy] built again from [source], its old file kept as a version first; null when that could not be done, and then the copy is
     * unlinked and left as it is, so the person's work on it is never overwritten without a version, and a new copy is made instead.
     */
    private suspend fun refreshed(copy: Document, source: File, pageCount: Int, link: PdfCopyLink, cover: ByteArray?): Document? {
        if (documents.documentVersions.snapshotPdf(copy.id.value, SNAPSHOT_REASON) == null) {
            OsLog.w("PdfCopy", "the old copy could not be kept as a version; a new copy is made")
            documents.unlinkPdfCopy(copy.id)
            return null
        }
        // The export stays in the share cache: the copy takes a file of its own, which the refresh moves into place.
        val work = documents.pdfWorkFile(copy.id)
        val staged = withContext(dispatchers.io) { runCatching { source.copyTo(work, overwrite = true) }.isSuccess }
        if (!staged || !documents.refreshPdfCopy(copy.id, work, pageCount, link).isSuccess) {
            withContext(dispatchers.io) { work.delete() }
            // Left as it was, and no longer the scan's copy: the new one made instead is.
            documents.unlinkPdfCopy(copy.id)
            return null
        }
        documents.refreshPdfCover(copy.id, cover)
        return documents.document(copy.id)
    }

    /** The export's own failure when it names the pages it could not draw (A4c-010), so the copy step can say which; else a generic one. */
    private fun failureOf(error: OsError?): OsError =
        if (error != null && error.pagesNotDrawn.isNotEmpty()) error else OsError.Failed(FAILED)

    private companion object {
        const val FAILED = "pdf_copy_failed"

        /** The reason the copy's previous build is kept under, as the PDF tools name theirs. */
        const val SNAPSHOT_REASON = "pdf-copy"
    }
}
