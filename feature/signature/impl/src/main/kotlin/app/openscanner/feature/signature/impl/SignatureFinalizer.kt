// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfWriteException
import app.openscanner.engine.signature.InkShapes
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import java.io.IOException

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
        // A drawn signature carries its strokes as shapes, which are written as vector paths; the others are placed as pictures (A12a-011).
        val shapes = HashMap<String, InkShapes>()
        for (assetId in rows.mapNotNull { it.assetId }.distinct()) {
            val png = placements.picture(assetId) ?: return FinalizeOutcome.Failed("The picture of $assetId is missing")
            pictures[assetId] = png
            SignatureVector.read(png)?.let { shapes[assetId] = it }
        }
        val recolour = RecolourMemo(recolourer)
        val overlays = try {
            SignatureOverlayModel.overlaysFor(rows, pictures, shapes) { png, rgb -> recolour.recolour(png, rgb) }
        } catch (missing: IllegalStateException) {
            return FinalizeOutcome.Failed(missing.message ?: "A picture is missing")
        } catch (invalid: IllegalArgumentException) {
            // A row the overlay refuses (a stamp that is not plain ASCII, a rectangle with no area) fails before anything is touched.
            return FinalizeOutcome.Failed(invalid.message ?: "A placement cannot be written")
        }
        if (!files.snapshot(documentId, SNAPSHOT_REASON)) return FinalizeOutcome.SnapshotFailed
        try {
            writer.apply(file, overlays)
        } catch (refused: PdfWriteException) {
            return FinalizeOutcome.Failed(refused.message ?: "The document could not be written")
        } catch (io: IOException) {
            // The copy or the final rename failed on the disk. The writer replaces the file only as its last step, so it is unchanged.
            return FinalizeOutcome.Failed(io.message ?: "The document could not be written")
        }
        placements.clear(documentId)
        // The cover and the size follow the new pages. A cover that cannot be drawn keeps the old one; it does not undo the write.
        val cover = try {
            covers.firstPage(file)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            null
        }
        // The signatures are in the file and the placements are gone. Reporting a failure now would have the person write nothing
        // again, so a cover or a library refresh that fails is left at that.
        try {
            files.written(documentId, cover)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The library keeps the old cover until the document is next changed.
        }
        return FinalizeOutcome.Written(overlays.size)
    }

    companion object {
        /** The reason a version is recorded under, as the version history shows it. */
        const val SNAPSHOT_REASON: String = "signature-finalize"
    }
}

/**
 * Recolours each stored picture once per ink. A signature placed several times in one colour is the same picture each time, so the
 * PNG is decoded and encoded once for it rather than once per placement. The picture is matched by identity, which is what the
 * overlay model passes on, so two different pictures that happen to hold the same bytes are still each recoloured.
 */
private class RecolourMemo(private val recolourer: PictureRecolourer) {
    private val made = ArrayList<Triple<ByteArray, Int, ByteArray?>>()

    fun recolour(png: ByteArray, rgb: Int): ByteArray? {
        made.firstOrNull { (source, ink, _) -> source === png && ink == rgb }?.let { return it.third }
        return recolourer.recolour(png, rgb).also { made += Triple(png, rgb, it) }
    }
}
