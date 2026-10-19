// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.barcode

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Barcode mode (FR-CAP-019).
 *
 * The one mode whose subject is not a page, and so the one that does not take a photograph. The camera reads every
 * analysis frame for codes ([readsBarcodes]): it draws a box around what it finds and, once a code has been read twice
 * in a row, opens a sheet with what it means and what can be done with it. A barcode is read the instant it is
 * complete, and a steady-hand countdown to a shutter would only make the person hold a phone at a shelf for longer, so
 * auto-capture is off ([supportsAutoCapture]) and there is no shutter to press.
 *
 * What the code *is* - a web address, a Wi-Fi network, a contact - is the parser's job (`engine:barcode:api`), and what to
 * do about it is the result sheet's, after the person confirms. This class is only the mode's configuration: nothing
 * about reading a code lives here, which is what the previous version got wrong by carrying a decoder seam with no
 * decoder behind it.
 */
class BarcodeCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_barcode_capture_mode_barcode",
        defaultFilterId = FilterIds.BLACK_AND_WHITE,
        defaultDocType = DocumentType.BARCODE,
        sourceMode = SourceMode.BARCODE,
        supportsAutoCapture = false,
    ),
    readsBarcodes = true,
) {
    override fun promptKey(pagesCaptured: Int): String = PROMPT_POINT

    companion object {
        val MODE_ID: String = SourceMode.BARCODE.id

        /** The camera's prompt key for "point the phone at a code". */
        const val PROMPT_POINT = "barcode_point"
    }
}

/** The mode as a value, for the registry the app builds. */
val barcodeCaptureMode: CaptureMode = BarcodeCaptureMode()
