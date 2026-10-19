// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.table

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PageFit
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Table mode (M1 1.22-02, FR-OCR-007): a table photographed to become a spreadsheet.
 *
 * What makes a table different from a page is what is done with it afterwards, not how it is taken: the page is read for its
 * words, the words are put into a grid of rows and columns, and the grid is shown for correction and exported as XLSX or CSV.
 * So the capture is the plain document one, tuned for the two things the grid needs: **lines that stay lines** (the colour
 * filter keeps thin rules where a harsh black-and-white one drops them) and **a page that keeps its own shape** (a wide table
 * is not squeezed onto a portrait sheet, which would shrink the type the recogniser has to read).
 *
 * The grid itself is made in the document pipeline, after the page's text is read, and shown from the document screen.
 */
class TableCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_table_capture_mode_table",
        defaultFilterId = FilterIds.MAGIC_COLOR,
        defaultDocType = DocumentType.TABLE,
        sourceMode = SourceMode.TABLE,
    ),
) {
    override fun promptKey(pagesCaptured: Int): String = "table_flat"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.MAGIC_COLOR)
        context.setDocumentType(DocumentType.TABLE, confidence = null)
        context.setPageSize(PageSize(preset = PaperPreset.AUTO, fit = PageFit.CONTAIN, marginMm = 0f))
        return true
    }

    companion object {
        const val MODE_ID = "table"
    }
}

/** The mode as a value, for the registry the app builds. */
val tableCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = TableCaptureMode()
