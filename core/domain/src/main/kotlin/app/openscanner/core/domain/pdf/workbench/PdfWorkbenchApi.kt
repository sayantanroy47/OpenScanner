// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.common.OsResult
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

    /** Writes [job] as described by [destination] (FR-PDF-009 to 016). */
    suspend fun write(job: WorkbenchJob, destination: WorkbenchDestination): OsResult<WorkbenchOutcome>

    /**
     * Makes a new document of the given [pages] of [source], each rendered as a picture at [dpi] and, when [deskew] is set, straightened
     * first (FR-PDF-016). The text layer of the source is not carried over: the result is what the page looks like.
     */
    suspend fun rasterize(source: WorkbenchSource, pages: List<Int>, dpi: Int, deskew: Boolean, ocr: Boolean): OsResult<WorkbenchOutcome>

    /**
     * The kind of each of [pages] of [source]: a blank page, a separator sheet (when [detectSeparators] is set) or a page with content (FR-PDF-011).
     * Fails with a reason when separators are asked for and no barcode decoder is installed, so no split is made on a guess.
     */
    suspend fun classifyPages(source: WorkbenchSource, pages: List<Int>, detectSeparators: Boolean): OsResult<List<PageKind>>

    /** Writes a new document from [source] with the images of [pages] taken out, every other object kept (FR-PDF-017: remove images). */
    suspend fun removeImages(source: WorkbenchSource, pages: List<Int>): OsResult<WorkbenchOutcome>

    /** Writes the images of [pages] of [source] into a ZIP on [output], each untouched (FR-PDF-017). Returns how many were written. */
    suspend fun extractImagesZip(source: WorkbenchSource, pages: List<Int>, output: java.io.OutputStream): OsResult<Int>
}
