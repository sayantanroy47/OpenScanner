// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * Reads the files a PDF carries inside it: the `EmbeddedFiles` tree the catalogue names (M2 6.2-02, FR-CNV-015).
 *
 * ZUGFeRD and Factur-X put the e-invoice's XML in that tree, so a PDF from an accounts system can be read without a second file.
 * The reader is the only part of the app that opens such a file; what the files mean is decided by the domain.
 */
interface PdfEmbeddedFiles {
    /**
     * The files embedded in the PDF at [path], in the order the tree lists them. An empty list when the PDF carries none, or when it
     * cannot be read: a file that does not open has no attachments to offer.
     */
    suspend fun read(path: String): List<PdfAttachment>

    /**
     * The embedded files of the PDF at [path] that [accept] takes, judged by name and declared size (null when the file does not
     * say) before any bytes are read, so a PDF carrying large attachments the caller does not want never has them copied into
     * memory. The declared size is the file's own claim: a caller with a limit checks the bytes it gets as well. The default reads
     * every file and filters afterwards.
     */
    suspend fun read(path: String, accept: (name: String, declaredBytes: Long?) -> Boolean): List<PdfAttachment> =
        read(path).filter { accept(it.name, it.bytes.size.toLong()) }
}
