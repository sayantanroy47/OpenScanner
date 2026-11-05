// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The kind of a library entry (FR-SIG-002). */
enum class SignatureKind {
    /** A full signature: the person's name as they sign it. */
    SIGNATURE,

    /** Initials: the short mark that goes on each page (FR-FRM-005 applies them to every page later). */
    INITIALS,

    /** A stamp: a word or phrase in a frame, such as RECEIVED or APPROVED. */
    STAMP,
    ;

    companion object {
        /** The kind a name stands for, or [SIGNATURE] when the name is one this build does not know. */
        fun fromName(name: String): SignatureKind = entries.firstOrNull { it.name == name } ?: SIGNATURE
    }
}

/** A horizontal rule on a page, in points from the page's top-left corner: from [leftPt] to [rightPt], its bottom at [yPt]. */
data class PageLine(val leftPt: Float, val rightPt: Float, val yPt: Float)

/**
 * One signature placed on one page (M3 3.4, FR-SIG-003 and FR-SIG-004).
 *
 * The position is the centre of the unrotated rectangle, in points from the top-left corner of the page's visible box, and the
 * rotation turns the rectangle about that centre, clockwise as the screen shows it. A placement is pending until the document is
 * finalised: it stays a value the person can move, and only [PlacementGeometry] changes it.
 */
data class SignaturePlacement(
    val id: String,
    val pageIndex: Int,
    val centreXPt: Float,
    val centreYPt: Float,
    val widthPt: Float,
    val heightPt: Float,
    val rotationDegrees: Float,
    /** The library entry this places, or null for a stamp (a line of text, such as a date). */
    val assetId: String?,
    /** The ink colour (0xRRGGBB) the picture is drawn in, or null to keep the colour the picture was made in (FR-SIG-003). */
    val colourRgb: Int? = null,
    /** The text of a stamp, or null for a picture placement. */
    val stampText: String? = null,
) {
    init {
        require(pageIndex >= 0) { "A placement is on a page" }
        require(widthPt > 0f && heightPt > 0f) { "A placement has a size" }
        require(rotationDegrees.isFinite()) { "A rotation is a finite number of degrees" }
        require(id.isNotEmpty()) { "A placement has an id" }
        require((assetId == null) != (stampText == null)) { "A placement is either a picture from the library or a stamp" }
        require(assetId == null || assetId.isNotEmpty()) { "A picture placement names its library entry" }
        require(stampText == null || stampText.isNotEmpty()) { "A stamp has text" }
        require(colourRgb == null || colourRgb in 0..SignatureBitmap.RGB_MASK) { "A colour is 0xRRGGBB" }
    }

    /** True for a stamp (a line of text), false for a picture. */
    val isStamp: Boolean get() = stampText != null

    /** The unrotated rectangle's left edge. */
    val leftPt: Float get() = centreXPt - widthPt / 2f

    /** The unrotated rectangle's top edge. */
    val topPt: Float get() = centreYPt - heightPt / 2f

    /** The unrotated rectangle's bottom edge. */
    val bottomPt: Float get() = centreYPt + heightPt / 2f

    /** The unrotated rectangle's right edge. */
    val rightPt: Float get() = centreXPt + widthPt / 2f
}

/** Where a placement landed after a snap, and the rule it sat on, if any, so the screen can show the guide. */
data class SnapResult(val placement: SignaturePlacement, val line: PageLine?)

/**
 * The geometry of placing signatures on a page (M3 3.4, FR-SIG-003: drag, resize, rotate, snap to a signature line).
 *
 * Every function returns a new placement and keeps it on the page: a move cannot take the centre off the page, a resize keeps
 * the picture's proportions and never shrinks below [MIN_SIZE_PT] or grows past the page, and a rotation is normalised to the
 * range (-180, 180]. Nothing here draws; the screen does the arithmetic it needs through these functions.
 */
object PlacementGeometry {
    /** The smallest a signature may be on the page, in points: small enough to hold a handle, large enough to read. */
    const val MIN_SIZE_PT: Float = 12f

    /** How near a signature's bottom edge must be to a rule before it snaps onto it, in points. */
    const val SNAP_DISTANCE_PT: Float = 6f

    /** The width a new signature starts at, as a fraction of the page width, before it is capped by [MAX_START_WIDTH_PT]. */
    private const val START_WIDTH_FRACTION = 0.4f
    private const val MAX_START_WIDTH_PT = 200f

    /** A new placement, in the lower part of the page where a signature usually goes, keeping the picture's [aspect]. */
    fun newPlacement(
        id: String,
        pageIndex: Int,
        assetId: String,
        aspect: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        maxWidthPt: Float = MAX_START_WIDTH_PT,
    ): SignaturePlacement {
        require(aspect > 0f) { "The picture has a shape" }
        val width = min(pageWidthPt * START_WIDTH_FRACTION, maxWidthPt).coerceAtLeast(MIN_SIZE_PT)
        val height = (width / aspect).coerceAtLeast(MIN_SIZE_PT)
        val placement = SignaturePlacement(
            id = id,
            pageIndex = pageIndex,
            centreXPt = pageWidthPt / 2f,
            centreYPt = pageHeightPt * START_CENTRE_FRACTION,
            widthPt = width,
            heightPt = height,
            rotationDegrees = 0f,
            assetId = assetId,
        )
        return keepOnPage(placement, pageWidthPt, pageHeightPt)
    }

    /**
     * A new stamp (a line of [text], such as a date) in the lower part of the page, [widthPt] wide and [heightPt] high, in [colourRgb]
     * or the colour the text is set in when that is null. A stamp is not rotated when it is made.
     */
    fun newStampPlacement(
        id: String,
        pageIndex: Int,
        text: String,
        widthPt: Float,
        heightPt: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        colourRgb: Int?,
    ): SignaturePlacement {
        val width = widthPt.coerceAtLeast(MIN_SIZE_PT)
        val height = heightPt.coerceAtLeast(MIN_SIZE_PT)
        val placement = SignaturePlacement(
            id = id,
            pageIndex = pageIndex,
            centreXPt = pageWidthPt / 2f,
            centreYPt = pageHeightPt * START_CENTRE_FRACTION,
            widthPt = width,
            heightPt = height,
            rotationDegrees = 0f,
            assetId = null,
            colourRgb = colourRgb,
            stampText = text,
        )
        return keepOnPage(placement, pageWidthPt, pageHeightPt)
    }

    /** The placement moved by ([dxPt], [dyPt]), with its centre kept on the page. */
    fun moved(placement: SignaturePlacement, dxPt: Float, dyPt: Float, pageWidthPt: Float, pageHeightPt: Float): SignaturePlacement =
        keepOnPage(
            placement.copy(centreXPt = placement.centreXPt + dxPt, centreYPt = placement.centreYPt + dyPt),
            pageWidthPt,
            pageHeightPt,
        )

    /** The placement scaled by [factor] about its centre, keeping its proportions and its size limits. */
    fun scaled(placement: SignaturePlacement, factor: Float, pageWidthPt: Float, pageHeightPt: Float): SignaturePlacement {
        require(factor > 0f && factor.isFinite()) { "A scale factor is positive" }
        val aspect = placement.widthPt / placement.heightPt
        val landscape = placement.widthPt >= placement.heightPt
        // The longer side is kept between the minimum and the page's side that it lies along; the shorter side follows the aspect.
        val pageSide = max(MIN_SIZE_PT, if (landscape) pageWidthPt else pageHeightPt)
        val longest = (max(placement.widthPt, placement.heightPt) * factor).coerceIn(MIN_SIZE_PT, pageSide)
        val width = if (landscape) longest else longest * aspect
        val height = if (landscape) longest / aspect else longest
        return keepOnPage(placement.copy(widthPt = width, heightPt = height), pageWidthPt, pageHeightPt)
    }

    /** The placement turned to [degrees], normalised to (-180, 180]. */
    fun rotated(placement: SignaturePlacement, degrees: Float): SignaturePlacement {
        var normalised = degrees % FULL_TURN
        if (normalised <= -HALF_TURN) normalised += FULL_TURN
        if (normalised > HALF_TURN) normalised -= FULL_TURN
        return placement.copy(rotationDegrees = normalised)
    }

    /**
     * The four corners of the placement after its rotation, in points: top-left, top-right, bottom-right, bottom-left, as the
     * screen draws them.
     */
    fun corners(placement: SignaturePlacement): List<Pair<Float, Float>> {
        val radians = Math.toRadians(placement.rotationDegrees.toDouble())
        val c = cos(radians).toFloat()
        val s = sin(radians).toFloat()
        val hw = placement.widthPt / 2f
        val hh = placement.heightPt / 2f
        return listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh).map { (dx, dy) ->
            (placement.centreXPt + dx * c - dy * s) to (placement.centreYPt + dx * s + dy * c)
        }
    }

    /**
     * Snaps the bottom edge onto the nearest rule on the page within [SNAP_DISTANCE_PT], when the placement is upright and
     * overlaps the rule for most of its width. Otherwise the placement is returned unchanged with no line.
     */
    fun snapped(
        placement: SignaturePlacement,
        lines: List<PageLine>,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): SnapResult {
        if (abs(placement.rotationDegrees) > UPRIGHT_TOLERANCE_DEG) return SnapResult(placement, null)
        var best: PageLine? = null
        var bestDistance = SNAP_DISTANCE_PT
        for (line in lines) {
            val distance = abs(placement.bottomPt - line.yPt)
            if (distance > bestDistance) continue
            val shared = min(placement.rightPt, line.rightPt) - max(placement.leftPt, line.leftPt)
            if (shared < placement.widthPt * MIN_SHARED_FRACTION) continue
            best = line
            bestDistance = distance
        }
        val line = best ?: return SnapResult(placement, null)
        val snapped = placement.copy(centreYPt = line.yPt - placement.heightPt / 2f)
        return SnapResult(keepOnPage(snapped, pageWidthPt, pageHeightPt), line)
    }

    /**
     * The rectangle to draw on the page, unrotated, as (left, top, width, height) in points. The rotation is applied about its
     * centre by the caller, which is how the PDF writer takes it.
     */
    fun rectOf(placement: SignaturePlacement): FloatArray =
        floatArrayOf(placement.leftPt, placement.topPt, placement.widthPt, placement.heightPt)

    /** The centre pulled inside the page, and the placement shrunk to fit the page if it is larger than the page. */
    private fun keepOnPage(placement: SignaturePlacement, pageWidthPt: Float, pageHeightPt: Float): SignaturePlacement {
        require(pageWidthPt > 0f && pageHeightPt > 0f) { "A page has a size" }
        var result = placement
        if (result.widthPt > pageWidthPt || result.heightPt > pageHeightPt) {
            val fit = min(pageWidthPt / result.widthPt, pageHeightPt / result.heightPt)
            val width = result.widthPt * fit
            val height = result.heightPt * fit
            result = result.copy(widthPt = width, heightPt = height)
        }
        return result.copy(
            centreXPt = centreWithin(result.centreXPt, result.widthPt, pageWidthPt),
            centreYPt = centreWithin(result.centreYPt, result.heightPt, pageHeightPt),
        )
    }

    /**
     * [centre] pulled so that a span of [size] stays inside [page]. After the shrink a span can be a float step larger than the
     * page, which would make the range empty; the page's middle is used then, rather than letting `coerceIn` throw.
     */
    private fun centreWithin(centre: Float, size: Float, page: Float): Float {
        val low = size / 2f
        val high = page - low
        return if (high < low) page / 2f else centre.coerceIn(low, high)
    }

    private const val START_CENTRE_FRACTION = 0.72f
    private const val FULL_TURN = 360f
    private const val HALF_TURN = 180f
    private const val UPRIGHT_TOLERANCE_DEG = 0.5f
    private const val MIN_SHARED_FRACTION = 0.3f
}
