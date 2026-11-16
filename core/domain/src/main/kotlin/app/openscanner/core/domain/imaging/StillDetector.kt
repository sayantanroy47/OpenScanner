// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import android.graphics.Bitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionHints
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.EdgeSnap
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.OutlineCheck
import app.openscanner.engine.imaging.OutlineRescue
import app.openscanner.engine.imaging.OutlineShape
import app.openscanner.engine.imaging.PageBorder
import app.openscanner.engine.imaging.QuadRefiner
import app.openscanner.engine.imaging.StillColour
import app.openscanner.engine.imaging.shrunkTo
import kotlinx.coroutines.withContext

/** What a screen needs from still-picture detection, so a test can supply the answer. */
fun interface StillPageDetector {
    suspend fun detect(path: String, hints: DetectionHints): Detection?

    /** [detect], and whether the outline is probably not the page ([OutlineCheck]); what an import needs to ask for a look. */
    suspend fun detectChecked(path: String): CheckedDetection? = detect(path, DetectionHints.NONE)?.let {
        CheckedDetection(it, doubtful = false)
    }

    /** True when the picture at [path] already is a page edge to edge (a scan, a screenshot): there is nothing to crop. */
    suspend fun fillsFrame(path: String): Boolean = false
}

/**
 * Whether a picture is a page that fills its frame (M1 1.12-06): its outer band is plain and light all the way round, as the
 * margin of a scan, a screenshot or a rendered page is. A photograph of a page has a desk, a hand or a shadow somewhere along its
 * edge. Such a picture is imported as it is; cropping it to a detected outline can only cut into it or skew it.
 */
object FlatPage {
    fun fillsFrame(luma: app.openscanner.engine.imaging.LumaImage): Boolean {
        val w = luma.width
        val h = luma.height
        if (w < MIN_SIDE || h < MIN_SIDE) return false
        val band = maxOf(2, (minOf(w, h) * BAND).toInt())
        var count = 0
        var sum = 0L
        var squares = 0L
        var dark = 0
        fun take(x: Int, y: Int) {
            val v = luma.luminance[y * w + x].toInt() and 0xFF
            count++
            sum += v
            squares += v.toLong() * v
            if (v < DARK) dark++
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < band || y < band || x >= w - band || y >= h - band) take(x, y)
            }
        }
        val mean = sum.toDouble() / count
        val variance = squares.toDouble() / count - mean * mean
        return mean >= LIGHT && variance <= MAX_VARIANCE && dark.toDouble() / count <= MAX_DARK_SHARE
    }

    private const val MIN_SIDE = 32
    private const val BAND = 0.03f
    private const val LIGHT = 200.0
    private const val DARK = 120
    private const val MAX_VARIANCE = 400.0
    private const val MAX_DARK_SHARE = 0.01
}

/** The picture at [path] with no mode hints: what the review screen asks. */
suspend fun StillPageDetector.detect(path: String): Detection? = detect(path, DetectionHints.NONE)

/**
 * The page in a still, found the way the viewfinder finds it and then put on its real edges (M1 1.5-06, FR-CAP-002).
 *
 * The detector sees the still at about the size of a preview frame ([DETECTION_EDGE]), which is what it was tuned on; its
 * rough corners are then moved onto the page's edges in the still at [DECODE_EDGE] by [QuadRefiner]. Without that second
 * step the straightened page kept the detector's error, a degree or more of tilt on most pages.
 */
object StillOutline {
    /** The size a still is decoded at to be looked at: enough detail to find an edge to a fraction of a degree. */
    const val DECODE_EDGE = 1280

    /** About the size of an analysis frame, which is what the detector was tuned and trained on. */
    const val DETECTION_EDGE = 640

    /** How much the outline's box is grown on every side before the page is looked for again inside it (S1). */
    const val REDETECT_GROW = 0.15f

    private const val MIN_CROP = 32

    /**
     * Pages that fill less of the picture than this get the fit's and EdgeSnap's polarity read at the line (S9). Held out, on pages under
     * a quarter of the frame: SmartDoc wrong outlines 13.0 % -> 9.7 % from the fit alone (8 better, 1 worse); on all pages the line of a
     * large page is less exact and Mendeley's tilt over 2 degrees went 28.9 % -> 29.5 %, so large pages keep the band's halves.
     */
    const val SMALL_PAGE = 0.25f

    /** The rescue's crops: their size as a share of the still, and where each starts (S3). */
    private const val VIEW_SHARE = 0.7f
    private val VIEW_ORIGINS = listOf(0f to 0f, 0.3f to 0f, 0f to 0.3f, 0.3f to 0.3f, 0.15f to 0.15f)

    /** A crop's answer this close to an offer already made is the same offer, as a share of the picture's width. */
    private const val VIEW_APART = 0.012f

    /**
     * The usable detection in [still] (upright luminance at about [DECODE_EDGE]), refined; null when there is no page, or when what
     * was found has no shape a page can have ([OutlineShape]).
     */
    suspend fun detect(registry: DetectorRegistry, still: LumaImage, hints: DetectionHints): Detection? {
        val small = still.shrunkTo(DETECTION_EDGE)
        val found = registry.detectStill(small, hints).takeIf { it.isUsable } ?: return null
        val quad = onPaperEdges(still, rescuedSteps(registry, still, found.quad, small))
        if (PageBorder.runsToBorder(still, quad)) return found.copy(quad = Quad.FULL)
        return found.copy(quad = quad).takeIf { OutlineShape.isPlausible(quad, still.width, still.height) }
    }

    /**
     * [quad] (fractions of [still], upright luminance at about [DECODE_EDGE]) put on the page's real corners and edges (S1):
     * 1. the detector looks again at the still cropped to the outline's box grown by [REDETECT_GROW], where the page fills
     *    its 192-pixel view and a neighbouring object no longer competes;
     * 2. each corner is moved by the corner model on the still at [DETECTION_EDGE], where it lands one to three pixels from
     *    the true corner on most pages;
     * 3. each side is fitted to the edge the still shows within a narrow band, which straightens what is left.
     * Without the corner model (none bundled, or it failed) the sides are looked for in the full band, as before.
     *
     * Measured end to end on held-out photographs (`audit/S1.md`), against the edge fit alone: SmartDoc pages tilted by more
     * than 2 degrees after straightening went from 19 % to 4 %, Mendeley's from 36 % to 30 %; by more than 4 degrees from
     * 14 % to 2 % and from 24 % to 21 %. The narrow band has since been tied to the outline's size ([QuadRefiner.OUTLINE_BAND]).
     *
     * Last, each side is read again in the page's straightened frame and put on the paper's own edge ([EdgeSnap], S7), so no strip
     * of what lies beyond the page is kept along it. An answer with no shape a page can have ([OutlineShape]) gives [quad] back.
     */
    suspend fun refine(registry: DetectorRegistry?, still: LumaImage, quad: Quad, small: LumaImage? = null): Quad {
        val snapped = onPaperEdges(still, refineSteps(registry, still, quad, small))
        return snapped.takeIf { OutlineShape.isPlausible(it, still.width, still.height) } ?: quad
    }

    /**
     * [refine], and whether the outline is probably not the page ([OutlineCheck], S1-D02): a wrong object, a second document,
     * a page half missed. A doubtful outline should open the crop check with its corners to fix rather than be taken as it is.
     *
     * The outline is judged as fitted, which is what the check was measured on, and then put on the paper's edges ([EdgeSnap]). When
     * [quad] is the first look's answer, how far that look's candidates disagreed ([DetectorRegistry.stillSpread]) is part of the
     * judgement (S8): held out, it lifts the share of wrong outlines flagged from 27 % to 75 % on Mendeley and 39 % to 74 % on SmartDoc. An
     * outline with no shape a page can have ([OutlineShape]: a sliver, a crossed or a tiny one) is never offered: the answer is the
     * whole picture, marked doubtful, so the crop check opens on it and says that no page edge was found (S7, D5's shadow_hand_b).
     * When the page runs to the picture's border on every side ([PageBorder]: a scan, a page photographed close) the outline lies on
     * print, and the answer is the whole picture, not doubtful (S10): cutting print or turning a level page is the worse outcome.
     */
    suspend fun refineChecked(
        registry: DetectorRegistry?,
        still: LumaImage,
        quad: Quad,
        small: LumaImage? = null,
    ): CheckedOutline {
        // The first look's own disagreement, read before the look again inside the still replaces what the detector remembers.
        val spread = registry?.stillSpread(quad)
        val steps = rescuedSteps(registry, still, quad, small)
        val (found, placed, fitted) = steps
        val doubtful = OutlineCheck.isDoubtful(still, found, placed, fitted, spread)
        val snapped = onPaperEdges(still, steps)
        // The page runs to the border on every side: the outline is on print, and the picture itself is the page (S10).
        if (PageBorder.runsToBorder(still, snapped)) return CheckedOutline(Quad.FULL, doubtful = false)
        if (!OutlineShape.isPlausible(snapped, still.width, still.height)) return CheckedOutline(Quad.FULL, doubtful = true)
        return CheckedOutline(snapped, doubtful)
    }

    /** [refineSteps], with a better outline in their place when the picture shows one ([rescued]). */
    private suspend fun rescuedSteps(
        registry: DetectorRegistry?,
        still: LumaImage,
        quad: Quad,
        small: LumaImage?,
    ): Triple<Quad, Quad?, Quad> {
        val steps = refineSteps(registry, still, quad, small)
        return registry?.let { rescued(it, still, small, steps) } ?: steps
    }

    /**
     * A better outline than [steps] gave, in the same three steps, when a side of the fitted one shows no page edge and the picture
     * prefers another ([OutlineRescue], S3); null otherwise, and always with no colour picture or no corner model. Only outlines
     * the app found itself come here: the several outlines of a many-documents capture go through [refine], where another page's
     * outline must not be swapped in. It costs one side check on a still whose outline shows all four sides.
     */
    private suspend fun rescued(
        registry: DetectorRegistry,
        still: LumaImage,
        small: LumaImage?,
        steps: Triple<Quad, Quad?, Quad>,
    ): Triple<Quad, Quad?, Quad>? {
        val colour = still.colour ?: return null
        if (steps.second == null) return null
        val view = small ?: still.shrunkTo(DETECTION_EDGE)
        val look = OutlineRescue.Look(view)
        val outline = OutlineRescue.pixels(steps.third, view.width, view.height)
        if (!OutlineRescue.isDoubted(look, outline)) return null
        val offers = OutlineRescue.offers(look, outline).toMutableList()
        for (seen in modelViews(registry, still)) {
            val found = OutlineRescue.pixels(seen, view.width, view.height)
            if (offers.all { apart(it, found) >= VIEW_APART * view.width }) offers += found
        }
        val evidence = OutlineRescue.Evidence(colour)
        val here = evidence.of(OutlineRescue.pixels(steps.third, evidence.width, evidence.height)) ?: return null
        var best: Triple<Quad, Quad?, Quad>? = null
        var bestGain = OutlineRescue.SWITCH_MARGIN
        for (offer in OutlineRescue.bestOffers(look, offers)) {
            val start = OutlineRescue.quad(offer, view.width, view.height)
            val placed = registry.refineCorners(view, start)?.takeIf { it.isConvexOutline() } ?: start
            val fitted = fitPlaced(still, placed)
            if (!fitted.isConvexOutline() || sameOutline(fitted, steps.third)) continue
            val there = evidence.of(OutlineRescue.pixels(fitted, evidence.width, evidence.height)) ?: continue
            val gain = OutlineRescue.gain(there, here)
            if (gain > bestGain) {
                bestGain = gain
                best = Triple(start, placed, fitted)
            }
        }
        return best
    }

    /**
     * [placed] (the corner model's outline) fitted to the still's edges in the narrow band. On a page that fills under [SMALL_PAGE] of
     * the frame the fit reads which way the paper steps from the few pixels either side of the placed line ([QuadRefiner.refine]'s
     * nearPolarity, S9): read from the band's halves, a narrow margin with print up to it looked darker than a light table, and the
     * side was fitted to the print block's edge, 2-5 % inside the paper.
     */
    private fun fitPlaced(still: LumaImage, placed: Quad): Quad = QuadRefiner.refine(
        still,
        placed,
        QuadRefiner.narrowBandFor(placed, still.width, still.height),
        nearPolarity = isSmallPage(placed),
    )

    /** The fitted outline of [steps] put on the paper's edges ([EdgeSnap]), reading the paper's step at the line as the fit did. */
    private fun onPaperEdges(still: LumaImage, steps: Triple<Quad, Quad?, Quad>): Quad =
        EdgeSnap.snap(still, steps.third, nearPolarity = steps.second != null && isSmallPage(steps.third))

    /** True when [quad] covers under [SMALL_PAGE] of the picture. */
    internal fun isSmallPage(quad: Quad): Boolean {
        val p = quad.points
        var sum = 0f
        for (i in 0 until 4) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            sum += a.x * b.y - b.x * a.y
        }
        return kotlin.math.abs(sum) / 2f < SMALL_PAGE
    }

    /** The detector's answers on five crops of [still], each [VIEW_SHARE] of its size, in fractions of [still]. */
    private suspend fun modelViews(registry: DetectorRegistry, still: LumaImage): List<Quad> {
        val w = still.width
        val h = still.height
        val cw = (w * VIEW_SHARE).toInt()
        val ch = (h * VIEW_SHARE).toInt()
        if (cw <= MIN_CROP || ch <= MIN_CROP) return emptyList()
        return VIEW_ORIGINS.mapNotNull { (fx, fy) ->
            val x0 = (fx * w).toInt()
            val y0 = (fy * h).toInt()
            val crop = ByteArray(cw * ch)
            for (y in 0 until ch) System.arraycopy(still.luminance, (y0 + y) * w + x0, crop, y * cw, cw)
            val seen = registry.detectUntracked(LumaImage(cw, ch, crop).shrunkTo(DETECTION_EDGE)).takeIf { it.isUsable }
                ?: return@mapNotNull null
            val p = seen.quad.points.map { Point((it.x * cw + x0) / w, (it.y * ch + y0) / h) }
            Quad(p[0], p[1], p[2], p[3]).takeIf { it.isConvexOutline() }
        }
    }

    private fun apart(a: FloatArray, b: FloatArray): Float =
        (0 until 4).maxOf { kotlin.math.hypot(a[it * 2] - b[it * 2], a[it * 2 + 1] - b[it * 2 + 1]) }

    private fun sameOutline(a: Quad, b: Quad): Boolean = a.points.zip(b.points).all { (p, q) ->
        kotlin.math.hypot(p.x - q.x, p.y - q.y) < OutlineRescue.SAME_OUTLINE
    }

    /** The outline found again in its box, the corner model's outline (null when it did not run), and the fitted one. */
    private suspend fun refineSteps(
        registry: DetectorRegistry?,
        still: LumaImage,
        quad: Quad,
        small: LumaImage?,
    ): Triple<Quad, Quad?, Quad> {
        val found = registry?.let { redetect(it, still, quad) } ?: quad
        val placed = registry?.refineCorners(small ?: still.shrunkTo(DETECTION_EDGE), found)?.takeIf { it.isConvexOutline() }
        val fitted = if (placed != null) {
            fitPlaced(still, placed)
        } else {
            QuadRefiner.refine(still, found)
        }
        return Triple(found, placed, fitted)
    }

    /**
     * The page found again in [still] cropped to [quad]'s box grown by [REDETECT_GROW] of its size on each side, back in
     * fractions of [still]; null when the box is too small or nothing usable is found there. Measured with the corner model
     * and the narrow fit after it (held out): Mendeley pages tilted over 2 degrees 34.0 % -> 30.4 %, SmartDoc 7.9 % -> 3.7 %.
     *
     * The look again is judged by the page mask as the first one is ([DetectorRegistry.detectStill], S8): with page_corners_v3 alone
     * it replaced the mask's better first outline. With page_mask_v2 judging both (held out, against the first look only): Mendeley
     * tilted over 2 degrees 31.8 % -> 28.9 %, over 4 degrees 21.0 % -> 17.7 %; SmartDoc outlines wrong 14.4 % -> 13.0 %.
     */
    private suspend fun redetect(registry: DetectorRegistry, still: LumaImage, quad: Quad): Quad? {
        val w = still.width
        val h = still.height
        val xs = quad.points.map { it.x * w }
        val ys = quad.points.map { it.y * h }
        val boxW = xs.max() - xs.min()
        val boxH = ys.max() - ys.min()
        val x0 = maxOf(0f, xs.min() - REDETECT_GROW * boxW).toInt()
        val y0 = maxOf(0f, ys.min() - REDETECT_GROW * boxH).toInt()
        val x1 = minOf(w.toFloat(), xs.max() + REDETECT_GROW * boxW).toInt()
        val y1 = minOf(h.toFloat(), ys.max() + REDETECT_GROW * boxH).toInt()
        if (x1 - x0 <= MIN_CROP || y1 - y0 <= MIN_CROP) return null
        val cw = x1 - x0
        val ch = y1 - y0
        val crop = ByteArray(cw * ch)
        for (y in 0 until ch) System.arraycopy(still.luminance, (y0 + y) * w + x0, crop, y * cw, cw)
        val again = registry.detectStill(LumaImage(cw, ch, crop).shrunkTo(DETECTION_EDGE)).takeIf { it.isUsable }
            ?: return null
        val p = again.quad.points.map { Point((it.x * cw + x0) / w, (it.y * ch + y0) / h) }
        return Quad(p[0], p[1], p[2], p[3]).takeIf { it.isConvexOutline() }
    }

    /** True when every turn of the outline goes the same way: four corners that still make a page. */
    private fun Quad.isConvexOutline(): Boolean {
        val p = points
        var sign = 0
        for (i in 0 until 4) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (kotlin.math.abs(cross) < 1e-9f) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0)
                sign = s
            else if (s != sign)
                return false
        }
        return true
    }
}

/** An outline put on the page's edges, and whether it is probably not the page at all ([OutlineCheck]). */
data class CheckedOutline(val quad: Quad, val doubtful: Boolean)

/** The page found in a still, and whether its outline is probably not the page at all ([OutlineCheck]). */
data class CheckedDetection(val detection: Detection, val doubtful: Boolean)

/**
 * Finds the page in a still picture, the way the viewfinder finds it in a frame (M1 1.5-06).
 *
 * The review screen's Auto button and its corner snapping need to know where the page is in the *original*, and the
 * camera's detector is the same detector, followed by the edge refinement every still gets ([StillOutline]). Running the
 * same code means Auto agrees with what the camera kept, rather than being a second opinion from a different algorithm.
 */
class StillDetector(
    private val registry: DetectorRegistry?,
    private val dispatchers: AppDispatchers,
) : StillPageDetector {
    /** The usable detection in the picture at [path], or null when there is no detector or no page. */
    override suspend fun detect(path: String, hints: DetectionHints): Detection? =
        withContext(dispatchers.default) {
            val detector = registry ?: return@withContext null
            val luma = still(path) ?: return@withContext null
            StillOutline.detect(detector, luma, hints)
        }

    override suspend fun detectChecked(path: String): CheckedDetection? = withContext(dispatchers.default) {
        val detector = registry ?: return@withContext null
        val luma = still(path) ?: return@withContext null
        val small = luma.shrunkTo(StillOutline.DETECTION_EDGE)
        val found = detector.detectStill(small).takeIf { it.isUsable } ?: return@withContext null
        val checked = StillOutline.refineChecked(detector, luma, found.quad, small)
        CheckedDetection(found.copy(quad = checked.quad), checked.doubtful)
    }

    /** The picture at [path] as luminance with its colour, upright, at the size a still is looked at. */
    private fun still(path: String): LumaImage? {
        val bitmap = UprightBitmap.decodeFile(path, maxEdge = StillOutline.DECODE_EDGE) ?: return null
        return try {
            Luma.stillOf(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun fillsFrame(path: String): Boolean = withContext(dispatchers.default) {
        val detector = registry ?: return@withContext false
        val bitmap = UprightBitmap.decodeFile(path, maxEdge = StillOutline.DETECTION_EDGE) ?: return@withContext false
        try {
            val luma = Luma.fromBitmap(bitmap)
            if (!FlatPage.fillsFrame(luma)) return@withContext false
            // A plain margin is not enough: a photograph of a page on a white table has one too. The page itself must reach almost
            // to the edges of the frame, or the picture is a page on a table and is cropped to it.
            // Untracked: an imported picture must neither get the viewfinder's tracked outline nor move the tracker (S1-007).
            val found = detector.detectUntracked(luma, DetectionHints.NONE)
            found.isUsable && quadArea(found.quad) >= FILLS_FRAME_SHARE
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        /** The share of the frame the detected page must cover for the picture to be the page itself. */
        const val FILLS_FRAME_SHARE = 0.85f
    }
}

/** Bitmap to luminance, shared by everything that has a picture and needs a [LumaImage]. */
object Luma {
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val BYTE = 0xFF
    private const val R = 77
    private const val G = 150
    private const val B = 29
    private const val SHIFT = 8

    /** Rec. 601 luma in integers: a multiply-add per channel and no floating point per pixel. */
    fun fromBitmap(bitmap: Bitmap): LumaImage = LumaImage(bitmap.width, bitmap.height, lumaOf(pixelsOf(bitmap)))

    /**
     * [bitmap] as [fromBitmap] gives it, with its colour kept at about 640 pixels for judging outlines ([StillColour], S3). What a
     * still should be decoded with: a still with no colour is never rescued ([StillOutline]).
     */
    fun stillOf(bitmap: Bitmap): LumaImage {
        val pixels = pixelsOf(bitmap)
        val colour = StillColour.of(pixels, bitmap.width, bitmap.height)
        return LumaImage(bitmap.width, bitmap.height, lumaOf(pixels), colour = colour)
    }

    private fun pixelsOf(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun lumaOf(pixels: IntArray): ByteArray = ByteArray(pixels.size) { index ->
        val c = pixels[index]
        (((c shr RED_SHIFT and BYTE) * R + (c shr GREEN_SHIFT and BYTE) * G + (c and BYTE) * B) shr SHIFT).toByte()
    }
}
