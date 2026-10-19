// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Brings ink back to a page that has faded (M1 1.19-01, FR-EDT-020).
 *
 * Old receipts, thermal prints and sun-struck photocopies keep their shape and lose their contrast: the ink is a light grey on a
 * paper that has yellowed or darkened unevenly, and a recogniser or a reader cannot tell them apart. Two things are undone, in
 * this order:
 *
 * - **the paper's own tone**: every pixel is divided by the paper's brightness under it (a flat-field correction), so a
 *   shadowed corner and a clean one have the same white and the ink is measured against its own paper;
 * - **the ink's weakness**: the values are stretched so the darkest 0.5% is black and the paper is white, and the middle is
 *   pulled down with a gamma, so faint strokes are as strong as a fresh print's.
 *
 * `strength` blends from the original (0) to the full restoration (1). Colour is kept: all three channels move by the same
 * factor, so a blue stamp on a faded page is still blue.
 */
class FadedRestoreOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val strength = parameters.float(STRENGTH)
        if (strength <= 0f) return image
        val w = image.width
        val h = image.height
        val grey = PagePixels.grey(image)
        val background = PagePixels.background(grey, w, h, max(8, min(w, h) / PAPER_WINDOW))

        // The darkest values of the page after its paper is flattened: where "black" is for this page.
        val histogram = IntArray(256)
        for (i in grey.indices) {
            val flat = (grey[i].toInt() and 0xFF) * 255f / max(1f, background[i])
            histogram[flat.toInt().coerceIn(0, 255)]++
        }
        var seen = 0
        var black = 0
        val limit = (grey.size * BLACK_PERCENTILE).toInt()
        while (black < 254 && seen + histogram[black] < limit) seen += histogram[black++]
        // Paper within a few levels of white counts as white, so a small error in the paper estimate is not stretched.
        val span = max(40f, WHITE - black)
        val gamma = 1f + GAMMA_GAIN * strength

        val out = PixelImage(w, h, ByteArray(w * h * PixelImage.CHANNELS))
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val gain = 255f / max(1f, background[i])
                val g = (grey[i].toInt() and 0xFF) * gain
                val stretched = ((g - black) / span).coerceIn(0f, 1f).pow(gamma) * 255f
                // The same factor on every channel, so colour is kept; a pixel with no grey keeps none.
                val factor = if (g < 1f) 1f else stretched / g
                val k = 1f + (factor - 1f) * strength
                out.set(
                    x, y,
                    (image.red(x, y) * gain * k).toInt().coerceIn(0, 255),
                    (image.green(x, y) * gain * k).toInt().coerceIn(0, 255),
                    (image.blue(x, y) * gain * k).toInt().coerceIn(0, 255),
                )
            }
        }
        return out
    }

    companion object {
        const val ID = RecipeOpIds.FADED_RESTORE
        const val STRENGTH = "strength"
        const val ENGINE_VERSION = "faded-flatfield-1"
        private const val PAPER_WINDOW = 12
        private const val BLACK_PERCENTILE = 0.005f
        private const val WHITE = 245f
        private const val GAMMA_GAIN = 0.7f

        val SCHEMA = OpSchema(ID, version = 1, params = listOf(OpParam.FloatParam(STRENGTH, 0.8f, 0f, 1f)))
    }
}

/**
 * Removes a printing colour from a page and leaves the black (M1 1.19-01, FR-EDT-020).
 *
 * A form's red boxes, a ledger's blue rules, a rubber stamp over the text: the person wants the writing and not the print it
 * sits on. A pixel is dropped when its hue is near the chosen colour's and it is clearly coloured (not grey, not near black);
 * it becomes the paper. Black and dark grey have no hue to speak of, so ink survives; a coloured pixel's neighbours are dropped
 * with it, because the edge of a coloured line is a lighter shade of the same colour.
 *
 * `color` is `red`, `green`, `blue` or `auto`, which takes the most common strongly coloured hue on the page when it covers a
 * plausible amount of it (a form's rules, not a photograph). `tolerance` widens or narrows the hue band.
 */
class ColorDropoutOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val w = image.width
        val h = image.height
        val hue = FloatArray(w * h)
        val coloured = BooleanArray(w * h)
        val hueHistogram = IntArray(HUE_BINS)
        var colouredCount = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val r = image.red(x, y)
                val g = image.green(x, y)
                val b = image.blue(x, y)
                val top = max(r, max(g, b))
                val bottom = min(r, min(g, b))
                val chroma = top - bottom
                val i = y * w + x
                if (top < MIN_VALUE || chroma < MIN_CHROMA || chroma < top * MIN_SATURATION) continue
                hue[i] = hueOf(r, g, b, top, chroma)
                coloured[i] = true
                colouredCount++
                hueHistogram[(hue[i] / 360f * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)]++
            }
        }
        if (colouredCount == 0) return image
        val target = when (parameters.choice(COLOR)) {
            "red" -> RED
            "green" -> GREEN
            "blue" -> BLUE
            else -> autoHue(hueHistogram, colouredCount, w * h) ?: return image
        }
        val halfBand = BAND_BASE + BAND_GAIN * parameters.float(TOLERANCE)
        val drop = BooleanArray(w * h)
        var any = false
        for (i in drop.indices) {
            if (coloured[i] && hueDistance(hue[i], target) <= halfBand) {
                drop[i] = true
                any = true
            }
        }
        if (!any) return image
        // The soft edge of a coloured line is a paler version of it: take the neighbours of what was dropped that are coloured.
        val wide = drop.copyOf()
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (drop[i] || !coloured[i]) continue
                val beside = (x > 0 && drop[i - 1]) || (x < w - 1 && drop[i + 1]) ||
                    (y > 0 && drop[i - w]) || (y < h - 1 && drop[i + w])
                if (beside) wide[i] = true
            }
        }
        val grey = PagePixels.grey(image)
        // The paper's tone is read as if what is being dropped were already paper, so a large stamp or a heavy rule does not
        // darken the estimate under itself and leave a grey patch where it was.
        val forPaper = grey.copyOf()
        for (i in wide.indices) if (wide[i]) forPaper[i] = -1
        val background = PagePixels.background(forPaper, w, h, max(8, min(w, h) / PAPER_WINDOW))
        val paper = paperColour(image, wide)
        val paperGrey = max(1f, (paper[0] * 299 + paper[1] * 587 + paper[2] * 114) / 1000f)
        val out = image.copy()
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!wide[i]) continue
                val k = background[i] / paperGrey
                out.set(
                    x, y,
                    (paper[0] * k).toInt().coerceIn(0, 255),
                    (paper[1] * k).toInt().coerceIn(0, 255),
                    (paper[2] * k).toInt().coerceIn(0, 255),
                )
            }
        }
        return out
    }

    private fun hueOf(r: Int, g: Int, b: Int, top: Int, chroma: Int): Float {
        val raw = when (top) {
            r -> ((g - b).toFloat() / chroma) % 6f
            g -> (b - r).toFloat() / chroma + 2f
            else -> (r - g).toFloat() / chroma + 4f
        }
        return ((raw * 60f) + 360f) % 360f
    }

    private fun hueDistance(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return min(d, 360f - d)
    }

    /** The most common hue, if the coloured pixels are a believable share of the page. */
    private fun autoHue(histogram: IntArray, coloured: Int, total: Int): Float? {
        val share = coloured.toFloat() / total
        if (share < AUTO_MIN_SHARE || share > AUTO_MAX_SHARE) return null
        // Smooth over three bins so a band that straddles two is not split.
        var best = 0
        var bestCount = -1
        for (bin in histogram.indices) {
            val count = histogram[(bin + HUE_BINS - 1) % HUE_BINS] + histogram[bin] + histogram[(bin + 1) % HUE_BINS]
            if (count > bestCount) {
                bestCount = count
                best = bin
            }
        }
        return (best + 0.5f) / HUE_BINS * 360f
    }

    /** The colour of the paper: each channel's value at the 70th percentile among the pixels that were not dropped. */
    private fun paperColour(image: PixelImage, dropped: BooleanArray): IntArray {
        val result = IntArray(3)
        for (channel in 0 until 3) {
            val histogram = IntArray(256)
            var count = 0
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    if (dropped[y * image.width + x]) continue
                    val v = when (channel) {
                        0 -> image.red(x, y)
                        1 -> image.green(x, y)
                        else -> image.blue(x, y)
                    }
                    histogram[v]++
                    count++
                }
            }
            if (count == 0) {
                result[channel] = 255
                continue
            }
            var seen = 0
            var level = 255
            while (level > 0 && seen < count * 0.3f) seen += histogram[level--]
            result[channel] = level
        }
        return result
    }

    companion object {
        const val ID = RecipeOpIds.COLOR_DROPOUT
        const val COLOR = "color"
        const val TOLERANCE = "tolerance"
        const val ENGINE_VERSION = "dropout-hsv-1"
        private const val HUE_BINS = 36
        private const val RED = 0f
        private const val GREEN = 120f
        private const val BLUE = 225f
        private const val BAND_BASE = 18f
        private const val BAND_GAIN = 34f
        private const val MIN_VALUE = 50
        private const val MIN_CHROMA = 28
        private const val MIN_SATURATION = 0.22f
        private const val AUTO_MIN_SHARE = 0.002f
        private const val AUTO_MAX_SHARE = 0.3f
        private const val PAPER_WINDOW = 12

        val SCHEMA = OpSchema(
            ID,
            version = 1,
            params = listOf(
                OpParam.ChoiceParam(COLOR, listOf("auto", "red", "green", "blue"), "auto"),
                OpParam.FloatParam(TOLERANCE, 0.5f, 0f, 1f),
            ),
        )
    }
}

/**
 * Takes ruled lines and graph-paper grids out of a page and keeps the writing (M1 1.19-01, FR-EDT-020).
 *
 * A line is a *long thin run of ink*. Rows and columns are scanned for runs of dark pixels at least `length` long (a share of the
 * page's width), and a run counts as a ruled line only if it is **thin** (no more than `thickness` pixels the other way):
 * a pen stroke that crosses a rule makes the pixels where they meet part of something thicker, so those pixels fail the test
 * and stay. What is left of the rule on either side of a crossing is painted out, and the writing is intact across it. A
 * heavy bar (a table's border, the stem of a headline letter) is thicker than a rule and is left too.
 */
class GridRemovalOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val w = image.width
        val h = image.height
        val thickness = max(2, (parameters.float(THICKNESS) * min(w, h) / REFERENCE).toInt())
        val minimum = max(MIN_RUN, (parameters.float(LENGTH) * w).toInt())
        val grey = PagePixels.grey(image)
        val background = PagePixels.background(grey, w, h, max(8, min(w, h) / PAPER_WINDOW))
        val ink = PagePixels.inkMask(grey, background, INK_SHARE)

        val horizontalRun = runLengths(ink, w, h, horizontal = true)
        val verticalRun = runLengths(ink, w, h, horizontal = false)
        val remove = BooleanArray(w * h)
        var any = false
        for (i in remove.indices) {
            if (!ink[i]) continue
            // A rule is long one way and thin the other.
            val ruleAcross = horizontalRun[i] >= minimum && verticalRun[i] <= thickness
            val ruleDown = verticalRun[i] >= minimum && horizontalRun[i] <= thickness
            if (ruleAcross || ruleDown) {
                remove[i] = true
                any = true
            }
        }
        if (!any) return image
        // Where one rule crosses another the pixels are part of a thick cross, so they failed the test: they are rule too when
        // rule runs out of the square on all four sides (a pen stroke over a rule has rule on two sides at most).
        val crossings = ArrayList<Int>()
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!ink[i] || remove[i] || horizontalRun[i] < minimum || verticalRun[i] < minimum) continue
                val reach = thickness + 1
                if (removedWithin(remove, w, h, x, y, -1, 0, reach) && removedWithin(remove, w, h, x, y, 1, 0, reach) &&
                    removedWithin(remove, w, h, x, y, 0, -1, reach) && removedWithin(remove, w, h, x, y, 0, 1, reach)
                ) {
                    crossings += i
                }
            }
        }
        for (i in crossings) remove[i] = true
        // The halo of a rule is paler than the rule and not "ink": take the pixels beside a removed one that are darker than paper.
        val wide = remove.copyOf()
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                if (remove[i]) continue
                val dark = (grey[i].toInt() and 0xFF) < background[i] * HALO_SHARE
                val beside = remove[i - 1] || remove[i + 1] || remove[i - w] || remove[i + w]
                if (dark && beside && !ink[i]) wide[i] = true
            }
        }
        return PushPullFill.fill(image, wide)
    }

    private fun removedWithin(
        remove: BooleanArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        dx: Int,
        dy: Int,
        reach: Int,
    ): Boolean {
        for (d in 1..reach) {
            val px = x + dx * d
            val py = y + dy * d
            if (px < 0 || py < 0 || px >= w || py >= h) return false
            if (remove[py * w + px]) return true
        }
        return false
    }

    /** For each ink pixel, the length of the unbroken run of ink it lies in, along rows or down columns. */
    private fun runLengths(ink: BooleanArray, w: Int, h: Int, horizontal: Boolean): IntArray {
        val out = IntArray(w * h)
        val outer = if (horizontal) h else w
        val inner = if (horizontal) w else h
        for (line in 0 until outer) {
            var start = -1
            for (step in 0..inner) {
                val index = if (step < inner) (if (horizontal) line * w + step else step * w + line) else -1
                val on = index >= 0 && ink[index]
                if (on && start < 0) start = step
                if (!on && start >= 0) {
                    val length = step - start
                    for (s in start until step) out[if (horizontal) line * w + s else s * w + line] = length
                    start = -1
                }
            }
        }
        return out
    }

    companion object {
        const val ID = RecipeOpIds.GRID_REMOVAL
        const val LENGTH = "length"
        const val THICKNESS = "thickness"
        const val ENGINE_VERSION = "grid-runs-1"
        private const val MIN_RUN = 16
        private const val REFERENCE = 1000f
        private const val INK_SHARE = 0.85f
        private const val HALO_SHARE = 0.93f
        private const val PAPER_WINDOW = 12

        val SCHEMA = OpSchema(
            ID,
            version = 1,
            params = listOf(
                // The shortest run that is a rule, as a share of the picture's width.
                OpParam.FloatParam(LENGTH, 0.08f, 0.02f, 0.5f),
                // The thickest rule, in pixels per thousand pixels of the picture's short side.
                OpParam.FloatParam(THICKNESS, 5f, 1f, 20f),
            ),
        )
    }
}

/**
 * Crops a page to its content, gives it an even margin, and optionally fits it to a sheet's proportions (M1 1.19-01).
 *
 * A scan is often a small page in a big photograph, or a page with a margin down one side only. The content box is where the ink
 * is (ignoring specks), the margin is the same on every side (`margin`, as a share of the page's longer side), and with `aspect`
 * set to `a4` the result is padded with paper so it has the proportions of an A4 sheet without stretching anything.
 */
class NormalizePageOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val w = image.width
        val h = image.height
        val grey = PagePixels.grey(image)
        val background = PagePixels.background(grey, w, h, max(8, min(w, h) / PAPER_WINDOW))
        val ink = PagePixels.inkMask(grey, background, INK_SHARE)
        val rowCounts = IntArray(h)
        val columnCounts = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (ink[y * w + x]) {
                    rowCounts[y]++
                    columnCounts[x]++
                }
            }
        }
        val rowFloor = max(2, (w * SPECK_SHARE).toInt())
        val columnFloor = max(2, (h * SPECK_SHARE).toInt())
        val top = rowCounts.indexOfFirst { it >= rowFloor }
        val bottom = rowCounts.indexOfLast { it >= rowFloor }
        val left = columnCounts.indexOfFirst { it >= columnFloor }
        val right = columnCounts.indexOfLast { it >= columnFloor }
        if (top < 0 || left < 0 || bottom <= top || right <= left) return image

        val margin = (parameters.float(MARGIN) * max(w, h)).toInt()
        var x0 = left - margin
        var y0 = top - margin
        var x1 = right + 1 + margin
        var y1 = bottom + 1 + margin
        if (parameters.choice(ASPECT) == "a4") {
            val ratio = A4_RATIO
            val boxW = x1 - x0
            val boxH = y1 - y0
            // Pad the short side, never the long one, so the sheet is the smallest of that shape that holds the content.
            if (boxH < boxW * ratio) {
                val pad = ((boxW * ratio - boxH) / 2f).toInt()
                y0 -= pad
                y1 += pad
            } else {
                val pad = ((boxH / ratio - boxW) / 2f).toInt()
                x0 -= pad
                x1 += pad
            }
        }
        if (x0 == 0 && y0 == 0 && x1 == w && y1 == h) return image
        val outW = max(1, x1 - x0)
        val outH = max(1, y1 - y0)
        val paper = borderPaper(image)
        val out = PixelImage.filled(outW, outH, paper[0], paper[1], paper[2])
        for (y in max(0, y0) until min(h, y1)) {
            for (x in max(0, x0) until min(w, x1)) {
                out.set(x - x0, y - y0, image.red(x, y), image.green(x, y), image.blue(x, y))
            }
        }
        return out
    }

    /** The paper's colour, read from the picture's border where there is rarely anything but paper. */
    private fun borderPaper(image: PixelImage): IntArray {
        val reds = ArrayList<Int>()
        val greens = ArrayList<Int>()
        val blues = ArrayList<Int>()
        val step = max(1, max(image.width, image.height) / BORDER_SAMPLES)
        for (x in 0 until image.width step step) {
            for (y in intArrayOf(0, image.height - 1)) {
                reds += image.red(x, y)
                greens += image.green(x, y)
                blues += image.blue(x, y)
            }
        }
        for (y in 0 until image.height step step) {
            for (x in intArrayOf(0, image.width - 1)) {
                reds += image.red(x, y)
                greens += image.green(x, y)
                blues += image.blue(x, y)
            }
        }
        fun median(values: List<Int>) = values.sorted()[values.size / 2]
        return intArrayOf(median(reds), median(greens), median(blues))
    }

    companion object {
        const val ID = RecipeOpIds.NORMALIZE_PAGE
        const val MARGIN = "margin"
        const val ASPECT = "aspect"
        const val ENGINE_VERSION = "normalize-box-1"
        const val A4_RATIO = 297f / 210f
        private const val INK_SHARE = 0.8f
        private const val SPECK_SHARE = 0.002f
        private const val PAPER_WINDOW = 12
        private const val BORDER_SAMPLES = 64

        val SCHEMA = OpSchema(
            ID,
            version = 1,
            params = listOf(
                OpParam.FloatParam(MARGIN, 0.04f, 0f, 0.2f),
                OpParam.ChoiceParam(ASPECT, listOf("keep", "a4"), "keep"),
            ),
        )
    }
}
