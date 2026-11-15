// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfAttachment
import app.openscanner.engine.pdf.PdfEmbeddedFiles
import kotlinx.coroutines.withContext

/**
 * Reads the files a PDF carries, with MuPDF's own parser (M2 6.2-02, FR-CNV-015).
 *
 * One reader is opened for the call and closed before it returns, as the rasterizer does. A file that will not open gives no
 * attachments rather than an error: an import that finds no e-invoice in a PDF is the ordinary case, not a failure.
 *
 * Both reads list the files first, with their name, media type, declared size and index, and read the bytes only of the files they
 * keep (R05-014): a PDF whose attachments are large costs nothing for the ones nobody asked for.
 */
class MuPdfEmbeddedFiles(
    private val dispatchers: AppDispatchers,
) : PdfEmbeddedFiles {
    override suspend fun read(path: String): List<PdfAttachment> = read(path) { _, _ -> true }

    /**
     * Lists the files (name, media type and declared size) and reads the bytes only of those [accept] takes, one at a time, so the
     * attachments nobody asked for stay inside the PDF.
     */
    override suspend fun read(path: String, accept: (name: String, declaredBytes: Long?) -> Boolean): List<PdfAttachment> =
        withContext(dispatchers.io) {
            val handle = runCatching { NativePdfReader.open(path) }.getOrDefault(0L)
            try {
                if (handle == 0L || !NativePdfReader.isOpen(handle)) return@withContext emptyList()
                val listed = NativePdfReader.embeddedFileInfo(handle)
                val files = ArrayList<PdfAttachment>()
                var at = 0
                while (at + FIELDS <= listed.size) {
                    val name = (listed[at] as? String)?.takeIf { it.isNotEmpty() }
                    val media = listed[at + 1] as? String
                    val declared = (listed[at + 2] as? Long)?.takeIf { it >= 0L }
                    val index = listed[at + 3] as? Int
                    if (name != null && index != null && accept(name, declared)) {
                        NativePdfReader.attachmentBytes(handle, index)?.let { bytes ->
                            files += PdfAttachment(
                                name = name,
                                mimeType = media?.takeIf { it.isNotBlank() } ?: DEFAULT_MEDIA_TYPE,
                                bytes = bytes,
                            )
                        }
                    }
                    at += FIELDS
                }
                files
            } finally {
                if (handle != 0L) NativePdfReader.close(handle)
            }
        }

    private companion object {
        /** Values per file in [NativePdfReader.embeddedFileInfo]: name, media type, declared size and index. */
        const val FIELDS: Int = 4
        const val DEFAULT_MEDIA_TYPE: String = "application/octet-stream"
    }
}
