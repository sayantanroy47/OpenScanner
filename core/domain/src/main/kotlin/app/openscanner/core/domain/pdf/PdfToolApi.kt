// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.OsResult
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import kotlinx.coroutines.flow.Flow

/**
 * The PDF tools as the screens see them (M3 phase 3.5).
 *
 * [PdfToolActions] is the one implementation, over the library and MuPDF. The interface exists so the page-tool ViewModels can be
 * tested against a fake of the same operations, and so a tools hub or a viewer can offer the same tools without a second copy of
 * the rules. Every operation is described in [PdfToolActions].
 */
interface PdfToolApi {
    /** PDF documents in the library, as they change. */
    fun pdfDocuments(): Flow<List<Document>>

    /** One document, or null when there is no such document. */
    suspend fun document(documentId: DocumentId): Document?

    /** Opens a PDF document's file to read its pages, bookmarks and permissions. */
    suspend fun inspect(documentId: DocumentId, password: String?): PdfOpenResult

    /**
     * Saves [pages] as the document's pages (FR-PDF-001): reordered, rotated, removed, duplicated, with blank pages and pages inserted
     * from other library PDFs. A save in place when the file allows it; otherwise the file is written again.
     */
    suspend fun editPages(documentId: DocumentId, password: String?, info: PdfInfo, pages: List<OutputPage>): OsResult<Unit>

    /** Writes [pages], in their order, as a new document (FR-PDF-001: extract). The original is not changed. */
    suspend fun extract(documentId: DocumentId, password: String?, info: PdfInfo, pages: List<OutputPage>): OsResult<Document>

    /** Makes a new document from several PDF documents (FR-PDF-002). */
    suspend fun merge(requests: List<MergeRequest>, title: String, bookmarkEachFile: Boolean): OsResult<Document>

    /** Splits a PDF document into new documents (FR-PDF-003). */
    suspend fun split(documentId: DocumentId, password: String?, info: PdfInfo, mode: SplitMode): OsResult<SplitOutcome>

    /** The predicted size of the document at [compression], before anything is written (FR-PDF-004). */
    suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
    ): OsResult<Long>

    /** The best compression setting whose predicted size is under [targetBytes] (FR-PDF-004). */
    suspend fun fitToTarget(documentId: DocumentId, password: String?, info: PdfInfo, targetBytes: Long): OsResult<CompressFit>

    /** Writes a compressed copy as a new document (FR-PDF-004). */
    suspend fun compress(documentId: DocumentId, password: String?, info: PdfInfo, compression: PdfCompression): OsResult<Document>

    /** Writes a password-protected copy as a new document, with permissions (FR-PDF-007). */
    suspend fun protect(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfPermissions,
    ): OsResult<Document>

    /** Writes a copy without its password and restrictions, as a new document (FR-PDF-007). */
    suspend fun unlock(documentId: DocumentId, password: String?, info: PdfInfo): OsResult<Document>
}
