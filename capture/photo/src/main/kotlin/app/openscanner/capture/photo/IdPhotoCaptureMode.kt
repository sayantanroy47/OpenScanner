// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.photo

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.CaptureMode

/**
 * The ID photo mode (M1 1.20-02): a picture of a person, taken to become a passport or visa photograph.
 *
 * A face is not a page: the whole picture is kept (no outline is looked for, the crop is the full frame) with its colours as
 * they are, and one shot is enough, so the session finishes on the shutter and goes straight to the ID photo maker, where the
 * head is framed under the preset's guide and the sheet is made. The picture stays in the library as a photo document.
 */
class IdPhotoCaptureMode : CaptureMode {
    override val info: CaptureModeInfo = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_photo_capture_mode_idphoto",
        defaultFilterId = FilterIds.ORIGINAL,
        defaultDocType = DocumentType.PHOTO,
        sourceMode = SourceMode.ID_PHOTO,
        // A person is taken when they are ready, not when a page outline settles.
        supportsAutoCapture = false,
    )

    // A lamp's reflection on a forehead is not a reason to refuse the shot.
    override val toleratesGlare: Boolean get() = true

    override val opensIdPhotoMaker: Boolean get() = true

    override fun promptKey(pagesCaptured: Int): String = "idphoto"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        val page = context.lastPageId()
        context.setCrop(page, Quad.FULL)
        context.setFilter(page, FilterIds.ORIGINAL)
        context.setDocumentType(DocumentType.PHOTO, confidence = null)
        return true
    }

    companion object {
        const val MODE_ID = "idphoto"
    }
}

/** The mode as a value, for the registry the app builds. */
val idPhotoCaptureMode: CaptureMode = IdPhotoCaptureMode()
