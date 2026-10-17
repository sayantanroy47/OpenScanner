// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.signature.SignatureColours
import app.openscanner.engine.signature.SignaturePlacement
import kotlin.math.PI
import kotlin.math.atan2

/** Which sheet the signature layer shows over the viewer. */
enum class SignatureSheet {
    NONE,

    /** The library: the signatures to place, and the way to make a new one. */
    LIBRARY,

    /** The maker: draw, type, photograph or import a signature, and save it to the library. */
    CREATE,
}

/** A short message the layer shows once, after an action that the person should hear about. */
enum class SignatureNotice {
    SAVED,
    NO_INK,
    UNREADABLE,
    NOTHING_PLACED,
    FINALIZED,
    FINALIZE_FAILED,
}

/**
 * The arithmetic of the signature layer, apart from the screen and the storage (M3 3.4).
 *
 * A placement is kept in points; the screen gives pixels, and these functions turn the one into the other. The PDF overlay is
 * built from the stored placements here as well, so the rectangle and the rotation Finalize writes are the ones the screen showed.
 */
object SignatureOverlayModel {
    /** The placement as the database row that holds it. */
    fun recordOf(placement: SignaturePlacement, documentId: DocumentId): SignaturePlacementRecord = SignaturePlacementRecord(
        id = placement.id,
        documentId = documentId.value,
        pageIndex = placement.pageIndex,
        centreX = placement.centreXPt,
        centreY = placement.centreYPt,
        widthPt = placement.widthPt,
        heightPt = placement.heightPt,
        rotationDegrees = placement.rotationDegrees,
        assetId = placement.assetId,
        colourRgb = placement.colourRgb,
        stampText = placement.stampText,
    )

    /** The placement a database row holds. */
    fun placementOf(record: SignaturePlacementRecord): SignaturePlacement = SignaturePlacement(
        id = record.id,
        pageIndex = record.pageIndex,
        centreXPt = record.centreX,
        centreYPt = record.centreY,
        widthPt = record.widthPt,
        heightPt = record.heightPt,
        rotationDegrees = record.rotationDegrees,
        assetId = record.assetId,
        colourRgb = record.colourRgb,
        stampText = record.stampText,
    )

    /**
     * What Finalize writes: one picture per placement, at its rectangle on its page. [pictures] holds the PNG of each asset a
     * placement uses. Throws [IllegalStateException] when a placement's picture is missing, so nothing is written half-done.
     */
    fun overlaysFor(
        placements: List<SignaturePlacementRecord>,
        pictures: Map<String, ByteArray>,
        recolour: (ByteArray, Int) -> ByteArray? = { png, _ -> png },
    ): List<PdfOverlay> =
        placements.map { record ->
            val left = record.centreX - record.widthPt / 2f
            val top = record.centreY - record.heightPt / 2f
            val rect = PdfRect(left = left, top = top, right = left + record.widthPt, bottom = top + record.heightPt)
            val stamp = record.stampText
            if (stamp != null) {
                PdfTextOverlay(
                    pageIndex = record.pageIndex,
                    text = stamp,
                    rect = rect,
                    rotationDegrees = record.rotationDegrees,
                    rgb = record.colourRgb ?: SignatureColours.BLACK,
                )
            } else {
                val assetId = record.assetId
                    ?: throw IllegalStateException("A placement is neither a picture nor a stamp")
                val stored = pictures[assetId] ?: throw IllegalStateException("The picture of signature $assetId is missing")
                val png = record.colourRgb?.let { rgb ->
                    recolour(stored, rgb) ?: throw IllegalStateException("The picture of signature $assetId cannot be recoloured")
                } ?: stored
                PdfImageOverlay(
                    pageIndex = record.pageIndex,
                    png = png,
                    rect = rect,
                    rotationDegrees = record.rotationDegrees,
                )
            }
        }

    /** A distance on the screen, in pixels, as points on the page at [pixelsPerPoint]. */
    fun pointsOf(pixels: Float, pixelsPerPoint: Float): Float = if (pixelsPerPoint > 0f) pixels / pixelsPerPoint else 0f

    /**
     * The scale a corner drag asks for. The corner is the bottom-right of the unrotated picture, so the drag's movement along the
     * diagonal from the centre is the change in size: a drag of the corner by its own diagonal doubles the picture.
     */
    fun scaleFactorOf(dxPt: Float, dyPt: Float, widthPt: Float, heightPt: Float): Float {
        val diagonalSquared = widthPt * widthPt + heightPt * heightPt
        if (diagonalSquared <= 0f) return 1f
        val along = (dxPt * widthPt + dyPt * heightPt) / diagonalSquared
        return (1f + along).coerceAtLeast(MIN_FACTOR)
    }

    /**
     * The turn a rotation handle drag asks for, in degrees. The handle sits [radiusPt] above the centre, so a sideways drag of
     * [dxPt] moves it along a circle of that radius; the turn is the arc over the radius.
     */
    fun turnOf(dxPt: Float, radiusPt: Float): Float {
        if (radiusPt <= 0f) return 0f
        return (dxPt / radiusPt) * (180f / PI.toFloat())
    }

    /** The angle, in degrees, of a point from a centre: 0 is straight up, positive is clockwise on the screen. */
    fun angleOf(dx: Float, dy: Float): Float = (atan2(dx, -dy) * 180.0 / PI).toFloat()

    private const val MIN_FACTOR = 0.05f
}
