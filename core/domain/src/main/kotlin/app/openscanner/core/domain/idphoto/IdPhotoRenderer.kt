// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** What goes behind the head. */
sealed interface BackgroundChoice {
    /** The picture is left as it was taken. */
    data object Keep : BackgroundChoice

    /** [rgb] (`0xRRGGBB`) replaces the wall. */
    data class Colour(val rgb: Int) : BackgroundChoice
}

/**
 * Making the picture a country asks for from a person's photograph (M1 1.20-02, FR-EDT-020): the crop cut out at exactly the
 * preset's size in pixels, with the background the preset names.
 */
object IdPhotoRenderer {
    /** The finished picture, or the reason the background could not be changed (the crop is still returned, unchanged). */
    class Result(
        val image: PixelImage,
        /** True when the background is the one that was asked for; false when it was kept as it was. */
        val backgroundReplaced: Boolean,
        /** Why the wall could not be replaced, when a replacement was asked for and did not happen. */
        val backgroundFailure: BackgroundReplacer.Failure? = null,
    )

    /**
     * Cuts [crop] out of [source] at [preset]'s exact size, then puts [background] behind the head.
     *
     * The part of the crop that lies outside the source is filled with the preset's own background colour, so a head near the
     * edge of the person's photograph gets a plain border and not a black one.
     */
    fun render(source: PixelImage, crop: CropRect, preset: IdPhotoPreset, background: BackgroundChoice): Result {
        val cut = resample(source, crop, preset.widthPx, preset.heightPx, preset.backgroundRgb)
        if (background is BackgroundChoice.Keep) return Result(cut, backgroundReplaced = false)
        val rgb = (background as BackgroundChoice.Colour).rgb
        return when (val replaced = BackgroundReplacer.replace(cut, rgb)) {
            is BackgroundReplacer.Result.Replaced -> {
                Result(replaced.image, backgroundReplaced = true)
            }

            is BackgroundReplacer.Result.Refused -> {
                Result(cut, backgroundReplaced = false, backgroundFailure = replaced.reason)
            }
        }
    }

    /**
     * [source] as the frame shows it for [background] (R11b-007): the picture at most [previewEdge] on its longest edge, with the wall
     * replaced when a colour is asked for. The frame draws this, so the person sees the background before Make. It is an approximation of
     * the made photo, which replaces the wall of the cut itself. Where the wall cannot be replaced, the picture is returned as it is, which is
     * what Make then produces too.
     */
    fun preview(source: PixelImage, background: BackgroundChoice, previewEdge: Int = PREVIEW_EDGE): PixelImage {
        val small = capLongEdge(source, previewEdge)
        if (background !is BackgroundChoice.Colour) return small
        return when (val replaced = BackgroundReplacer.replace(small, background.rgb)) {
            is BackgroundReplacer.Result.Replaced -> replaced.image
            is BackgroundReplacer.Result.Refused -> small
        }
    }

    /**
     * [picture] cut down by whole-block averaging until its longest edge is at most [maxEdge] (A12c-316). A picture within the limit is
     * returned as it is. The block is the smallest whole number that brings the edge within the limit, so the averaging stays exact, and
     * the picture the screen shows and the crop it cuts are both made from the copy this returns.
     */
    fun capLongEdge(picture: PixelImage, maxEdge: Int): PixelImage {
        val longest = max(picture.width, picture.height)
        if (longest <= maxEdge) return picture
        val block = (longest + maxEdge - 1) / maxEdge
        val outWidth = (picture.width + block - 1) / block
        val outHeight = (picture.height + block - 1) / block
        val out = PixelImage(outWidth, outHeight, ByteArray(outWidth * outHeight * PixelImage.CHANNELS))
        for (y in 0 until outHeight) {
            for (x in 0 until outWidth) {
                var red = 0
                var green = 0
                var blue = 0
                var count = 0
                for (sy in y * block until min(picture.height, (y + 1) * block)) {
                    for (sx in x * block until min(picture.width, (x + 1) * block)) {
                        red += picture.red(sx, sy)
                        green += picture.green(sx, sy)
                        blue += picture.blue(sx, sy)
                        count++
                    }
                }
                out.set(x, y, (red + count / 2) / count, (green + count / 2) / count, (blue + count / 2) / count)
            }
        }
        return out
    }

    /**
     * [crop] of [source] at [outWidth] x [outHeight], with [fill] outside the source. The filter is a separable Lanczos-3, the same
     * filter Pillow uses for LANCZOS: its support widens with the shrink, so a 4000-pixel photograph cut to 413 is anti-aliased
     * (a fine pattern the output cannot hold is removed, not folded into a false one), and a crop that is enlarged is interpolated
     * rather than blocked. The earlier average of at most six taps per axis aliased by 5 to 20 times the box average once the
     * shrink passed six, and enlarged with one nearest tap (A12c-312).
     */
    fun resample(source: PixelImage, crop: CropRect, outWidth: Int, outHeight: Int, fill: Int): PixelImage {
        val out = PixelImage(outWidth, outHeight, ByteArray(outWidth * outHeight * PixelImage.CHANNELS))
        val columns = LanczosTaps.of(crop.left, crop.width / outWidth, outWidth)
        val rows = LanczosTaps.of(crop.top, crop.height / outHeight, outHeight)
        val fillRgb = floatArrayOf(((fill shr 16) and 0xFF).toFloat(), ((fill shr 8) and 0xFF).toFloat(), (fill and 0xFF).toFloat())

        // The horizontal pass runs once per source row the vertical taps reach, then the vertical pass combines those rows.
        val firstRow = rows.first.min()
        val rowCount = rows.first.max() + rows.count - firstRow
        val stride = outWidth * PixelImage.CHANNELS
        val across = FloatArray(rowCount * stride)
        for (r in 0 until rowCount) {
            val sy = firstRow + r
            val base = r * stride
            if (sy < 0 || sy >= source.height) {
                // A row outside the source is the fill, whatever the filter's weights are.
                for (x in 0 until outWidth) {
                    for (c in 0 until PixelImage.CHANNELS) across[base + x * PixelImage.CHANNELS + c] = fillRgb[c]
                }
            } else {
                filterRowAcross(source, sy, columns, fillRgb, across, base)
            }
        }

        for (y in 0 until outHeight) {
            val firstTap = rows.first[y] - firstRow
            for (x in 0 until outWidth) {
                var red = 0f
                var green = 0f
                var blue = 0f
                for (t in 0 until rows.count) {
                    val w = rows.weights[y * rows.count + t]
                    val at = (firstTap + t) * stride + x * PixelImage.CHANNELS
                    red += w * across[at]
                    green += w * across[at + 1]
                    blue += w * across[at + 2]
                }
                out.set(
                    x,
                    y,
                    red.roundToInt().coerceIn(0, MAX_LEVEL),
                    green.roundToInt().coerceIn(0, MAX_LEVEL),
                    blue.roundToInt().coerceIn(0, MAX_LEVEL),
                )
            }
        }
        return out
    }

    /** Filters one source row across the output width into [across] at [base], the taps outside the source reading [fillRgb]. */
    private fun filterRowAcross(source: PixelImage, sy: Int, columns: LanczosTaps, fillRgb: FloatArray, across: FloatArray, base: Int) {
        val rgb = source.rgb
        val rowStart = sy * source.width
        for (x in 0 until columns.first.size) {
            var red = 0f
            var green = 0f
            var blue = 0f
            val firstTap = columns.first[x]
            for (t in 0 until columns.count) {
                val w = columns.weights[x * columns.count + t]
                val sx = firstTap + t
                if (sx < 0 || sx >= source.width) {
                    red += w * fillRgb[0]
                    green += w * fillRgb[1]
                    blue += w * fillRgb[2]
                } else {
                    val at = (rowStart + sx) * PixelImage.CHANNELS
                    red += w * (rgb[at].toInt() and 0xFF)
                    green += w * (rgb[at + 1].toInt() and 0xFF)
                    blue += w * (rgb[at + 2].toInt() and 0xFF)
                }
            }
            val o = base + x * PixelImage.CHANNELS
            across[o] = red
            across[o + 1] = green
            across[o + 2] = blue
        }
    }

    /**
     * The Lanczos-3 taps of one axis: for each output index, the first source index it reads and the [count] normalised weights that
     * follow. The support is three times the shrink (or three source pixels when the crop is enlarged), so a shrink low-passes first.
     */
    private class LanczosTaps(val first: IntArray, val count: Int, val weights: FloatArray) {
        companion object {
            fun of(origin: Float, step: Float, size: Int): LanczosTaps {
                val scale = max(1.0, step.toDouble())
                val support = LANCZOS_A * scale
                val count = ceil(2 * support).toInt() + 2
                val first = IntArray(size)
                val weights = FloatArray(size * count)
                val taps = DoubleArray(count)
                for (o in 0 until size) {
                    val centre = origin + (o + HALF) * step
                    val start = floor(centre - support + HALF).toInt()
                    var sum = 0.0
                    for (t in 0 until count) {
                        taps[t] = lanczos(((start + t) + HALF - centre) / scale)
                        sum += taps[t]
                    }
                    first[o] = start
                    for (t in 0 until count) weights[o * count + t] = (taps[t] / sum).toFloat()
                }
                return LanczosTaps(first, count, weights)
            }

            private fun lanczos(x: Double): Double {
                if (x <= -LANCZOS_A || x >= LANCZOS_A) return 0.0
                if (x == 0.0) return 1.0
                val px = PI * x
                val pxA = px / LANCZOS_A
                return (sin(px) / px) * (sin(pxA) / pxA)
            }
        }
    }

    private const val HALF = 0.5f
    private const val LANCZOS_A = 3.0
    private const val MAX_LEVEL = 255

    /** The longest edge of the picture the frame previews a background on: the screen's frame is about this wide, and a wall search on it is quick. */
    private const val PREVIEW_EDGE = 1024
}
