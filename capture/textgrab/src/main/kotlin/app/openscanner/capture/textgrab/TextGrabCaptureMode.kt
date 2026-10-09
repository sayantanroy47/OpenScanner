// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.textgrab

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Text grab mode (M1 1.15-01, FR-CAP-022).
 *
 * The subject is the words in front of the camera - a sign, a screen, a line in a book - and the product is text on the
 * clipboard, not a page in the library. So the mode creates no document ([createsDocument] is false): the camera takes a
 * still, reads it, and offers the lines to copy or share.
 *
 * Auto-capture is off. A person grabbing text points at what they want and presses the shutter; a camera that fires on its
 * own whenever the view is steady would read every sign they walk past and cover the screen with a sheet they did not ask for.
 * The filter is the original: nothing is rendered, so none applies.
 */
class TextGrabCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_textgrab_capture_mode_text_grab",
        defaultFilterId = FilterIds.ORIGINAL,
        defaultDocType = DocumentType.UNKNOWN,
        sourceMode = SourceMode.TEXT_GRAB,
        supportsAutoCapture = false,
    ),
    createsDocument = false,
) {
    override fun promptKey(pagesCaptured: Int): String = "textgrab_point"

    companion object {
        const val MODE_ID = "textgrab"
    }
}

/** The mode as a value, for the registry the app builds. */
val textGrabCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = TextGrabCaptureMode()
