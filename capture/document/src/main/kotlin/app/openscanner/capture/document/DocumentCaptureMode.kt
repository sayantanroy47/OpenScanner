// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.document

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Document mode: the default, and the first contribution to the `CaptureMode` seam
 * (FR-CAP-013).
 *
 * It captures the full frame for now. The detection pipeline arrives in Phase 5, and when it does
 * this mode needs no change: it already declares what it wants (any rectangle, no glare tolerance)
 * and the core supplies the rest. That is the proof the seam works, and Phase 8's five modes are
 * written the same way.
 *
 * The default filter is Auto, which Phase 7 implements as "pick colour, gray or B&W per page"; until
 * then it means the original, which is the honest default for an unprocessed capture.
 */
class DocumentCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "capture_mode_document",
        defaultFilterId = FilterIds.AUTO,
        defaultDocType = DocumentType.DOCUMENT,
        sourceMode = SourceMode.DOCUMENT,
    ),
) {
    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean = true

    companion object {
        const val MODE_ID = "document"
    }
}

/** The mode as a value, for the registry the app builds. */
val documentCaptureMode: CaptureMode = DocumentCaptureMode()
