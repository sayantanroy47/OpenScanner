// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.idcard

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The ID Card mode (FR-CAP-017).
 *
 * A card is the one subject where the obvious filter is the wrong one. Every other mode can desaturate,
 * threshold or whitening its way to a cleaner page; a card carries meaning in its colour - a passport's
 * guilloche, a hologram, a national flag - and a black-and-white card is a worse record than a slightly
 * grey one.
 *
 * So this mode picks the gentlest filter in the set and turns white balance on, which corrects the
 * colour cast of whatever light the card was photographed under without touching saturation. It also
 * turns auto-capture off: a card is held, not laid down, and a hand holding a card is never still for
 * the four consecutive frames the guidance engine wants, so arming it would mean the shutter never
 * fires on its own and the user would think the mode was broken.
 */
class IdCardCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_idcard_capture_mode_id_card",
        defaultFilterId = FilterIds.ID_CARD,
        defaultDocType = DocumentType.ID_CARD,
        sourceMode = SourceMode.ID_CARD,
        // Held, not laid down: see the class comment.
        supportsAutoCapture = false,
    ),
) {
    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        // The card's colour is the record, so the mode applies its filter itself rather than relying on
        // the filter strip's auto choice (FR-CAP-014), which would pick black-and-white for a card that
        // happens to have a lot of white space.
        context.setFilter(context.lastPageId(), FilterIds.ID_CARD)
        context.setDocumentType(DocumentType.ID_CARD, confidence = null)
        return true
    }

    companion object {
        const val MODE_ID = "id_card"
    }
}

/** The mode as a value, for the registry the app builds. */
val idCardCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = IdCardCaptureMode()
