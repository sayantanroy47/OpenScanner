// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfConversionResult
import app.openscanner.engine.pdf.PdfDocumentConverter
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Makes a PDF from an XPS document (`.xps`, or `.oxps` for the Open Packaging form) (FR-CNV-011). The engine reads the document through
 * its own XPS handler, and each page keeps its size and what it draws; the document's outline becomes the PDF's bookmarks.
 *
 * The engine does the reading and the writing, so any failure it reports (a document it cannot open, one with no pages, a PDF it cannot
 * write) is reported as [ConversionFailure.UNREADABLE_FILE].
 */
class XpsToPdf(
    private val converter: PdfDocumentConverter,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Writes the XPS document in [source] to [destination] as a PDF titled [title] and returns what was made. Throws
     * [ConversionException] when the document cannot be read or the PDF cannot be written, and then no file is left at [destination]:
     * the engine may have started the PDF before it failed.
     */
    suspend fun convert(
        source: File,
        title: String,
        destination: File,
    ): FlowConversion {
        val format = formatOf(source)
        return withContext(dispatchers.io) {
            destination.absoluteFile.parentFile?.mkdirs()
            when (val result = converter.convert(source.absolutePath, format, destination.absolutePath, title)) {
                is PdfConversionResult.Converted -> {
                    FlowConversion(result.path, result.pageCount)
                }

                is PdfConversionResult.Failed -> {
                    destination.delete()
                    throw ConversionException(ConversionFailure.UNREADABLE_FILE)
                }
            }
        }
    }

    private companion object {
        /** The reader the engine picks by: the file's own form when it names one, the XPS form otherwise. */
        fun formatOf(source: File): String = if (source.extension.equals("oxps", ignoreCase = true)) ".oxps" else ".xps"
    }
}
