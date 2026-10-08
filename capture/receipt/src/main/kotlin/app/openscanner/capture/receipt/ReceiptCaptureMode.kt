// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.receipt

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
 * The Receipt mode (FR-CAP-018).
 *
 * A receipt is the opposite of a page: long, narrow, printed on thermal paper that has already started
 * to fade, and often creased. Two consequences, and both are in the configuration rather than in code:
 *
 * - the filter is the receipt one, which trades colour for contrast and lifts the shadow a crease
 *   casts. A faded receipt in colour is grey on grey;
 * - the paper preset is `AUTO`, so a 3:1 receipt is a 3:1 page rather than being letterboxed onto A4
 *   with two thirds of the sheet blank. This is the one mode where composing onto paper would actively
 *   make the record worse.
 *
 * Auto-capture stays on: a receipt is laid flat, and stillness is exactly what makes its small print
 * legible.
 */
class ReceiptCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_receipt_capture_mode_receipt",
        defaultFilterId = FilterIds.RECEIPT,
        defaultDocType = DocumentType.RECEIPT,
        sourceMode = SourceMode.RECEIPT,
    ),
    // A receipt is as long as the shop made it: 1:1.5 for a card slip, 1:6 for a supermarket till roll. A single ratio
    // would punish most of them, so the prior is the middle of that range and the spread covers both ends (1.7-06).
    preferredAspectRatio = 3f,
    aspectSpread = 2.2f,
) {
    override fun promptKey(pagesCaptured: Int): String = "receipt_whole"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.RECEIPT)
        context.setDocumentType(DocumentType.RECEIPT, confidence = null)
        // Keep the receipt's own shape rather than padding it onto a sheet (FR-EDT-006's AUTO preset).
        context.setPageSize(PageSize(preset = PaperPreset.AUTO, fit = PageFit.CONTAIN, marginMm = 0f))
        return true
    }

    companion object {
        const val MODE_ID = "receipt"
    }
}

/** The mode as a value, for the registry the app builds. */
val receiptCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = ReceiptCaptureMode()
