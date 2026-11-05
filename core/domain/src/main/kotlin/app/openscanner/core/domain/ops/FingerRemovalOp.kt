// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.engine.imaging.PixelImage
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Takes the fingers that hold a page down out of its picture (M1 1.17-04, FR-CAP-024).
 *
 * A book is held open by thumbs. They sit in the margins, they are skin-coloured and the paper is not, and a person looking at
 * the scan wants them gone. This finds skin-coloured regions that belong to the margins and paints the paper over them.
 *
 * - **Skin** is read in the YCbCr colour space, where skin sits in a narrow box (Cb 77 to 127, Cr 133 to 173) whatever the
 *   light does to its brightness, and white paper (Cb and Cr both near 128) and black ink (no colour at all) are outside it.
 * - **A region counts as a finger** only if most of it lies in the margin band along an edge ([MARGIN]) and it is big enough
 *   to be one ([MIN_AREA]). A skin-coloured shape in the middle of the page is a photograph, a logo or a stamp, and is left.
 * - **The fill** is the surrounding paper, spread into the hole by push-pull interpolation: the picture is shrunk with the
 *   hole excluded until the hole has been averaged over, then grown back, the known pixels winning wherever they are. It is
 *   smooth, so the paper's tone and a shadow's gradient carry across, and it never invents text.
 *
 * Only pixels inside a found region (and a thin border around it, for the finger's soft edge) are changed. The text of the page
 * is exactly as it was; where a finger covered text the text is still gone, because nothing in the picture says what it was.
 *
 * Parameters: `sensitivity` (how wide the skin box is, 0.3 to 1), and `margin` (how deep the band is, as a share of the
 * picture's shorter side, 0.05 to 0.35).
 */
class FingerRemovalOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val mask = fingerMask(image, parameters.float(SENSITIVITY), parameters.float(MARGIN)) ?: return image
        return PushPullFill.fill(image, mask)
    }

    companion object {
        const val ID = app.openscanner.core.model.RecipeOpIds.FINGER_REMOVAL
        const val SENSITIVITY = "sensitivity"
        const val MARGIN = "margin"
        const val ENGINE_VERSION = "fingers-skin-pushpull-1"

        /** The share of a region that must lie in the margin band for it to be a finger. */
        private const val IN_BAND = 0.6f

        /** The smallest finger, as a share of the picture's area. */
        private const val MIN_AREA = 0.0008f

        /** The pixels around a region that are painted too, where the finger's edge is soft. */
        private const val BORDER = 3

        val SCHEMA = OpSchema(
            id = ID,
            version = 1,
            params = listOf(
                OpParam.FloatParam(SENSITIVITY, 0.6f, 0.3f, 1f),
                OpParam.FloatParam(MARGIN, 0.18f, 0.05f, 0.35f),
            ),
        )

        /** True for the pixels to paint over, or null when there is no finger. */
        fun fingerMask(image: PixelImage, sensitivity: Float, margin: Float): BooleanArray? {
            val w = image.width
            val h = image.height
            val skin = BooleanArray(w * h)
            // The box widens with sensitivity: at 1 it takes Cb 70..130 and Cr 130..180; at 0.3 about half of that.
            val cbLow = (127 - 57 * sensitivity).toInt()
            val cbHigh = (97 + 33 * sensitivity).toInt().coerceAtMost(130)
            val crLow = (143 - 13 * sensitivity).toInt()
            val crHigh = (140 + 40 * sensitivity).toInt()
            var any = false
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val r = image.red(x, y)
                    val g = image.green(x, y)
                    val b = image.blue(x, y)
                    val luma = (299 * r + 587 * g + 114 * b) / 1000
                    if (luma < MIN_LUMA) continue
                    val cb = 128 + ((-169 * r - 331 * g + 500 * b) shr 10)
                    val cr = 128 + ((500 * r - 419 * g - 81 * b) shr 10)
                    // Cream or yellowed paper sits inside the box too, but with little colour in it: a finger is well away from neutral.
                    val chromaCb = cb - 128
                    val chromaCr = cr - 128
                    val colourful = chromaCb * chromaCb + chromaCr * chromaCr >= MIN_SKIN_CHROMA * MIN_SKIN_CHROMA
                    if (colourful && cb in cbLow..cbHigh && cr in crLow..crHigh) {
                        skin[y * w + x] = true
                        any = true
                    }
                }
            }
            if (!any) return null

            val band = max(1, (min(w, h) * margin).toInt())
            val minArea = max(MIN_PIXELS, (w * h * MIN_AREA).toInt())
            val mask = BooleanArray(w * h)
            val visited = BooleanArray(w * h)
            val stack = IntArray(w * h)
            var found = false
            // The pixels of the region being read, as plain integers: a region of skin can be most of a page, and a list of boxed
            // numbers for it would cost several times the memory.
            var members = IntArray(INITIAL_MEMBERS)
            for (start in skin.indices) {
                if (!skin[start] || visited[start]) continue
                var top = 0
                var area = 0
                var inBand = 0
                stack[top++] = start
                visited[start] = true
                while (top > 0) {
                    val at = stack[--top]
                    if (area == members.size) members = members.copyOf(area * 2)
                    members[area] = at
                    area++
                    val x = at % w
                    val y = at / w
                    if (x < band || y < band || x >= w - band || y >= h - band) inBand++
                    if (x > 0) top = visit(at - 1, skin, visited, stack, top)
                    if (x < w - 1) top = visit(at + 1, skin, visited, stack, top)
                    if (y > 0) top = visit(at - w, skin, visited, stack, top)
                    if (y < h - 1) top = visit(at + w, skin, visited, stack, top)
                }
                if (area >= minArea && inBand >= area * IN_BAND) {
                    for (member in 0 until area) mask[members[member]] = true
                    found = true
                }
            }
            if (!found) return null
            return grow(mask, w, h, BORDER)
        }

        /** Adds [index] to the stack if it is skin not yet seen, and returns the new height of the stack. */
        private fun visit(index: Int, skin: BooleanArray, visited: BooleanArray, stack: IntArray, top: Int): Int {
            if (!skin[index] || visited[index]) return top
            visited[index] = true
            stack[top] = index
            return top + 1
        }

        /** [mask] with every true pixel's neighbours within [radius] made true. */
        private fun grow(mask: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
            // Two passes of a box: along the rows, then down the columns.
            val across = BooleanArray(w * h)
            for (y in 0 until h) {
                var lastTrue = -radius - 1
                for (x in 0 until w) {
                    if (mask[y * w + x]) lastTrue = x
                    if (x - lastTrue <= radius) across[y * w + x] = true
                }
                lastTrue = w + radius + 1
                for (x in w - 1 downTo 0) {
                    if (mask[y * w + x]) lastTrue = x
                    if (lastTrue - x <= radius) across[y * w + x] = true
                }
            }
            val out = BooleanArray(w * h)
            for (x in 0 until w) {
                var lastTrue = -radius - 1
                for (y in 0 until h) {
                    if (across[y * w + x]) lastTrue = y
                    if (y - lastTrue <= radius) out[y * w + x] = true
                }
                lastTrue = h + radius + 1
                for (y in h - 1 downTo 0) {
                    if (across[y * w + x]) lastTrue = y
                    if (lastTrue - y <= radius) out[y * w + x] = true
                }
            }
            return out
        }

        private const val MIN_LUMA = 40
        private const val MIN_PIXELS = 24
        private const val INITIAL_MEMBERS = 1024

        /**
         * The least chroma, in YCbCr levels from neutral, that skin can have. Cream and yellowed paper score about 17 to 20 and pale
         * skin about 26 and up; a sheet that runs off the photo's edge is paper and must not be painted over.
         */
        private const val MIN_SKIN_CHROMA = 22
    }
}

/**
 * Fills the pixels a mask marks from the pixels around them, by push-pull interpolation (M1 1.17-04).
 *
 * Each level of a pyramid holds, for every cell, an average of the *known* pixels beneath it and how much of the cell was
 * known. Going down the pyramid ("push") the holes shrink until every cell has something; coming back up ("pull") each hole
 * takes what the coarser level says, the known pixels keeping their own values. The work is done in a window around each hole,
 * so a large picture with a small finger costs a small amount.
 */
object PushPullFill {
    private const val PAD = 24

    /** The most cells the push-pull pyramid is built on: about 16 MB of float planes, whatever the size of the picture. */
    private const val MAX_CELLS = 1_000_000

    /** A copy of [image] with the pixels where [hole] is true filled from the rest. */
    fun fill(image: PixelImage, hole: BooleanArray): PixelImage {
        val out = image.copy()
        val w = image.width
        val h = image.height
        // The window: the box around all the holes, plus room for the paper around them to be sampled.
        var x0 = w
        var y0 = h
        var x1 = -1
        var y1 = -1
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!hole[y * w + x]) continue
                x0 = min(x0, x)
                y0 = min(y0, y)
                x1 = max(x1, x)
                y1 = max(y1, y)
            }
        }
        if (x1 < 0) return out
        val pad = max(PAD, max(x1 - x0, y1 - y0) / 4)
        x0 = max(0, x0 - pad)
        y0 = max(0, y0 - pad)
        x1 = min(w - 1, x1 + pad)
        y1 = min(h - 1, y1 + pad)
        val cw = x1 - x0 + 1
        val ch = y1 - y0 + 1

        // The fill is smooth by construction, so push-pull can run on a copy of the window shrunk to at most [MAX_CELLS] cells, and
        // each hole pixel reads the shrunk fill back. At full size a whole page's window needed several hundred megabytes of float
        // planes, which is more than a 256 MB heap has to spare.
        val step = max(1, ceil(sqrt(cw.toDouble() * ch / MAX_CELLS)).toInt())
        val sw = (cw + step - 1) / step
        val sh = (ch + step - 1) / step
        val colour = Array(3) { FloatArray(sw * sh) }
        val weight = FloatArray(sw * sh)
        for (cy in 0 until sh) {
            for (cx in 0 until sw) {
                var red = 0f
                var green = 0f
                var blue = 0f
                var known = 0
                var total = 0
                for (y in cy * step until min(ch, (cy + 1) * step)) {
                    for (x in cx * step until min(cw, (cx + 1) * step)) {
                        total++
                        val sx = x0 + x
                        val sy = y0 + y
                        if (hole[sy * w + sx]) continue
                        red += image.red(sx, sy)
                        green += image.green(sx, sy)
                        blue += image.blue(sx, sy)
                        known++
                    }
                }
                if (known == 0) continue
                val at = cy * sw + cx
                colour[0][at] = red / known
                colour[1][at] = green / known
                colour[2][at] = blue / known
                weight[at] = known.toFloat() / total
            }
        }
        val filled = pushPull(colour, weight, sw, sh)
        for (y in 0 until ch) {
            for (x in 0 until cw) {
                val sx = x0 + x
                val sy = y0 + y
                if (!hole[sy * w + sx]) continue
                // The centre of this pixel, in cells of the shrunk window.
                val fx = (x + 0.5f) / step - 0.5f
                val fy = (y + 0.5f) / step - 0.5f
                out.set(
                    sx, sy,
                    sample(filled[0], sw, sh, fx, fy).toInt().coerceIn(0, 255),
                    sample(filled[1], sw, sh, fx, fy).toInt().coerceIn(0, 255),
                    sample(filled[2], sw, sh, fx, fy).toInt().coerceIn(0, 255),
                )
            }
        }
        return out
    }

    /** The value of [plane] (w by h) at the fractional cell position ([fx], [fy]), bilinear between the four cells around it. */
    private fun sample(plane: FloatArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val x = fx.coerceIn(0f, w - 1f)
        val y = fy.coerceIn(0f, h - 1f)
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val tx = x - x0
        val ty = y - y0
        val top = plane[y0 * w + x0] * (1f - tx) + plane[y0 * w + x1] * tx
        val bottom = plane[y1 * w + x0] * (1f - tx) + plane[y1 * w + x1] * tx
        return top * (1f - ty) + bottom * ty
    }

    private fun pushPull(colour: Array<FloatArray>, weight: FloatArray, w: Int, h: Int): Array<FloatArray> {
        if (w <= 1 && h <= 1) {
            // A single cell with no known pixel has nothing to offer; paper-white is the honest guess.
            if (weight[0] == 0f) for (c in colour) c[0] = WHITE
            return colour
        }
        val nw = (w + 1) / 2
        val nh = (h + 1) / 2
        val smallColour = Array(3) { FloatArray(nw * nh) }
        val smallWeight = FloatArray(nw * nh)
        for (y in 0 until nh) {
            for (x in 0 until nw) {
                var sum = 0f
                val total = FloatArray(3)
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val sx = 2 * x + dx
                        val sy = 2 * y + dy
                        if (sx >= w || sy >= h) continue
                        val wt = weight[sy * w + sx]
                        if (wt == 0f) continue
                        sum += wt
                        for (c in 0 until 3) total[c] += colour[c][sy * w + sx] * wt
                    }
                }
                if (sum > 0f) {
                    for (c in 0 until 3) smallColour[c][y * nw + x] = total[c] / sum
                    smallWeight[y * nw + x] = min(1f, sum / 4f * 2f).coerceAtLeast(MIN_WEIGHT)
                }
            }
        }
        val coarse = pushPull(smallColour, smallWeight, nw, nh)
        val out = Array(3) { colour[it].copyOf() }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val known = weight[y * w + x]
                if (known >= 1f) continue
                val cx = min(x / 2, nw - 1)
                val cy = min(y / 2, nh - 1)
                for (c in 0 until 3) {
                    out[c][y * w + x] = known * colour[c][y * w + x] + (1f - known) * coarse[c][cy * nw + cx]
                }
            }
        }
        return out
    }

    private const val WHITE = 255f
    private const val MIN_WEIGHT = 0.05f
}
