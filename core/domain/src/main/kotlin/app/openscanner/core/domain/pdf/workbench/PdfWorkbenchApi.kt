// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow

/** What opening a library PDF for the workbench found. */
sealed interface WorkbenchOpen {
    data class Opened(val source: WorkbenchSource) : WorkbenchOpen

    /** The file is encrypted and no password was given. */
    data object PasswordRequired : WorkbenchOpen

    /** The file is encrypted and the password does not open it. */
    data object WrongPassword : WorkbenchOpen

    /** The file cannot be read as a PDF, or is missing from the library. */
    data class Failed(val reasonKey: String) : WorkbenchOpen
}

/** Where a job's output goes: a new library document, or the document it reads from, replaced after a version snapshot. */
sealed interface WorkbenchDestination {
    data object NewDocument : WorkbenchDestination

    data class Replace(val documentId: DocumentId) : WorkbenchDestination
}

/** What Extract images wrote: [saved] images in the ZIP, and [skipped] that could not be decoded (a stencil mask, a picture too large). */
data class ImagesExtracted(val saved: Int, val skipped: Int = 0)

/** The result of a write: the document it made or replaced, and how many pages it has. */
data class WorkbenchOutcome(val document: Document, val pageCount: Int)

/**
 * The page workbench as the screen sees it (phase 5.1). [PdfWorkbenchActions] is the implementation; the interface exists so the
 * ViewModel can be tested against a fake of the same operations.
 */
interface PdfWorkbenchApi {
    /** PDF documents in the library, as they change. */
    fun pdfDocuments(): Flow<List<Document>>

    /** Opens one library PDF to read its pages, its size and its rotation. */
    suspend fun open(documentId: DocumentId, password: String?): WorkbenchOpen

    /** Writes [job] as described by [destination] (FR-PDF-009 to 016). [onProgress] counts the pages written. */
    suspend fun write(job: WorkbenchJob, destination: WorkbenchDestination, onProgress: PageProgress? = null): OsResult<WorkbenchOutcome>

    /**
     * Makes a new document of the given [pages] of [source], each rendered as a picture at [dpi] and, when [deskew] is set, straightened
     * first (FR-PDF-016). The text layer of the source is not carried over: the result is what the page looks like. [pictureLabel]
     * is the word the new document's title carries, in the person's language.
     */
    suspend fun rasterize(
        source: WorkbenchSource,
        pages: List<Int>,
        dpi: Int,
        deskew: Boolean,
        ocr: Boolean,
        pictureLabel: String,
        onProgress: PageProgress? = null,
    ): OsResult<WorkbenchOutcome>

    /**
     * The kind of each of [pages] of [source]: a blank page, a separator sheet (when [detectSeparators] is set) or a page with content (FR-PDF-011).
     * Fails with a reason when separators are asked for and no barcode decoder is installed, so no split is made on a guess.
     */
    suspend fun classifyPages(source: WorkbenchSource, pages: List<Int>, detectSeparators: Boolean): OsResult<List<PageKind>>

    /** Writes a new document from [source] with the images of [pages] taken out, every other object kept (FR-PDF-017: remove images). */
    suspend fun removeImages(source: WorkbenchSource, pages: List<Int>, withoutImagesLabel: String): OsResult<WorkbenchOutcome>

    /**
     * Writes the images of [pages] of [source] into a ZIP on [output] (FR-PDF-017): a JPEG or JPEG 2000 untouched, any other image as a
     * PNG. Returns how many were written and how many could not be.
     */
    suspend fun extractImagesZip(source: WorkbenchSource, pages: List<Int>, output: java.io.OutputStream): OsResult<ImagesExtracted>

    /**
     * The newest version kept of [documentId]: after "Replace this document" it is the original the replacement snapshotted, which
     * the snackbar's Undo restores (Milestone R D4). Null when there is none; a fake without versions keeps the default.
     */
    suspend fun newestVersionId(documentId: DocumentId): String? = null

    /** Restores version [versionId] as the document's file: the Undo of "Replace this document". False when it could not. */
    suspend fun restoreVersion(documentId: DocumentId, versionId: String): Boolean = false
}
