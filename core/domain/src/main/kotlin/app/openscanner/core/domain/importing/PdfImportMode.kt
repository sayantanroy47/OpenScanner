// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

/**
 * What happens to a PDF the person chose to import (M3 3.1, FR-CAP-012: "as PDF documents or 'edit as scan'").
 *
 * [DOCUMENT] keeps the file exactly as it was given, as a PDF document that the viewer opens. It is the default. [SCAN] draws
 * each page into a new scan, through the same path a picture takes, so the scan's pipeline can crop, enhance and read it.
 * [name] is what the import worker stores in its input data, so an unknown name from a newer build reads as the default.
 */
enum class PdfImportMode {
    DOCUMENT,
    SCAN,
    ;

    companion object {
        val DEFAULT: PdfImportMode = DOCUMENT

        fun fromName(name: String?): PdfImportMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
