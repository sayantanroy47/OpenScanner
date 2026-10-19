// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfConversionResult
import app.openscanner.engine.pdf.PdfDocumentConverter
import kotlinx.coroutines.withContext

/**
 * The XPS-to-PDF conversion, on MuPDF (phase 5.4b, FR-CNV-011).
 *
 * One edit session is opened for each conversion and ended when it returns, so no native state outlives the call. The work runs on
 * the IO dispatcher because a document is read and written whole.
 */
class MuPdfDocumentConverter(
    private val dispatchers: AppDispatchers,
) : PdfDocumentConverter {
    override suspend fun convert(
        source: String,
        format: String,
        destination: String,
        title: String,
    ): PdfConversionResult = withContext(dispatchers.io) {
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfConversionResult.Failed("MuPDF could not start")
        try {
            val pages = NativePdfEdit.convertToPdf(session, source, format, destination, title)
            if (pages > 0) {
                PdfConversionResult.Converted(destination, pages)
            } else {
                PdfConversionResult.Failed(NativePdfEdit.lastError(session))
            }
        } finally {
            NativePdfEdit.end(session)
        }
    }
}
