// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import java.io.File

/**
 * Why a PDF that gave no pages cannot be converted. [DocumentRasterizer.pageCount] answers 0 for a password and for damage alike, so the
 * reason is asked for here: a file that needs a password gets its own failure, and everything else is reported as unreadable (A4b-004,
 * A5-019).
 */
internal suspend fun DocumentRasterizer.unopenableFailure(file: File): ConversionFailure = when (openFailure(file)) {
    PdfOpenFailure.PASSWORD_REQUIRED, PdfOpenFailure.WRONG_PASSWORD -> ConversionFailure.PASSWORD_PROTECTED
    PdfOpenFailure.NO_PAGES -> ConversionFailure.NO_PAGES
    PdfOpenFailure.UNREADABLE, PdfOpenFailure.UNSAFE, null -> ConversionFailure.UNREADABLE_FILE
}
