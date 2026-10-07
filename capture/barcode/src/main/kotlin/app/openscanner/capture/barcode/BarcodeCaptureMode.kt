// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.barcode

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Barcode mode (FR-CAP-019).
 *
 * The one mode whose subject is not a page. It turns auto-capture off, and that is the point: a barcode
 * is read the instant it is complete, and the guidance engine's four consecutive steady frames would
 * mean the shutter fires a second after the code was already decodable - a second the user spends
 * holding a phone at a shelf.
 *
 * **What this mode does today, and what it does not.** It configures the capture: the right filter for a
 * high-contrast label, the right document type, and no auto-capture. It does *not* decode anything,
 * because decoding needs a symbology library whose native build this environment cannot produce (see
 * `docs/DEFERRALS.md` §1). The seam is [BarcodeDecoder]: when a decoder is supplied the mode uses it and
 * names the document after what it read, and with none supplied the mode still works as a well-configured
 * photograph of a label. That is a real feature and an honest gap, and the two are not the same thing.
 */
class BarcodeCaptureMode(
    /** The decoder, or null when this build has none. */
    private val decoder: BarcodeDecoder? = null,
) : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = MODE_ID,
            titleKey = "os_capture_barcode_capture_mode_barcode",
            defaultFilterId = FilterIds.BLACK_AND_WHITE,
            defaultDocType = DocumentType.BARCODE,
            sourceMode = SourceMode.BARCODE,
            // Read the moment it is complete; see the class comment.
            supportsAutoCapture = false,
        ),
    ) {
    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        val page = context.lastPageId()
        context.setFilter(page, FilterIds.BLACK_AND_WHITE)
        context.setDocumentType(DocumentType.BARCODE, confidence = null)

        val active = decoder ?: return true
        if (!active.isAvailable) return true
        val read = active.decode(context.originalPathOf(page)) ?: return true
        // The value becomes the document's title, which is what makes a scanned shelf of barcodes
        // findable later. It is stored as the title rather than as a tag because the title is what the
        // library, the search index and the export filename all already use.
        context.setTitle(read.text)
        context.setDocumentType(DocumentType.BARCODE, confidence = read.confidence)
        return true
    }

    companion object {
        const val MODE_ID = "barcode"
    }
}

/** What a symbology library returns. */
class BarcodeValue(val text: String, val symbology: String, val confidence: Float)

/**
 * The symbology seam (ARD 8).
 *
 * zxing-cpp is the plan's choice and its native build is the missing piece, so the interface exists and
 * no implementation ships. Everything the mode needs is one call with one return type, which is what
 * makes "add the library" a one-line change once there is a library to add.
 */
interface BarcodeDecoder {
    /** False when the native library is absent, which is the state of this build. */
    val isAvailable: Boolean

    /** Reads the first barcode in the image at [path], or null when there is none. */
    suspend fun decode(path: String): BarcodeValue?
}

/** The mode as a value, for the registry the app builds. */
val barcodeCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = BarcodeCaptureMode()
