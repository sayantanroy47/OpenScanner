// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The thresholds of [InkExtraction]. Levels are on the paper-normalised scale: 255 is paper as bright as its own surroundings,
 * and lower is darker.
 *
 * @property paperLevel normalised levels at or above this are paper and become fully transparent.
 * @property solidInkLevel normalised levels at or below this are solid ink and become fully opaque.
 * @property lineSeedAlpha pixels with at least this alpha count as ink when ruled lines are looked for.
 * @property minRunFraction a dark run this fraction of the picture's width (or height, for vertical rules) or longer is a candidate
 *   ruled line. Signatures are much shorter than a rule, so a stroke does not reach it.
 */
data class InkOptions(
    val paperLevel: Int = 225,
    val solidInkLevel: Int = 90,
    val lineSeedAlpha: Int = 40,
    val minRunFraction: Float = 0.12f,
) {
    init {
        require(solidInkLevel in 0 until paperLevel && paperLevel <= 255) { "Need 0 <= solidInkLevel < paperLevel <= 255" }
        require(lineSeedAlpha in 1..255) { "A line seed alpha is 1 to 255" }
        require(minRunFraction in 0.02f..1f) { "A run fraction is 0.02 to 1" }
    }
}

/**
 * Turns a photograph of a signature (or of paper with a signature on it) into ink on transparency (M3 3.4, FR-SIG-001: "paper
 * becomes transparent, ruled lines are removed, the ink keeps its colour").
 *
 * The steps are plain arithmetic over pixels, so the same code cleans a camera photo, an imported picture and a drawing:
 *
 * 1. **Paper estimate.** The picture is split into blocks; each block's brightest pixel stands for the paper in it, and a pixel's
 *    estimate is the darkest of its own block and the blocks next to it. A ruled line is darker than the paper next to it, so it
 *    never becomes the paper estimate, and the estimate follows shadows and uneven light across the page.
 * 2. **Normalise.** Each pixel is scaled by its paper estimate, so paper is near 255 wherever it is, and the ink is darker by a
 *    margin that does not depend on the lighting.
 * 3. **Coverage.** Between [InkOptions.paperLevel] and [InkOptions.solidInkLevel] the alpha ramps from 0 to 255, so the edges of
 *    the ink stay soft.
 * 4. **Ruled lines.** A run of ink-like pixels that is long compared with the picture and only a few pixels thick is a ruled
 *    line. Its pixels, and the light pixels touching them, are made transparent. Where a stroke crosses the line the stroke is
 *    thick across the line, so those pixels are not a rule and the stroke stays whole.
 * 5. **Colour.** Each kept pixel is un-lit by its paper estimate, so a blue pen stays blue on yellowed paper.
 */
object InkExtraction {
    /** The smallest block the paper estimate is taken over, in pixels. */
    private const val MIN_BLOCK_PX = 8

    /** The shortest rule ever recognised, in pixels, whatever the picture's size. */
    private const val MIN_RUN_PX = 12

    /** Light pixels within this alpha of a line are dropped with it, so the line leaves no grey halo. */
    private const val HALO_ALPHA = 150

    /** The alpha of a pixel that is solid ink, not an edge. */
    private const val SOLID_ALPHA = 255

    /** A horizontal run is an underline of the ink when ink lies within this many rule thicknesses above it (R11a-007). */
    private const val UNDERLINE_WINDOW_STROKES = 3

    /** An underline may run past the ink's own width by this much: at least 8 px, or an eighth of the ink's width. */
    private const val MIN_UNDERLINE_MARGIN_PX = 8
    private const val UNDERLINE_MARGIN_DIVISOR = 8

    fun extract(source: SignatureBitmap, options: InkOptions = InkOptions()): SignatureBitmap {
        val width = source.width
        val height = source.height
        val count = width * height
        // The per-pixel planes are bytes: luma, paper and alpha are all 0 to 255 (the luma weights sum to 256), so a byte holds each
        // exactly. A picture's planes then cost a quarter of the ints they were, which keeps cleaning well under the old peak (X3-021).
        val luma = ByteArray(count)
        for (i in 0 until count) {
            val argb = source.argb[i]
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            luma[i] = ((r * LUMA_R + g * LUMA_G + b * LUMA_B) shr LUMA_SHIFT).toByte()
        }
        val paper = paperEstimate(luma, width, height)

        val alpha = ByteArray(count)
        val range = options.paperLevel - options.solidInkLevel
        for (i in 0 until count) {
            val normalised = min(255, luma.at(i) * 255 / max(paper.at(i), 1))
            alpha[i] = ((options.paperLevel - normalised) * 255 / range).coerceIn(0, 255).toByte()
        }

        val removed = rulesOf(alpha, width, height, options)
        val out = IntArray(count)
        var solidRed = 0L
        var solidGreen = 0L
        var solidBlue = 0L
        var solidCount = 0L
        for (i in 0 until count) {
            if (removed[i]) continue
            val a = alpha.at(i)
            if (a == 0) continue
            val argb = source.argb[i]
            val p = max(paper.at(i), 1)
            val red = min(255, ((argb shr 16) and 0xFF) * 255 / p)
            val green = min(255, ((argb shr 8) and 0xFF) * 255 / p)
            val blue = min(255, (argb and 0xFF) * 255 / p)
            out[i] = SignatureBitmap.argb(a, red, green, blue)
            if (a == SOLID_ALPHA) {
                solidRed += red
                solidGreen += green
                solidBlue += blue
                solidCount++
            }
        }
        // A partly covered edge pixel is paper mixed into the ink, and its own colour is paper-light: drawn at its alpha it reads as a
        // pale rim around the ink (X3-020). It takes the ink's colour instead, the mean of the solid pixels. Measured on coloured-paper
        // fixtures on the device pass.
        if (solidCount > 0L) {
            val inkRed = (solidRed / solidCount).toInt()
            val inkGreen = (solidGreen / solidCount).toInt()
            val inkBlue = (solidBlue / solidCount).toInt()
            for (i in 0 until count) {
                val a = alpha.at(i)
                if (removed[i] || a == 0 || a == SOLID_ALPHA) continue
                out[i] = SignatureBitmap.argb(a, inkRed, inkGreen, inkBlue)
            }
        }
        return SignatureBitmap(width, height, out)
    }

    /** [extract], then the picture cut down to its ink. Null when the picture holds no ink at all. */
    fun extractAndCrop(
        source: SignatureBitmap,
        options: InkOptions = InkOptions(),
        marginPx: Int = SignatureBitmap.DEFAULT_MARGIN_PX,
    ): SignatureBitmap? = extract(source, options).cropToInk(marginPx = marginPx)

    /**
     * The paper's brightness at every pixel: the brightest value of each block, and for a pixel the darkest of its block and the
     * blocks around it. The block size follows the picture, so the estimate reaches across a ruled line (a few pixels thick) and
     * across a handwritten word.
     */
    private fun paperEstimate(luma: ByteArray, width: Int, height: Int): ByteArray {
        val block = max(MIN_BLOCK_PX, min(width, height) / BLOCKS_ACROSS)
        val columns = ceil(width.toDouble() / block).toInt()
        val rows = ceil(height.toDouble() / block).toInt()
        val maxima = IntArray(columns * rows)
        for (y in 0 until height) {
            val row = y * width
            val blockRow = (y / block) * columns
            for (x in 0 until width) {
                val cell = blockRow + x / block
                if (luma.at(row + x) > maxima[cell]) maxima[cell] = luma.at(row + x)
            }
        }
        // The darkest of the neighbouring blocks is taken, not the average: where a shadow ends sharply, the paper on the dark side
        // keeps its own (darker) estimate and is not read as ink against the bright side.
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            val by = y / block
            for (x in 0 until width) {
                val bx = x / block
                var darkest = Int.MAX_VALUE
                for (dy in -1..1) {
                    val ny = by + dy
                    if (ny < 0 || ny >= rows) continue
                    for (dx in -1..1) {
                        val nx = bx + dx
                        if (nx < 0 || nx >= columns) continue
                        darkest = min(darkest, maxima[ny * columns + nx])
                    }
                }
                out[y * width + x] = (if (darkest == Int.MAX_VALUE) 0 else darkest).toByte()
            }
        }
        return out
    }

    /** The pixels that belong to ruled lines: long, thin, dark runs, horizontal or vertical, and the light pixels beside them. */
    private fun rulesOf(alpha: ByteArray, width: Int, height: Int, options: InkOptions): BooleanArray {
        val seed = BooleanArray(width * height) { alpha.at(it) >= options.lineSeedAlpha }
        val minHorizontal = max(MIN_RUN_PX, (width * options.minRunFraction).toInt())
        val minVertical = max(MIN_RUN_PX, (height * options.minRunFraction).toInt())
        val maxThickness = max(MAX_RULE_THICKNESS_MIN, min(width, height) / MAX_RULE_THICKNESS_DIVISOR)

        val horizontal = BooleanArray(width * height)
        // Each horizontal run as (row, first column, column after the last), for the underline test below.
        val horizontalRuns = ArrayList<IntArray>()
        for (y in 0 until height) {
            var x = 0
            while (x < width) {
                if (!seed[y * width + x]) {
                    x++
                    continue
                }
                val start = x
                while (x < width && seed[y * width + x]) x++
                if (x - start >= minHorizontal) {
                    for (xi in start until x) horizontal[y * width + xi] = true
                    horizontalRuns += intArrayOf(y, start, x)
                }
            }
        }
        val vertical = BooleanArray(width * height)
        for (x in 0 until width) {
            var y = 0
            while (y < height) {
                if (!seed[y * width + x]) {
                    y++
                    continue
                }
                val start = y
                while (y < height && seed[y * width + x]) y++
                if (y - start >= minVertical) {
                    for (yi in start until y) vertical[yi * width + x] = true
                }
            }
        }

        // Each pixel's run across the picture is measured once for the whole picture, not walked again for every candidate pixel.
        val acrossVertically = runLengths(seed, width, height, vertical = true)
        val acrossHorizontally = runLengths(seed, width, height, vertical = false)
        // A horizontal candidate is a rule when it is thin across the picture; a vertical one when it is thin across.
        val thinHorizontal = BooleanArray(width * height) { horizontal[it] && acrossVertically[it].toInt() <= maxThickness }
        val thinVertical = BooleanArray(width * height) { vertical[it] && acrossHorizontally[it].toInt() <= maxThickness }
        // The signature's own ink is every seed pixel that is not a thin candidate. A thin horizontal run that the ink above it spans is an
        // underline, not a rule: it is kept. The ink's width is what the run is measured against, so a form's rule that runs far past the
        // signature is still removed.
        val ink = BooleanArray(width * height) { seed[it] && !thinHorizontal[it] && !thinVertical[it] }
        var inkLeft = width
        var inkRight = -1
        for (i in ink.indices) {
            if (!ink[i]) continue
            val x = i % width
            if (x < inkLeft) inkLeft = x
            if (x > inkRight) inkRight = x
        }
        val inkWidth = if (inkRight < 0) 0 else inkRight - inkLeft + 1
        val reach = inkWidth + max(MIN_UNDERLINE_MARGIN_PX, inkWidth / UNDERLINE_MARGIN_DIVISOR)
        val window = UNDERLINE_WINDOW_STROKES * maxThickness
        for (run in horizontalRuns) {
            val y = run[0]
            val start = run[1]
            val end = run[2]
            if (end - start > reach) continue
            if (!inkAbove(ink, width, y, start, end, window)) continue
            for (x in start until end) thinHorizontal[y * width + x] = false
        }
        val rule = BooleanArray(width * height) { thinHorizontal[it] || thinVertical[it] }
        // The light pixels next to a rule go with it, so the rule leaves no grey edge behind.
        val halo = rule.copyOf()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                if (!rule[i]) continue
                for ((dx, dy) in NEIGHBOURS) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue
                    if (alpha.at(ny * width + nx) < HALO_ALPHA) halo[ny * width + nx] = true
                }
            }
        }
        return halo
    }

    /** True when an ink pixel lies in the [window] rows above the run on row [y] that spans columns [start] until [end]. */
    private fun inkAbove(ink: BooleanArray, width: Int, y: Int, start: Int, end: Int, window: Int): Boolean {
        for (row in max(0, y - window) until y) {
            for (x in start until end) if (ink[row * width + x]) return true
        }
        return false
    }

    /**
     * For every seed pixel, the length of the seed run through it across the picture (vertically or horizontally), the pixel
     * itself included. Each run is walked once, so the whole picture costs one pass rather than a walk per pixel.
     */
    private fun runLengths(seed: BooleanArray, width: Int, height: Int, vertical: Boolean): ShortArray {
        // A run is only compared with a thickness of a few pixels, so a length is kept to a short and saturates there, which is exact
        // for that comparison and needs half the memory of an int (X3-021).
        val lengths = ShortArray(width * height)
        if (vertical) {
            for (x in 0 until width) {
                var y = 0
                while (y < height) {
                    if (!seed[y * width + x]) {
                        y++
                        continue
                    }
                    val start = y
                    while (y < height && seed[y * width + x]) y++
                    for (yi in start until y) lengths[yi * width + x] = saturated(y - start)
                }
            }
        } else {
            for (y in 0 until height) {
                var x = 0
                while (x < width) {
                    if (!seed[y * width + x]) {
                        x++
                        continue
                    }
                    val start = x
                    while (x < width && seed[y * width + x]) x++
                    for (xi in start until x) lengths[y * width + xi] = saturated(x - start)
                }
            }
        }
        return lengths
    }

    private val NEIGHBOURS = arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    /** A plane value at [index], as 0 to 255 (a byte is signed in Kotlin). */
    private fun ByteArray.at(index: Int): Int = this[index].toInt() and 0xFF

    /** A run length as a short, saturated at the largest short: no rule is thicker than that, so the comparison is unchanged. */
    private fun saturated(length: Int): Short = minOf(length, Short.MAX_VALUE.toInt()).toShort()

    private const val BLOCKS_ACROSS = 16
    private const val MAX_RULE_THICKNESS_MIN = 3
    private const val MAX_RULE_THICKNESS_DIVISOR = 60
    private const val LUMA_R = 77
    private const val LUMA_G = 150
    private const val LUMA_B = 29
    private const val LUMA_SHIFT = 8
}
