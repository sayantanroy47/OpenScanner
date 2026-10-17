// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * Converts a document a PDF engine can open but the app does not otherwise read (phase 5.4b, FR-CNV-011) into a PDF.
 *
 * The v1.0 engine is MuPDF, which opens XPS through its own document handler. Each page keeps its size and what it draws, and the
 * outline becomes the PDF's bookmarks when it has one. Callers see only this interface, as they see [PdfExporter].
 */
interface PdfDocumentConverter {
    /**
     * Writes every page of the document at [source] to [destination] as a PDF titled [title]. [format] names the document's format
     * by the extension or media type the engine picks its reader by (`.xps`, `.oxps`).
     */
    suspend fun convert(
        source: String,
        format: String,
        destination: String,
        title: String,
    ): PdfConversionResult
}

/** The outcome of a [PdfDocumentConverter.convert]. */
sealed interface PdfConversionResult {
    /** The PDF at [path] was written, with [pageCount] pages. */
    data class Converted(val path: String, val pageCount: Int) : PdfConversionResult

    /** The document could not be read or the PDF could not be written; [message] is the engine's reason, for a log. */
    data class Failed(val message: String) : PdfConversionResult
}
