// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
     * [crop] of [source] at [outWidth] x [outHeight], each output pixel the average of the source pixels it covers (so that a
     * 4000-pixel photograph shrunk to 413 is smooth, not stippled), and [fill] outside the source.
     */
    fun resample(source: PixelImage, crop: CropRect, outWidth: Int, outHeight: Int, fill: Int): PixelImage {
        val out = PixelImage(outWidth, outHeight, ByteArray(outWidth * outHeight * PixelImage.CHANNELS))
        val stepX = crop.width / outWidth
        val stepY = crop.height / outHeight
        val taps = max(1, min(MAX_TAPS, ceil(max(stepX, stepY)).toInt()))
        val fillRed = (fill shr 16) and 0xFF
        val fillGreen = (fill shr 8) and 0xFF
        val fillBlue = fill and 0xFF
        for (y in 0 until outHeight) {
            for (x in 0 until outWidth) {
                var red = 0f
                var green = 0f
                var blue = 0f
                for (ty in 0 until taps) {
                    val sy = crop.top + (y + (ty + HALF) / taps) * stepY
                    for (tx in 0 until taps) {
                        val sx = crop.left + (x + (tx + HALF) / taps) * stepX
                        if (sx < 0f || sy < 0f || sx >= source.width || sy >= source.height) {
                            red += fillRed
                            green += fillGreen
                            blue += fillBlue
                        } else {
                            val at = (sy.toInt() * source.width + sx.toInt()) * PixelImage.CHANNELS
                            red += (source.rgb[at].toInt() and 0xFF)
                            green += (source.rgb[at + 1].toInt() and 0xFF)
                            blue += (source.rgb[at + 2].toInt() and 0xFF)
                        }
                    }
                }
                val n = (taps * taps).toFloat()
                out.set(x, y, (red / n).roundToInt(), (green / n).roundToInt(), (blue / n).roundToInt())
            }
        }
        return out
    }

    private const val MAX_TAPS = 6
    private const val HALF = 0.5f
}
