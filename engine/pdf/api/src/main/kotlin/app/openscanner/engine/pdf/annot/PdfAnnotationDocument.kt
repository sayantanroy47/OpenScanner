// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

/**
 * An open PDF that can be annotated (M3 3.3, FR-ANN-001 to FR-ANN-006, FR-ANN-012).
 *
 * Annotations are standard PDF annotations: they are written into the file through MuPDF and saved incrementally, so the bytes
 * the file had before are still its first bytes. An open document is used from one place at a time, like the viewer's
 * [app.openscanner.engine.pdf.viewer.PdfDocument]; every method may suspend, and a cancelled caller stops waiting, but a write
 * that has started is finished (MuPDF cannot stop half of one).
 */
interface PdfAnnotationDocument {
    /** The annotations on a page, in the order the page lists them. Kinds the app does not write are left out. */
    suspend fun annotations(page: Int): List<PdfAnnotation>

    /**
     * Writes [annotation] as a new annotation on its page, and returns it with the id it was written under. Throws
     * [PdfAnnotationException] when MuPDF refuses it; the page is then as it was.
     */
    suspend fun add(annotation: PdfAnnotation): PdfAnnotation

    /**
     * Replaces the state of the annotation [PdfAnnotation.id] on [PdfAnnotation.page] with [annotation]. False when the page has
     * no such annotation or MuPDF refuses the write.
     */
    suspend fun update(annotation: PdfAnnotation): Boolean

    /** Removes annotation [id] from [page]. False when the page has no such annotation. */
    suspend fun remove(page: Int, id: Int): Boolean

    /**
     * Flattens every annotation of the document into its pages (FR-ANN-012, "flatten annotations only"): each one's drawing
     * becomes part of the page content, and the annotation itself is removed, so it can no longer be selected, edited or
     * exported. Links and form fields are not annotations to flatten and stay as they are. The change is in memory until
     * [save], like any other. Returns true when something was flattened, false when the document had nothing to flatten.
     * Throws [PdfAnnotationException] when MuPDF refuses; the document may then be flattened in part, and the caller reads the
     * pages again.
     */
    suspend fun flatten(): Boolean

    /**
     * The bytes of [annotation]'s attachment, read from the document without blocking the caller's thread when they were not read with
     * the page (R05-017); null when it has none or they cannot be read. A document that lists attachments with their bytes keeps
     * this default.
     */
    suspend fun attachmentBytes(annotation: PdfAnnotation): ByteArray? = annotation.attachment?.bytes?.takeIf { it.isNotEmpty() }

    /** The characters of a page with their quads, for choosing text to mark up. */
    suspend fun textQuads(page: Int): PdfTextQuads

    /** True when there are changes that [save] has not written yet. */
    suspend fun hasUnsavedChanges(): Boolean

    /**
     * Writes the changes into the file incrementally. Returns false when there was nothing to write. Throws
     * [PdfAnnotationException] when the file cannot be written.
     */
    suspend fun save(): Boolean
}

/**
 * The characters of one page with their quads (four corners each, in points from the top-left). [codePoints] and [quads] line
 * up: the quad of character `i` is the eight floats at `8 * i`, upper-left, upper-right, lower-left, lower-right. A line ends with
 * [NEWLINE], whose quad is empty.
 */
class PdfTextQuads(val codePoints: IntArray, val quads: FloatArray) {
    init {
        require(quads.size == codePoints.size * 8) { "Each character needs eight quad values" }
    }

    val size: Int get() = codePoints.size

    fun quad(index: Int): PdfQuad {
        val at = 8 * index
        return PdfQuad(
            upperLeft = PdfPoint(quads[at], quads[at + 1]),
            upperRight = PdfPoint(quads[at + 2], quads[at + 3]),
            lowerLeft = PdfPoint(quads[at + 4], quads[at + 5]),
            lowerRight = PdfPoint(quads[at + 6], quads[at + 7]),
        )
    }

    companion object {
        const val NEWLINE: Int = 10

        val EMPTY: PdfTextQuads = PdfTextQuads(IntArray(0), FloatArray(0))
    }
}

/** A write MuPDF refused, or a file that cannot be saved. The message is MuPDF's, for the log; the app says it plainly. */
class PdfAnnotationException(message: String) : Exception(message)
