// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.evidence

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode

/**
 * The Evidence mode (M1 1.23-02, FR-SEC-005): pages that can later prove they were taken here, then, and unchanged.
 *
 * What the mode does differently from the plain document mode is **record**, not process. Each page is kept as the camera made
 * it (no filter, so what is looked at is what was captured); the first capture asks the host to note where the phone is, when
 * the person allowed that, and whether the pages carry a visible stamp of the time and place; and when the scan is finished the
 * app seals the document - hashes every original, signs the manifest with the key in the phone's secure hardware, and keeps
 * the record beside the document (`docs/evidence-format.md`).
 *
 * The stamp is optional and visible: when it is wanted the mode gives each page a `stamp` operation with the text the host
 * made. The stamp is drawn into the **render**; the signed original has none.
 */
class EvidenceCaptureMode : ConfigOnlyCaptureMode(
    info = CaptureModeInfo(
        id = MODE_ID,
        titleKey = "os_capture_evidence_capture_mode_evidence",
        defaultFilterId = FilterIds.ORIGINAL,
        defaultDocType = DocumentType.EVIDENCE,
        sourceMode = SourceMode.EVIDENCE,
    ),
) {
    override fun promptKey(pagesCaptured: Int): String = "evidence_hold"

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        val page = context.lastPageId()
        context.setFilter(page, FilterIds.ORIGINAL)
        context.setDocumentType(DocumentType.EVIDENCE, confidence = null)
        val stamp = context.noteEvidence()
        if (stamp != null) {
            val op = RecipeOp(RecipeOpIds.STAMP, version = 1, parameters = mapOf("text" to stamp))
            context.setRecipeOps(page, listOf(op))
        }
        return true
    }

    companion object {
        const val MODE_ID = "evidence"
    }
}

/** The mode as a value, for the registry the app builds. */
val evidenceCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = EvidenceCaptureMode()
