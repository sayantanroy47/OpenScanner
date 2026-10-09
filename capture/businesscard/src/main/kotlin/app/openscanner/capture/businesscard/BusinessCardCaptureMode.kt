// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.businesscard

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
 * The Business card mode (M1 1.14-01, FR-CAP-021).
 *
 * A card is small, usually glossy, and printed on a coloured ground: a logo's colours are part of what the person is
 * keeping. So the mode takes the same gentle, colour-keeping filter the ID card does (white balance and a little
 * sharpening, no thresholding) rather than a document filter that would turn a teal card grey.
 *
 * The page is the card's own shape ([PaperPreset.AUTO]), not a card floating on an A4 sheet: the card's text is read for
 * its contact details afterwards, and a small card on a big sheet would cost the recogniser most of its pixels.
 *
 * The detector is told the shape: 85 x 55 mm, the common European size. The spread is wide enough to take the North
 * American 3.5 x 2 inch card (1.75) and the Japanese 91 x 55 mm (1.65), and a quad far from all three is believed less.
 */
class BusinessCardCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_businesscard_capture_mode_business_card",
        defaultFilterId = FilterIds.ID_CARD,
        defaultDocType = DocumentType.BUSINESS_CARD,
        sourceMode = SourceMode.BUSINESS_CARD,
    ),
    preferredAspectRatio = CARD_ASPECT,
    aspectSpread = 1.2f,
) {
    override fun promptKey(pagesCaptured: Int): String = "businesscard_fit"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.ID_CARD)
        context.setDocumentType(DocumentType.BUSINESS_CARD, confidence = null)
        context.setPageSize(PageSize(preset = PaperPreset.AUTO, fit = PageFit.CONTAIN, marginMm = 0f))
        return true
    }

    companion object {
        const val MODE_ID = "businesscard"

        /** 85 x 55 mm. */
        const val CARD_ASPECT = 85f / 55f
    }
}

/** The mode as a value, for the registry the app builds. */
val businessCardCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = BusinessCardCaptureMode()
