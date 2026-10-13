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
import app.openscanner.feature.camera.contract.CaptureMode

/**
 * The Long mode (M1 1.18-02, FR-CAP-025): a till roll or anything else too long for one frame, taken as overlapping pieces from
 * the top down and joined into one tall page when the person finishes.
 *
 * The camera shows the bottom of the last piece at the top of the viewfinder ([joinsPieces]), so the next piece is taken
 * repeating it: that repeated strip is what the stitcher lines the pieces up by. The prompts say the same in words. On Done the
 * pieces are joined ([CaptureContext.stitch]); when they cannot be (too little overlap, or a strip that fits in several places)
 * they stay as pages, and the person can join them again from the document screen with Stitch.
 */
class LongCaptureMode : CaptureMode {
    override val info: CaptureModeInfo = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_receipt_capture_mode_long",
        defaultFilterId = FilterIds.RECEIPT,
        defaultDocType = DocumentType.RECEIPT,
        sourceMode = SourceMode.LONG,
        // Each piece is taken when the person has moved down to it, not when an outline settles.
        supportsAutoCapture = false,
    )

    override val joinsPieces: Boolean get() = true

    override fun promptKey(pagesCaptured: Int): String = if (pagesCaptured == 0) "long_first" else "long_next"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.RECEIPT)
        context.setDocumentType(DocumentType.RECEIPT, confidence = null)
        // The joined page keeps its own shape, however long, rather than being fitted onto a sheet.
        context.setPageSize(PageSize(preset = PaperPreset.AUTO, fit = PageFit.CONTAIN, marginMm = 0f))
        return true
    }

    override suspend fun onSessionFinished(context: CaptureContext) {
        val pieces = context.capturedThisSession()
        if (pieces.size < 2) return
        // Null means the pieces stay as pages: recoverable, and a mode never throws a capture away.
        context.stitch(pieces)
    }

    companion object {
        const val MODE_ID = "long"
    }
}

/** The mode as a value, for the registry the app builds. */
val longCaptureMode: CaptureMode = LongCaptureMode()
