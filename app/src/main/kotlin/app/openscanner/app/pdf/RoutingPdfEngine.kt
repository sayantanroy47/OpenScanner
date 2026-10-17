// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.pdf

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource

/**
 * The viewer's one engine, which chooses the process by where the document came from (phase 4.5 with the external-open path of 3.2).
 *
 * A document the library owns is a file the app holds, and it is read in process by [library]. A document from outside the app arrives
 * as a descriptor another app granted, or as a recent external file that the app holds a descriptor for, and it is read in the isolated
 * worker by [external] (FR-SEC-013). The source decides, so a caller never names a process. The password is passed to whichever engine
 * reads the document, unchanged: the worker receives it in its open request and nowhere else.
 */
class RoutingPdfEngine(
    private val library: PdfEngine,
    private val external: PdfEngine,
) : PdfEngine {
    override suspend fun open(source: PdfSource, password: String?): PdfDocument = when (source) {
        is PdfSource.FilePath -> library.open(source, password)
        is PdfSource.Descriptor -> external.open(source, password)
    }
}
