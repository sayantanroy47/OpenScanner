// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.OsResult
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfTextLine
import kotlinx.coroutines.flow.Flow

/**
 * What [PdfToolApi.editContent] did: the editor's result, and the id of the version the file was kept as before the edit, which is
 * what an undo restores. [snapshotId] is null when the version could not be taken, and then nothing was edited.
 */
data class ContentEditOutcome(val result: PdfContentResult, val snapshotId: String?)

/**
 * Progress of a write, in pages: [done] of [total] pages are in the output so far. It is called once with `done = 0` before the first
 * page, then after each page. The work calls it on its own thread, so a listener should only publish the numbers.
 */
typealias PageProgress = (done: Int, total: Int) -> Unit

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
    suspend fun editPages(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress? = null,
    ): OsResult<Unit>

    /** Writes [pages], in their order, as a new document (FR-PDF-001: extract). The original is not changed. */
    suspend fun extract(documentId: DocumentId, password: String?, info: PdfInfo, pages: List<OutputPage>): OsResult<Document>

    /**
     * [extract], reporting each page written to [onProgress] (A6b-031), so a long selection shows its count and can be stopped. A fake
     * that reports no progress keeps this default, which writes without it.
     */
    suspend fun extract(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Document> = extract(documentId, password, info, pages)

    /** Makes a new document from several PDF documents (FR-PDF-002). */
    suspend fun merge(
        requests: List<MergeRequest>,
        title: String,
        bookmarkEachFile: Boolean,
        onProgress: PageProgress? = null,
    ): OsResult<Document>

    /** Splits a PDF document into new documents (FR-PDF-003). */
    suspend fun split(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
        onProgress: PageProgress? = null,
    ): OsResult<SplitOutcome>

    /** The predicted size of the document at [compression], before anything is written (FR-PDF-004). */
    suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
    ): OsResult<Long>

    /**
     * [predictCompression], reporting the measurement to [onProgress] (R10b-011): the files it writes to measure, counted as they are written,
     * and the last call is total of total. Cancelling the caller stops it before the next file is written. A fake keeps this default.
     */
    suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
        onProgress: PageProgress?,
    ): OsResult<Long> = predictCompression(documentId, password, info, compression)

    /** The best compression setting whose predicted size is under [targetBytes] (FR-PDF-004). */
    suspend fun fitToTarget(documentId: DocumentId, password: String?, info: PdfInfo, targetBytes: Long): OsResult<CompressFit>

    /**
     * [fitToTarget], reporting the search to [onProgress] (X1-009, A6b-031): [PageProgress]'s `done` counts the settings measured so far
     * and `total` is the most the search can measure, and the last call is `total of total`. A fake keeps this default.
     */
    suspend fun fitToTarget(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        targetBytes: Long,
        onProgress: PageProgress?,
    ): OsResult<CompressFit> = fitToTarget(documentId, password, info, targetBytes)

    /** The images each page draws, with the size and the box each is drawn in (phase 5.5, FR-PDF-020, FR-PDF-012). */
    suspend fun images(documentId: DocumentId, password: String?): PdfReadResult<List<PdfImageInfo>>

    /** The text lines of page [pageIndex] in reading order, with their boxes (phase 5.5, FR-PDF-012). Reading changes nothing. */
    suspend fun textLines(documentId: DocumentId, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>>

    /**
     * Applies [edits] to the document's own file, after a version snapshot of it (FR-PDF-012). The file changes only when every edit
     * succeeds; [ContentEditOutcome.snapshotId] is the version an undo restores.
     */
    suspend fun editContent(documentId: DocumentId, password: String?, edits: List<PdfContentEdit>): ContentEditOutcome

    /** Restores version [snapshotId] as the document's file: the undo of a content edit (FR-PDF-012, FR-LIB-012). */
    suspend fun restoreVersion(documentId: DocumentId, snapshotId: String): OsResult<Unit>

    /**
     * The newest version kept of [documentId]: after "Compress in place" it is the original the write snapshotted, which the
     * snackbar's Undo restores with [restoreVersion] (Milestone R D4). Null when there is none; a fake keeps the default.
     */
    suspend fun newestVersionId(documentId: DocumentId): String? = null

    /**
     * Writes [compression] over the document's own file, after a version snapshot (FR-PDF-020). A file that is encrypted is refused,
     * because a rewrite would drop its protection.
     */
    suspend fun compressInPlace(documentId: DocumentId, password: String?, info: PdfInfo, compression: PdfCompression): OsResult<Unit>

    /**
     * [compressInPlace], reporting the pages written to [onProgress] (R10b-011). Stopped before the copy is whole, the file is left as it was:
     * the copy is written beside it and only then replaces it. A fake keeps this default.
     */
    suspend fun compressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Unit> = compressInPlace(documentId, password, info, compression)

    /** Writes a compressed copy as a new document (FR-PDF-004). */
    suspend fun compress(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress? = null,
    ): OsResult<Document>

    /** Writes a password-protected copy as a new document, with permissions (FR-PDF-007). */
    suspend fun protect(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfPermissions,
        onProgress: PageProgress? = null,
    ): OsResult<Document>

    /** Writes a copy without its password and restrictions, as a new document (FR-PDF-007). */
    suspend fun unlock(documentId: DocumentId, password: String?, info: PdfInfo, onProgress: PageProgress? = null): OsResult<Document>
}
