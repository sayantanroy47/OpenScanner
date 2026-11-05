// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfPathOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.signature.InkShapes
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

    /** What was made could not be kept in the library (the store refused it). Nothing was kept. */
    MAKE_FAILED,

    /** The phone has no camera app to take the photo with. */
    NO_CAMERA,
    NOTHING_PLACED,
    FINALIZED,
    FINALIZE_FAILED,

    /** Placements on pages the document no longer has were taken off (A12c-032). */
    PLACEMENTS_PRUNED,

    /** A change to the placements, the library or a setting could not be saved. Nothing was changed. */
    CHANGE_FAILED,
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
     * placement uses. A drawn signature whose strokes are in [shapes] is written as its vector paths instead of its picture (A12a-011),
     * in the placement's colour, or in the ink it was drawn in when the placement keeps its colour. Throws [IllegalStateException] when a
     * placement's picture is missing, so nothing is written half-done.
     */
    fun overlaysFor(
        placements: List<SignaturePlacementRecord>,
        pictures: Map<String, ByteArray>,
        shapes: Map<String, InkShapes> = emptyMap(),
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
                val drawn = shapes[assetId]
                if (drawn != null) {
                    PdfPathOverlay(
                        pageIndex = record.pageIndex,
                        polygons = drawn.polygons,
                        rect = rect,
                        rotationDegrees = record.rotationDegrees,
                        rgb = record.colourRgb ?: drawn.colour,
                    )
                } else {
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
        }

    /** A distance on the screen, in pixels, as points on the page at [pixelsPerPoint]. */
    fun pointsOf(pixels: Float, pixelsPerPoint: Float): Float = if (pixelsPerPoint > 0f) pixels / pixelsPerPoint else 0f

    /**
     * The scale a corner drag asks for. The corner is the bottom-right of the unrotated picture and the picture is resized about its
     * centre, so the corner sits half the diagonal from the centre. For the corner to stay under the finger, a drag along the diagonal
     * of [dxPt], [dyPt] grows that half-diagonal by the same amount: a drag of the corner by half the diagonal doubles the picture.
     */
    fun scaleFactorOf(dxPt: Float, dyPt: Float, widthPt: Float, heightPt: Float): Float {
        val diagonalSquared = widthPt * widthPt + heightPt * heightPt
        if (diagonalSquared <= 0f) return 1f
        val along = (dxPt * widthPt + dyPt * heightPt) / diagonalSquared
        return (1f + 2f * along).coerceAtLeast(MIN_FACTOR)
    }

    /**
     * The turn a rotation knob drag asks for, in degrees: the angle the finger swept about the picture's centre, from ([fromDx],
     * [fromDy]) to ([toDx], [toDy]), both measured from the centre on the screen. Positive is clockwise, and the result is in
     * (-180, 180], so a drag across the top of the circle never reads as a near-full turn the other way. A finger on the centre
     * itself gives no direction, so it turns nothing.
     */
    fun sweptAngle(fromDx: Float, fromDy: Float, toDx: Float, toDy: Float): Float {
        if ((fromDx == 0f && fromDy == 0f) || (toDx == 0f && toDy == 0f)) return 0f
        var turn = angleOf(toDx, toDy) - angleOf(fromDx, fromDy)
        if (turn > HALF_TURN) turn -= FULL_TURN
        if (turn <= -HALF_TURN) turn += FULL_TURN
        return turn
    }

    /** The angle, in degrees, of a point from a centre: 0 is straight up, positive is clockwise on the screen. */
    fun angleOf(dx: Float, dy: Float): Float = (atan2(dx, -dy) * 180.0 / PI).toFloat()

    private const val MIN_FACTOR = 0.05f
    private const val HALF_TURN = 180f
    private const val FULL_TURN = 360f
}
