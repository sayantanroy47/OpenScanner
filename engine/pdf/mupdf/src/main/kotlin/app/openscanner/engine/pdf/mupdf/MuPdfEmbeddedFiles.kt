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
 */
class MuPdfEmbeddedFiles(
    private val dispatchers: AppDispatchers,
) : PdfEmbeddedFiles {
    override suspend fun read(path: String): List<PdfAttachment> = withContext(dispatchers.io) {
        val handle = runCatching { NativePdfReader.open(path) }.getOrDefault(0L)
        try {
            if (handle == 0L || !NativePdfReader.isOpen(handle)) return@withContext emptyList()
            flattened(NativePdfReader.embeddedFiles(handle))
        } finally {
            if (handle != 0L) NativePdfReader.close(handle)
        }
    }

    /**
     * Lists the files first (name, media type and declared size) and reads the bytes only of those [accept] takes, one at a time,
     * so the attachments nobody asked for stay inside the PDF.
     */
    override suspend fun read(path: String, accept: (name: String, declaredBytes: Long?) -> Boolean): List<PdfAttachment> =
        withContext(dispatchers.io) {
            val handle = runCatching { NativePdfReader.open(path) }.getOrDefault(0L)
            try {
                if (handle == 0L || !NativePdfReader.isOpen(handle)) return@withContext emptyList()
                val listed = NativePdfReader.attachments(handle)
                val files = ArrayList<PdfAttachment>()
                var index = 0
                while (index * TRIPLE + TRIPLE <= listed.size) {
                    val at = index * TRIPLE
                    val name = (listed[at] as? String)?.takeIf { it.isNotEmpty() }
                    val media = listed[at + 1] as? String
                    val declared = (listed[at + 2] as? Int)?.takeIf { it >= 0 }?.toLong()
                    if (name != null && accept(name, declared)) {
                        NativePdfReader.attachmentBytes(handle, index)?.let { bytes ->
                            files += PdfAttachment(
                                name = name,
                                mimeType = media?.takeIf { it.isNotBlank() } ?: DEFAULT_MEDIA_TYPE,
                                bytes = bytes,
                            )
                        }
                    }
                    index++
                }
                files
            } finally {
                if (handle != 0L) NativePdfReader.close(handle)
            }
        }

    /** The native reader's flat list, in threes: name, media type and bytes. Anything that is not a complete triple is dropped. */
    internal fun flattened(flat: Array<Any?>): List<PdfAttachment> {
        val files = ArrayList<PdfAttachment>(flat.size / TRIPLE)
        var index = 0
        while (index + TRIPLE <= flat.size) {
            val name = flat[index] as? String
            val media = flat[index + 1] as? String
            val bytes = flat[index + 2] as? ByteArray
            if (name != null && bytes != null) {
                files += PdfAttachment(
                    name = name,
                    mimeType = media?.takeIf { it.isNotBlank() } ?: DEFAULT_MEDIA_TYPE,
                    bytes = bytes,
                )
            }
            index += TRIPLE
        }
        return files
    }

    private companion object {
        const val TRIPLE: Int = 3
        const val DEFAULT_MEDIA_TYPE: String = "application/octet-stream"
    }
}
