// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfWriteException
import dev.zacsweers.metro.Inject

/** How Finalize ended. */
sealed interface FinalizeOutcome {
    /** The pictures are in the file and the pending placements are gone. [count] is how many were written. */
    data class Written(val count: Int) : FinalizeOutcome

    /** There was nothing pending for the document, so nothing was written. */
    data object NothingPlaced : FinalizeOutcome

    /** The document has no PDF file to write into. */
    data object DocumentMissing : FinalizeOutcome

    /** A version could not be kept first, so the file was left alone (FR-SIG-004: a snapshot comes before the change). */
    data object SnapshotFailed : FinalizeOutcome

    /** The file could not be written, or a picture was missing. The document is unchanged. */
    data class Failed(val reason: String) : FinalizeOutcome
}

/**
 * Finalises a document's pending signatures (M3 3.4, FR-SIG-004): keeps a version, writes each placed picture into the PDF, and
 * only then clears the placements.
 *
 * The order is the safety of the step. A version is kept before the file changes. The writer replaces the file only when every
 * picture went in, and the placements are cleared only after that replacement, so a failure at any step leaves both the file and
 * the pending placements as they were, and the person can try again.
 */
@Inject
class SignatureFinalizer(
    private val placements: SignaturePlacementStore,
    private val files: DocumentFiles,
    private val writer: PdfOverlayWriter,
    private val recolourer: PictureRecolourer,
    private val covers: PdfCoverRenderer,
) {
    suspend fun finalize(documentId: DocumentId): FinalizeOutcome {
        val rows = placements.placements(documentId)
        if (rows.isEmpty()) return FinalizeOutcome.NothingPlaced
        val file = files.pdfFile(documentId) ?: return FinalizeOutcome.DocumentMissing
        val pictures = HashMap<String, ByteArray>()
        for (assetId in rows.mapNotNull { it.assetId }.distinct()) {
            val png = placements.picture(assetId) ?: return FinalizeOutcome.Failed("The picture of $assetId is missing")
            pictures[assetId] = png
        }
        val overlays = try {
            SignatureOverlayModel.overlaysFor(rows, pictures) { png, rgb -> recolourer.recolour(png, rgb) }
        } catch (missing: IllegalStateException) {
            return FinalizeOutcome.Failed(missing.message ?: "A picture is missing")
        }
        if (!files.snapshot(documentId, SNAPSHOT_REASON)) return FinalizeOutcome.SnapshotFailed
        return try {
            writer.apply(file, overlays)
            placements.clear(documentId)
            // The cover and the size follow the new pages. A cover that cannot be drawn keeps the old one; it does not undo the write.
            val cover = runCatching { covers.firstPage(file) }.getOrNull()
            files.written(documentId, cover)
            FinalizeOutcome.Written(overlays.size)
        } catch (refused: PdfWriteException) {
            FinalizeOutcome.Failed(refused.message ?: "The document could not be written")
        }
    }

    companion object {
        /** The reason a version is recorded under, as the version history shows it. */
        const val SNAPSHOT_REASON: String = "signature-finalize"
    }
}
