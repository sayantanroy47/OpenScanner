// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.edit

import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.viewer.PdfSize
import java.io.File

/**
 * Opens an existing PDF for editing (M3 5.2, FR-OCR-015, FR-PDF-022).
 *
 * An editor works on a file it is given, and the caller gives it a copy: the original stays as it was until the copy is
 * ready. The engine is one per process; each [open] gives its own [PdfEditor].
 */
interface PdfEditEngine {
    /**
     * Opens [file] for editing. Throws [PdfEditException] when it is not a PDF this engine can change, and
     * [app.openscanner.engine.pdf.viewer.PdfOpenException] when it needs a password to open.
     */
    suspend fun open(file: File): PdfEditor

    /**
     * Opens [file] for editing with [password] (R10c-011), held only for this call. Throws
     * [app.openscanner.engine.pdf.viewer.PdfOpenException] when the file needs a password that was not given or the one given is refused.
     * An editor of an encrypted file saves incrementally with the file's own encryption; [PdfEditor.encrypted] says it is one. A fake
     * that has no passwords keeps this default.
     */
    suspend fun open(file: File, password: String?): PdfEditor = open(file)
}

/**
 * One PDF open for editing. Changes are made in memory and written by [saveIncrementally], which appends only what changed to
 * the file, so the rest of the file's bytes are kept as they were.
 *
 * Used from one place at a time. Every method may throw [PdfEditException]; after one, the editor's state is not to be relied
 * on, and the caller discards the copy.
 */
interface PdfEditor {
    val pageCount: Int

    /** True when the file is encrypted. Its incremental save keeps the encryption; a caller that writes the file anew must refuse it. */
    val encrypted: Boolean get() = false

    /**
     * Adds an invisible text layer for page [index]: each word drawn at its box (in the page's own fractions, see [PdfWord]),
     * so a viewer can select and search it while the page looks as it did. [size] is the page's size in points.
     */
    suspend fun addTextLayer(index: Int, words: List<PdfWord>, size: PdfSize)

    /** Replaces the whole bookmark tree with [entries], which must be a valid tree (see [app.openscanner.engine.pdf.structure.Outline]). */
    suspend fun replaceOutline(entries: List<OutlineEntry>)

    /** Replaces the page labels with [ranges], which must be normalised (see [app.openscanner.engine.pdf.structure.PageLabels.normalise]). */
    suspend fun replacePageLabels(ranges: List<PageLabelRange>)

    /** The page label ranges the document holds now, in page order. Empty when it has none. Reading changes nothing. */
    suspend fun pageLabelRanges(): List<PageLabelRange>

    /** Writes the changes to the file, appending them after the existing content. */
    suspend fun saveIncrementally()

    /** Releases the document. The file is not written by closing; only [saveIncrementally] writes it. */
    suspend fun close()
}

/** An edit or save that the engine could not make. [message] is for the log, never for the person. */
class PdfEditException(message: String, cause: Throwable? = null) : Exception(message, cause)
