// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.filter

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Automatic enhancement (FR-EDT-004's "auto", FR-EDT-005's sliders).
 *
 * Two jobs, and they are different in kind:
 *
 * - **deciding** what a page needs, from its histogram. This is the part that must be a pure function
 *   so it can be tested: given a frame's statistics, what adjustments should the page carry?
 * - **applying** adjustments, which is [app.openscanner.engine.imaging.ImageOps]'s job and already
 *   exists.
 *
 * The decision is made from statistics rather than from a model on purpose. A learned enhancer needs
 * weights this build does not ship, and - more to the point - a scanner's enhancement problem is
 * genuinely statistical: a page is a light sheet with dark marks on it, and "is this page dark, flat or
 * washed out" is answerable from its histogram without a neural network. `ml_enhance` remains a flag
 * for Phase 13 to add a learned pass on top; this is what the plan's classic path does.
 */
object AutoEnhance {
    /** Luminance statistics of a page, which is all the decision needs. */
    data class Stats(
        /** Mean luminance, 0-255. */
        val mean: Float,
        /** The luminance below which the darkest 5% of pixels fall. */
        val p05: Float,
        /** The luminance above which the brightest 5% fall. */
        val p95: Float,
        /** Fraction of pixels at or near black, which is where text lives. */
        val inkFraction: Float,
        /** Fraction of pixels at or near white, which is where paper lives. */
        val paperFraction: Float,
        /**
         * Fraction of pixels in the mid-tones.
         *
         * The term that separates a clean text page from a photograph or a noisy capture: text on
         * paper leaves the histogram empty between ink and paper, and anything else fills it in.
         * Thresholding a page with mid-tones destroys whatever produced them.
         */
        val midToneFraction: Float = 0f,
        /**
         * How many of the sampled pixels are at or near black, as a count. A share of a small picture is a handful of pixels, so a
         * share alone cannot tell a page with one line of print from a page with none.
         */
        val inkPixels: Int = 0,
        /**
         * True when there was a plane to measure.
         *
         * Every rule must return its neutral value when there was not: the sentinel has to invent
         * numbers, and whichever numbers it invents trip some rule. A paperFraction of 0 is exactly
         * what the whitening rule looks for, so without this flag an empty plane came out as "needs
         * whitening" - a rule firing on the absence of a measurement.
         */
        val measurable: Boolean = true,
        /**
         * The share of the page that is ink *against its own lighting*: darker than 0.6 of the paper around it. Unlike
         * [inkFraction] it does not depend on exposure, so a page shot in a dim room and the same page in daylight measure the
         * same. 0 when not measured.
         */
        val litInk: Float = 0f,
        /**
         * The share of the page between ink and paper against its own lighting (0.6 to 0.88 of the paper around it): pictures,
         * tints and grey fills. Printed text on plain paper has almost none. 1 when not measured, so no rule that needs a page
         * of plain print fires on a guess.
         */
        val litMid: Float = 1f,
    ) {
        /** The spread between the darkest and lightest fifths: how flat the page is. */
        val contrast: Float get() = (p95 - p05).coerceAtLeast(0f)
    }

    /**
     * The adjustments a page's statistics call for.
     *
     * The rules, and why each exists:
     *
     * - **a dark page gets brightness.** A capture in a dim room is under-exposed, and no filter
     *   recovers it as cleanly as lifting the whole page.
     * - **a flat page gets contrast.** A page whose darkest fifth and lightest fifth are close together
     *   has grey text on grey paper; the text is legible to a human and unreadable to OCR.
     * - **a page with no true white gets paper whitening.** Handwriting on a yellow legal pad has no
     *   paper-white pixel, and a searchable PDF of it looks dirty without this pass.
     * - **a page whose ink is not dark gets a shadow pass.** Photographing a book curves the page, and
     *   the curve is a shadow gradient; removing it is what makes a book scan look flat.
     * - **a page with clipped highlights is left alone.** Nothing recovers a blown highlight, and
     *   adding contrast would only clip more.
     */
    fun adjustmentsFor(stats: Stats): Adjustments {
        if (!stats.measurable) return Adjustments()
        val brightness = when {
            stats.mean < DARK_PAGE_MEAN -> ((DARK_PAGE_MEAN - stats.mean) / DARK_PAGE_RANGE)
                .coerceIn(0f, MAX_BRIGHTNESS)

            // A page that is already bright is left bright: lifting white paper further only clips it.
            else -> 0f
        }

        val contrast = when {
            stats.contrast < FLAT_PAGE_CONTRAST -> {
                ((FLAT_PAGE_CONTRAST - stats.contrast) / FLAT_PAGE_RANGE).coerceIn(0f, MAX_CONTRAST)
            }

            else -> {
                0f
            }
        }

        // Paper whitening when the page has no true white in it at all. A page with a decent paper
        // fraction already has its paper, and pushing it further turns text edges into halos. The
        // mean is deliberately not consulted: the fixture this rule exists for - handwriting on a
        // legal pad under a warm lamp - sits *below* the dark-page line at a mean of 143, and an
        // earlier version of the rule that required a bright mean rejected exactly that page.
        val paperWhitening = stats.paperFraction < MIN_PAPER_FRACTION

        // A shadow pass when the page has real tonal range but no true black anywhere. That is the
        // book-curve signature: the shadow lifts the darkest part of the page, so p05 rises even though
        // the page plainly has ink on it. Keying on an ink *count* instead was wrong - a page whose ink
        // sits at 110 rather than 40 has no pixels below the ink level at all, and the probe showed
        // exactly that: a curved page measuring inkFraction 0.0.
        val shadowRemoval = stats.contrast > SHADOW_MIN_RANGE && stats.p05 > SHADOW_P05

        // White balance when the page is a photograph's subject rather than a sheet of paper: a card,
        // a whiteboard or a receipt under mixed light. Detected as a page with real colour in it, which
        // the ink/paper split cannot see, so the caller passes a flag instead of guessing.
        return Adjustments(
            brightness = brightness,
            contrast = contrast,
            detail = if (stats.contrast < VERY_FLAT_CONTRAST) DETAIL_FOR_FLAT_PAGE else 0f,
            shadowRemoval = shadowRemoval,
            paperWhitening = paperWhitening,
            whiteBalance = false,
        )
    }

    /**
     * The stats of a frame with nothing in it.
     *
     * Every rule must treat this as "do nothing": the sentinel has a mid-tone fraction of 1, which is
     * what stops the binary rule voting to threshold an empty plane.
     */
    val EMPTY_STATS = Stats(
        mean = 128f,
        p05 = 128f,
        p95 = 128f,
        inkFraction = 0f,
        paperFraction = 0f,
        midToneFraction = 1f,
        measurable = false,
    )

    /**
     * The stats of a luminance plane.
     *
     * A 256-bin histogram, then the percentiles read off it. Percentiles rather than min and max
     * because one specular highlight or one dust speck would otherwise define the whole page's range.
     */
    fun statsOf(width: Int, height: Int, luminance: ByteArray): Stats {
        if (width <= 0 || height <= 0 || luminance.size < width * height) {
            return EMPTY_STATS
        }
        val histogram = IntArray(256)
        var sum = 0L
        var count = 0
        // Sampling every other pixel in both axes: a histogram does not need every pixel and this is a
        // quarter of the work.
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val value = luminance[y * width + x].toInt() and 0xFF
                histogram[value]++
                sum += value
                count++
                x += 2
            }
            y += 2
        }
        if (count == 0) return EMPTY_STATS
        val mean = (sum.toFloat() / count)
        val inkFraction = fractionBelow(histogram, count, INK_LEVEL)
        val (litInk, litMid) = litShares(width, height, luminance)
        return Stats(
            mean = mean,
            p05 = percentile(histogram, count, 0.05f),
            p95 = percentile(histogram, count, 0.95f),
            inkFraction = inkFraction,
            paperFraction = fractionAbove(histogram, count, PAPER_LEVEL),
            midToneFraction = fractionBetween(histogram, count, INK_LEVEL, PAPER_LEVEL),
            inkPixels = (inkFraction * count).roundToInt(),
            litInk = litInk,
            litMid = litMid,
        )
    }

    /**
     * [Stats.litInk] and [Stats.litMid]: each pixel divided by the page's own lighting, which is the plane with the ink taken
     * out (a grey closing, the largest neighbour then the smallest, a fortieth of the short side across) and softened by a box
     * blur of the same size. The same idea as the shadow filter, at the analysis size.
     */
    private fun litShares(width: Int, height: Int, luminance: ByteArray): Pair<Float, Float> {
        val size = width * height
        val radius = max(1, min(width, height) / LIGHT_DIVISOR / 2)
        val plane = FloatArray(size) { (luminance[it].toInt() and 0xFF).toFloat() }
        val light = plane.copyOf()
        val scratch = FloatArray(size)
        extreme(light, scratch, width, height, radius, larger = true)
        extreme(light, scratch, width, height, radius, larger = false)
        boxBlur(light, scratch, width, height, radius)
        var ink = 0
        var mid = 0
        for (index in 0 until size) {
            val ratio = plane[index] / max(light[index], 1f)
            if (ratio < LIT_INK)
                ink++
            else if (ratio < LIT_PAPER)
                mid++
        }
        return ink.toFloat() / size to mid.toFloat() / size
    }

    /** A separable square max ([larger]) or min filter of [radius], edges clamped, in place. */
    private fun extreme(plane: FloatArray, scratch: FloatArray, width: Int, height: Int, radius: Int, larger: Boolean) {
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var best = plane[row + x]
                for (k in max(0, x - radius)..min(width - 1, x + radius)) {
                    val v = plane[row + k]
                    if (if (larger) v > best else v < best) best = v
                }
                scratch[row + x] = best
            }
        }
        for (x in 0 until width) {
            for (y in 0 until height) {
                var best = scratch[y * width + x]
                for (k in max(0, y - radius)..min(height - 1, y + radius)) {
                    val v = scratch[k * width + x]
                    if (if (larger) v > best else v < best) best = v
                }
                plane[y * width + x] = best
            }
        }
    }

    /** A separable box mean of [radius], edges clamped, in place. */
    private fun boxBlur(plane: FloatArray, scratch: FloatArray, width: Int, height: Int, radius: Int) {
        val span = (2 * radius + 1).toFloat()
        for (y in 0 until height) {
            val row = y * width
            var sum = 0f
            for (k in -radius..radius) sum += plane[row + k.coerceIn(0, width - 1)]
            for (x in 0 until width) {
                scratch[row + x] = sum / span
                sum += plane[row + min(x + radius + 1, width - 1)] - plane[row + max(x - radius, 0)]
            }
        }
        for (x in 0 until width) {
            var sum = 0f
            for (k in -radius..radius) sum += scratch[k.coerceIn(0, height - 1) * width + x]
            for (y in 0 until height) {
                plane[y * width + x] = sum / span
                sum += scratch[min(y + radius + 1, height - 1) * width + x] - scratch[max(y - radius, 0) * width + x]
            }
        }
    }

    /** The luminance at [fraction] of the cumulative distribution. */
    private fun percentile(histogram: IntArray, count: Int, fraction: Float): Float {
        val target = (count * fraction).toInt()
        var cumulative = 0
        for (value in histogram.indices) {
            cumulative += histogram[value]
            if (cumulative >= target) return value.toFloat()
        }
        return 255f
    }

    private fun fractionBelow(histogram: IntArray, count: Int, level: Int): Float {
        var total = 0
        for (value in 0..level) total += histogram[value]
        return total.toFloat() / count
    }

    private fun fractionAbove(histogram: IntArray, count: Int, level: Int): Float {
        var total = 0
        for (value in level..255) total += histogram[value]
        return total.toFloat() / count
    }

    private fun fractionBetween(histogram: IntArray, count: Int, low: Int, high: Int): Float {
        var total = 0
        for (value in low..high) total += histogram[value]
        return total.toFloat() / count
    }

    /**
     * Which named filter suits a page, given its stats (FR-CAP-014's automatic type choice).
     *
     * The order matters and is deliberate: black-and-white is chosen only when the page is *already*
     * near-binary, because thresholding a page that is not near-binary destroys a photograph or a
     * coloured diagram that happens to be on it.
     *
     * [colourful] is the page's colour test ([isColourful]): a page with colour never gets a look that throws it away.
     * [strip] says the page has a receipt's shape. Unknown shape is not a receipt: Receipt is the one look that must only ever
     * be chosen for a receipt.
     *
     * Measured on 119 labelled pages (2026-11-05, audit3 S6): 52 documents, 30 flyers and magazines, 24 receipts, 5 cards,
     * 8 synthetic whiteboards. The earlier rule (dark and flat means receipt) chose Receipt for 21 of 52 documents and 3 of
     * 30 flyers, among them the flowchart and the conference flyer of the 2026-10-31 device pass; this one chooses it for no
     * page that is not a receipt, and Whiteboard for no page that is not a whiteboard (the earlier rule: 4 receipts and a
     * magazine page).
     */
    fun filterFor(stats: Stats, colourful: Boolean = false, strip: Boolean = false): String = when {
        // Almost no mid-tones and real contrast: the page is already text on white, so a threshold
        // costs nothing. The mid-tone term is what rejects a noisy photograph, which has plenty of
        // contrast and no empty middle - the probe showed one being thresholded without it.
        stats.contrast > BINARY_CONTRAST &&
            stats.midToneFraction < MAX_MID_TONES_FOR_BINARY &&
            stats.inkFraction < MAX_INK_FOR_BINARY &&
            stats.litInk < MAX_LIT_INK_FOR_BINARY -> {
            FilterIds.BLACK_AND_WHITE
        }

        // A strip of plain print with no colour: a receipt. The shape is the evidence, not the brightness: a receipt is often
        // the brightest thing in the photo, and a dim flyer or a flowchart shot in a dim room measured exactly like the old
        // "dark and flat" receipt test.
        strip && !colourful && stats.litMid < RECEIPT_MAX_LIT_MID && stats.litInk < RECEIPT_MAX_LIT_INK -> {
            FilterIds.RECEIPT
        }

        // A bright, flat, nearly empty surface with a few strokes and no print or picture in between: a whiteboard. A page of
        // print has grey between its letters at the analysis size; a board has bare surface. A faint page with almost no ink
        // stays a page.
        !colourful && !strip &&
            stats.mean > WHITEBOARD_MIN_MEAN &&
            stats.contrast < WHITEBOARD_MAX_CONTRAST &&
            stats.litMid < WHITEBOARD_MAX_LIT_MID &&
            stats.litInk >= WHITEBOARD_MIN_LIT_INK && stats.litInk < WHITEBOARD_MAX_LIT_INK -> {
            FilterIds.WHITEBOARD
        }

        // Bright and flat with its colour in a picture (a card, a photograph lit to look like paper): ID card keeps the colour as
        // it is, where the paper looks would lift and saturate it (a photo-ID measured 2.3 times its own chroma under Whiteboard
        // and 0.98 under ID card).
        stats.mean > BRIGHT_PAGE_MEAN && stats.contrast < FLAT_PAGE_CONTRAST && colourful && stats.litMid > PICTURE_MIN_LIT_MID -> {
            FilterIds.ID_CARD
        }

        else -> {
            FilterIds.MAGIC_COLOR
        }
    }

    /** The filter and adjustments a page should carry, as one value. */
    fun enhanceFor(stats: Stats, colourful: Boolean = false, strip: Boolean = false): Enhancement =
        Enhancement(filterId = filterFor(stats, colourful, strip), adjustments = adjustmentsFor(stats))

    /**
     * True when an upright page of [width] by [height] is taller than any sheet of paper: legal paper is 1.65 times as long as it
     * is wide. Only a tall strip counts: the filter runs after the page's turn, so an upright receipt is tall, while a wide one is a
     * leaflet, a cheque or two pages side by side (R4 F1: 3 wide DocUNet pages, among them a card insert, were made Receipts).
     */
    fun isStrip(width: Int, height: Int): Boolean = height >= RECEIPT_SHAPE * width

    data class Enhancement(val filterId: String, val adjustments: Adjustments) {
        fun asFilterRef(strength: Float = 1f): FilterRef = FilterRef(id = filterId, strength = strength)
    }

    /**
     * A rough "is this page a photograph of a scene or a sheet of paper" test.
     *
     * Used to decide whether a page keeps its colour. The test counts the share of sampled pixels that are saturated, not the
     * page's mean chroma: a coloured stamp or a logo covers a few per cent of a page, and a mean over the whole page would dilute
     * it below any threshold that a tinted but otherwise neutral sheet stays under.
     */
    fun isColourful(uChroma: ByteArray, vChroma: ByteArray, count: Int): Boolean {
        if (count <= 0) return false
        val step = max(1, count / COLOUR_SAMPLE_COUNT)
        var index = 0
        var sampled = 0
        var saturated = 0
        while (index < count) {
            val chroma = max(
                abs((uChroma[index].toInt() and 0xFF) - 128),
                abs((vChroma[index].toInt() and 0xFF) - 128),
            )
            if (chroma > COLOURED_PIXEL_CHROMA) saturated++
            index += step
            sampled++
        }
        if (sampled == 0) return false
        return saturated.toFloat() / sampled > COLOURED_SHARE
    }

    /**
     * The linear exposure correction for a page, in stops.
     *
     * Not currently applied - it is what a future `ml_enhance` step would use as its input - but it is
     * here because it is the number that says whether a page is recoverable at all, and the diagnostics
     * screen shows it.
     */
    fun exposureStops(stats: Stats): Float {
        val target = 200f
        if (stats.mean <= 1f) return 0f
        return (ln(target / stats.mean) / ln(2f)).coerceIn(-2f, 2f)
    }

    private const val RECEIPT_SHAPE = 1.8f
    private const val DARK_PAGE_MEAN = 150f
    private const val DARK_PAGE_RANGE = 120f
    private const val MAX_BRIGHTNESS = 0.35f
    private const val FLAT_PAGE_CONTRAST = 150f
    private const val FLAT_PAGE_RANGE = 150f
    private const val VERY_FLAT_CONTRAST = 110f
    private const val MAX_CONTRAST = 0.35f
    private const val DETAIL_FOR_FLAT_PAGE = 0.25f
    private const val MIN_PAPER_FRACTION = 0.08f

    private const val SHADOW_P05 = 90f
    private const val INK_LEVEL = 100
    private const val PAPER_LEVEL = 190
    private const val BINARY_CONTRAST = 200f
    private const val MAX_INK_FOR_BINARY = 0.35f

    /**
     * Above this share of ink against its own lighting the page is a picture, not print: 4 of 200 grey Open Images photographs
     * (0.087 to 0.126) were thresholded to black and white (R4 F1). A dense text page can measure more (DocUNet photographs: median
     * 0.039, 95th percentile 0.097) and then gets Magic Color, which keeps its print; a photograph made black and white is lost.
     */
    private const val MAX_LIT_INK_FOR_BINARY = 0.08f

    /** Above this much mid-tone content the page is not text on paper. */
    private const val MAX_MID_TONES_FOR_BINARY = 0.18f

    /** The tonal range a page needs before a shadow pass is worth doing. */
    private const val SHADOW_MIN_RANGE = 60f
    private const val BRIGHT_PAGE_MEAN = 190f

    /** The lighting plane of [litShares] is a closing this fraction of the short side across. */
    private const val LIGHT_DIVISOR = 40

    /** Below this share of its lighting a pixel is ink; above [LIT_PAPER] it is paper. */
    private const val LIT_INK = 0.6f
    private const val LIT_PAPER = 0.88f

    /** A receipt is plain print: little between ink and paper, and not a solid block of ink. */
    private const val RECEIPT_MAX_LIT_MID = 0.12f
    private const val RECEIPT_MAX_LIT_INK = 0.12f

    /**
     * A whiteboard: bright, flat, almost no mid-tones, and some strokes but not a page of them. Every real document and receipt
     * of the labelled set failed at least one of these; a faint book page (0.3 % ink, A2-D08) fails the ink minimum.
     */
    private const val WHITEBOARD_MIN_MEAN = 175f
    private const val WHITEBOARD_MAX_CONTRAST = 80f
    private const val WHITEBOARD_MAX_LIT_MID = 0.02f
    private const val WHITEBOARD_MIN_LIT_INK = 0.008f
    private const val WHITEBOARD_MAX_LIT_INK = 0.04f

    /** A bright page with this much in the mid-tones and some colour carries a picture, and keeps it as ID card does. */
    private const val PICTURE_MIN_LIT_MID = 0.15f

    /**
     * How far a pixel's chroma must be from neutral to count as coloured. Paper under a lamp carries a faint warm cast of a few
     * levels, and that must not make a page colourful; a red or blue stamp is well past this.
     */
    private const val COLOURED_PIXEL_CHROMA = 24
    /** The share of sampled pixels that must be coloured for the page to keep its colour. */
    private const val COLOURED_SHARE = 0.01f
    private const val COLOUR_SAMPLE_COUNT = 4096
}

/** The minimum and maximum a slider may take, so the UI and the model agree (FR-EDT-005). */
object AdjustmentLimits {
    const val BRIGHTNESS = 0.6f
    const val CONTRAST = 0.6f
    const val DETAIL = 1f

    /** Clamps every slider into range; a recipe from a newer build could carry anything. */
    fun clamp(adjust: Adjustments): Adjustments = adjust.copy(
        brightness = adjust.brightness.coerceIn(-BRIGHTNESS, BRIGHTNESS),
        contrast = adjust.contrast.coerceIn(-CONTRAST, CONTRAST),
        detail = adjust.detail.coerceIn(0f, DETAIL),
    )

    /** True when a slider is at its neutral position, for a "reset" affordance. */
    fun isNeutral(adjust: Adjustments): Boolean = adjust.isDefault

    /** Rounds a slider for stable storage, so a drag that ends where it started writes nothing. */
    fun quantise(value: Float): Float = (value * QUANTISATION).toInt() / QUANTISATION

    private const val QUANTISATION = 100f
}

/** The strength a filter's slider may take. */
internal fun clampStrength(strength: Float): Float = min(1f, max(0f, strength))
