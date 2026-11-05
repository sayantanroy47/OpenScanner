// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.passport

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PageFit
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Passport mode (M1 1.14-03, FR-CAP-020).
 *
 * The subject is the data page: 125 x 88 mm in the ICAO 9303 booklet, with the two lines of the machine-readable zone
 * along its bottom edge. The zone is what the app reads, and it is small, set in a typeface (OCR-B) the text recogniser
 * was not trained on, so the capture matters more here than in any other mode: the page has to fill the frame, flat,
 * with no glare across the zone. The mode therefore keeps auto-capture on (a passport lies on a table, and stillness is
 * what makes its small print legible) and does **not** tolerate glare, which on a laminated page falls across exactly
 * that band.
 *
 * Colour is kept (the same gentle filter as the ID card): the page's security printing is part of the record.
 *
 * Reading the zone is not done here. It needs the recognised text, which exists only after the page is stored and has
 * been through OCR, so it runs in the document pipeline (`DocumentFieldsStage`) and the fields are stored with the
 * document.
 */
class PassportCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_passport_capture_mode_passport",
        defaultFilterId = FilterIds.ID_CARD,
        defaultDocType = DocumentType.PASSPORT,
        sourceMode = SourceMode.PASSPORT,
    ),
    // 125 / 88; a TD1 or TD2 identity card is 1.58 and 1.42, inside the spread.
    preferredAspectRatio = PAGE_ASPECT,
    aspectSpread = 1.15f,
    toleratesGlare = false,
) {
    override fun promptKey(pagesCaptured: Int): String = "passport_page"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        context.setFilter(context.lastPageId(), FilterIds.ID_CARD)
        context.setDocumentType(DocumentType.PASSPORT, confidence = null)
        context.setPageSize(PageSize(preset = PaperPreset.AUTO, fit = PageFit.CONTAIN, marginMm = 0f))
        // The zone is what the app reads: when the shot does not show its lines, say so now, while the passport is still
        // on the table, rather than after the recogniser has failed (M1 1.14). The shot is kept either way.
        // The look is a pass over the whole picture, so it runs off the thread that took the shot (the mode is called on the
        // view model's main thread).
        val look = context.lumaOf(context.lastPageId(), ZONE_LOOK_EDGE)
        if (look != null && !withContext(Dispatchers.Default) { ZoneCheck.seen(look) }) context.note(NOTE_NO_ZONE)
        return true
    }

    companion object {
        const val MODE_ID = "passport"

        /** The note when a shot does not show the machine-readable zone. */
        const val NOTE_NO_ZONE = "passport_no_zone"

        /** The zone's characters are small: the shot is looked at this big on its long side. */
        private const val ZONE_LOOK_EDGE = 1600

        /** 125 x 88 mm. */
        const val PAGE_ASPECT = 125f / 88f
    }
}

/** The mode as a value, for the registry the app builds. */
val passportCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = PassportCaptureMode()
