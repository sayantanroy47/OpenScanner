// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * How a page's samples are packed in the file. The values are the TIFF 6.0 `Compression` tag (FR-CNV-013).
 *
 * [CCITT_G4] is CCITT Group 4 (ITU-T T.6), which is for bilevel pages only. [LZW] is the TIFF variant with the early code
 * change. [NONE] writes the samples as they are.
 */
enum class TiffCompression(internal val tag: Int) {
    NONE(1),
    LZW(5),
    CCITT_G4(4),
}

/** A page to write into a TIFF, with the resolution it was drawn at, in dots per inch. */
sealed interface TiffPage {
    val width: Int
    val height: Int
    val dpi: Int
}

/**
 * A bilevel page: one bit a pixel, rows of `(width + 7) / 8` bytes with the most significant bit first. A 1 is white and a 0
 * is black, which is the TIFF `BlackIsZero` convention, so the bits are written as they are.
 */
class TiffBilevelPage(
    override val width: Int,
    override val height: Int,
    override val dpi: Int,
    val bits: ByteArray,
) : TiffPage {
    init {
        require(width > 0 && height > 0) { "a page must have positive dimensions, got ${width}x$height" }
        require(dpi > 0) { "the resolution must be positive, got $dpi" }
        val stride = (width + 7) / 8
        require(bits.size == stride * height) { "expected ${stride * height} bytes for ${width}x$height bits, got ${bits.size}" }
    }

    internal val stride: Int get() = (width + 7) / 8

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TiffBilevelPage) return false
        return width == other.width && height == other.height && dpi == other.dpi && bits.contentEquals(other.bits)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + dpi
        return 31 * result + bits.contentHashCode()
    }
}

/** A colour page: three bytes a pixel (red, green, blue), row by row from the top, written as `RGB` samples. */
class TiffRgbPage(
    override val width: Int,
    override val height: Int,
    override val dpi: Int,
    val rgb: ByteArray,
) : TiffPage {
    init {
        require(width > 0 && height > 0) { "a page must have positive dimensions, got ${width}x$height" }
        require(dpi > 0) { "the resolution must be positive, got $dpi" }
        require(rgb.size == width * height * CHANNELS) {
            "expected ${width * height * CHANNELS} bytes for ${width}x$height RGB, got ${rgb.size}"
        }
    }

    internal val stride: Int get() = width * CHANNELS

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TiffRgbPage) return false
        return width == other.width && height == other.height && dpi == other.dpi && rgb.contentEquals(other.rgb)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + dpi
        return 31 * result + rgb.contentHashCode()
    }

    companion object {
        const val CHANNELS = 3
    }
}
