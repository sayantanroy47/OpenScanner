// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.whiteboard

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Whiteboard mode (FR-CAP-016).
 *
 * A whiteboard is the hardest exposure problem in the app: a glossy surface under ceiling lights has a
 * specular hotspot that clips, and its edges fall off into the room's shadow. The mode's whole job is
 * the shadow pass, which the pipeline applies per page; the capture itself is the same as any other.
 *
 * It keeps colour, because whiteboard markers come in four colours and the difference between them is
 * usually the point of the photograph - a diagram where every stroke is black is a worse record than
 * one where it is not.
 */
class WhiteboardCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_whiteboard_capture_mode_whiteboard",
        defaultFilterId = FilterIds.WHITEBOARD,
        defaultDocType = DocumentType.WHITEBOARD,
        sourceMode = SourceMode.WHITEBOARD,
    ),
    // A board is a wide rectangle that usually fills most of the frame; anything from 4:3 to 3:1 is a board.
    preferredAspectRatio = 1.6f,
    aspectSpread = 1.9f,
    // The gloss of a whiteboard is a bright smear across the page, which the detector reads as a lost edge. The
    // hints let a large, faint quad stand rather than falling back to the full frame (1.7-05).
    toleratesGlare = true,
) {
    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.WHITEBOARD)
        context.setDocumentType(DocumentType.WHITEBOARD, confidence = null)
        return true
    }

    companion object {
        const val MODE_ID = "whiteboard"
    }
}

/** The mode as a value, for the registry the app builds. */
val whiteboardCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = WhiteboardCaptureMode()
