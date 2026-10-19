// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.photo

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Photo mode (FR-CAP-022, M1 1.20-01): a glossy print scanned without the glare of the lamp over it.
 *
 * One shot of a print under a light has a bright patch where the light reflects. The patch moves when the print is tilted, so
 * three or four shots, each tilted a little differently, have the glare in different places and between them show every part of
 * the picture clean. The mode walks the person through the shots (the prompt says to tilt the print after the first) and,
 * when they finish, hands the shots to the host to combine ([CaptureContext.fuseGlare]); the first shot is the one kept where it
 * is clean, so the result is as sharp as one shot.
 *
 * A photograph is not a page of text, so the mode keeps the colours as they are (no document filter) and **tolerates glare** in
 * detection: the glare is the very thing being worked around, and it must not make the detector lose the print's edges.
 *
 * Nothing is lost if the shots cannot be combined (they were taken from different spots, or the build cannot): they stay as
 * pages, and the person can try again from the document screen with Remove glare.
 */
class PhotoCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_photo_capture_mode_photo",
        defaultFilterId = FilterIds.ORIGINAL,
        defaultDocType = DocumentType.PHOTO,
        sourceMode = SourceMode.PHOTO,
    ),
    // A print is 3:2 (a 4 x 6) or 4:3, square for an instant photograph: anything from 1:1 to 2:1.
    preferredAspectRatio = 1.4f,
    aspectSpread = 1.5f,
    toleratesGlare = true,
    pagesPerItem = SHOTS,
) {
    override fun promptKey(pagesCaptured: Int): String = when {
        pagesCaptured == 0 -> "photo_first"
        pagesCaptured < SHOTS -> "photo_tilt"
        else -> "photo_done"
    }

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.ORIGINAL)
        context.setDocumentType(DocumentType.PHOTO, confidence = null)
        return true
    }

    override suspend fun onSessionFinished(context: CaptureContext) {
        val shots = context.capturedThisSession().take(MAX_SHOTS)
        if (shots.size < 2) return
        // Null means the shots could not be combined: they stay as they are, which is recoverable, and a mode never throws
        // a capture away.
        context.fuseGlare(shots)
    }

    companion object {
        const val MODE_ID = "photo"

        /** The shots the mode asks for. */
        const val SHOTS = 3

        /** The most shots that are combined; more would be a different print. */
        const val MAX_SHOTS = 4
    }
}

/** The mode as a value, for the registry the app builds. */
val photoCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = PhotoCaptureMode()
