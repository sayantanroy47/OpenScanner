// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.form.PdfFormDesignDocument
import app.openscanner.engine.pdf.form.PdfFormDesignEngine
import app.openscanner.engine.pdf.mupdf.viewer.JniPdfNative
import app.openscanner.engine.pdf.mupdf.viewer.MuPdfDocument
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import java.io.File

/**
 * The reader: opens PDFs with MuPDF for the viewer (M3 3.1, ADR-0002), and for form design (M4 4.2).
 *
 * Each open document gets its own actor, a dispatcher of parallelism one, so two documents read at once do not wait for each
 * other while each document's MuPDF work stays serialised. The engine itself holds no native state.
 */
class MuPdfEngine(
    private val dispatchers: AppDispatchers,
) : PdfEngine, PdfFormDesignEngine {
    override suspend fun open(source: PdfSource, password: String?): PdfDocument =
        MuPdfDocument.open(JniPdfNative, source, password, dispatchers.limited(ACTOR_NAME, parallelism = 1))

    override suspend fun openForDesign(path: File, password: String?): PdfFormDesignDocument =
        MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(path), password, dispatchers.limited(ACTOR_NAME, parallelism = 1))

    private companion object {
        const val ACTOR_NAME = "pdf-document"
    }
}
