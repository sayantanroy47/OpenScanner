// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.filters

import android.graphics.Bitmap

/**
 * The page filters, applied to a bitmap in place (M1 plan 1.6-01).
 *
 * Every function edits [Bitmap] directly, so the caller decides whether that is a copy it made or the original it is
 * about to discard. The bitmap must be mutable `ARGB_8888`; anything else fails with a message that names what was
 * wrong, because a filter that silently did nothing would look exactly like a filter that worked on a flat page.
 */
object NativeFilters {
    init {
        System.loadLibrary("os_filters")
    }

    /** Luminance only: every channel becomes the pixel's brightness. */
    fun gray(bitmap: Bitmap) = apply(bitmap, OP_GRAY)

    /** Scales each channel so the colour of the paper becomes white; [strength] 0 leaves it, 1 fully corrects. */
    fun whiteBalance(bitmap: Bitmap, strength: Float = 1f) = apply(bitmap, OP_WHITE_BALANCE, strength.coerceIn(0f, 1f))

    /**
     * Divides out uneven lighting, so a page lit from one side stops being darker on that side. A clearly coloured
     * area (a red cover) is print, not shade, and is not lifted (SH2). [afterRelight]: the page was already relit by
     * the shadow model ([relight]), and no pixel is lifted above the paper, which next to a large dark block would
     * otherwise make a bright rim (SH1).
     */
    fun removeShadows(bitmap: Bitmap, strength: Float = 1f, afterRelight: Boolean = false) =
        apply(bitmap, if (afterRelight) OP_SHADOWS_AFTER_RELIGHT else OP_SHADOWS, strength.coerceIn(0f, 1f))

    /**
     * Stretches the levels so paper becomes paper-white while ink stays ink. A page whose paper is a strong colour (a
     * red or purple cover) is not stretched, and clearly coloured areas are stretched without the ink gamma, so colours
     * keep their hue and tone (SH2).
     */
    fun whiten(bitmap: Bitmap, strength: Float = 1f) = apply(bitmap, OP_WHITEN, strength.coerceIn(0f, 1f))

    /** Adds back [amount] of the detail a blur of [radius] pixels removes. */
    fun unsharp(bitmap: Bitmap, amount: Float, radius: Int = 2) = apply(bitmap, OP_UNSHARP, amount, radius.toFloat())

    /**
     * True black and white, measured against the page's own lighting: a pixel is ink when it is clearly darker than the
     * paper under the same light, or a little darker than its [window] of neighbours. Following the lighting keeps the
     * dark corner of a shadowed page readable, and measuring against the paper rather than a local mean keeps thin print.
     */
    fun binarize(bitmap: Bitmap, window: Int) = apply(bitmap, OP_BINARIZE, window.toFloat())

    /**
     * Black and white for a page's picture (the B&W look): each pixel is placed between the ink around it and the paper under the
     * same light and put through a steep curve, so print comes out black on white with soft, anti-aliased edges. Small or soft print
     * keeps its letter shapes, where [binarize]'s hard threshold at the page's own resolution filled its counters (R4 F1: OCR word
     * recall on DocUNet photos 0.744 hard). The hard [binarize] stays for one-bit exports.
     */
    fun binarizeSoft(bitmap: Bitmap, window: Int) = apply(bitmap, OP_BINARIZE_SOFT, window.toFloat())

    /** Colour intensity: 0 is grey, 1 leaves the picture, above 1 is more vivid. */
    fun saturate(bitmap: Bitmap, factor: Float) = apply(bitmap, OP_SATURATE, factor)

    /**
     * The shadow model's input (SH1): the page squashed to [size] x [size], each cell the mean of every pixel it covers, as three
     * planes R, G, B of 0-1 floats.
     */
    fun lightingInput(bitmap: Bitmap, size: Int): FloatArray {
        checkBitmap(bitmap)
        require(size in MIN_LIGHTING_SIZE..MAX_LIGHTING_SIZE) { "A lighting square of $size is out of range" }
        val map = FloatArray(PLANES * size * size)
        val status = nativeLighting(bitmap, OP_LIGHTING_INPUT, map, size, 0f)
        check(status == 0) { "Native lighting input failed with status $status" }
        return map
    }

    /**
     * Lifts the page by the shadow model's lighting [map] ([size] x [size], R G B planes, 1 = the best-lit paper; their
     * luminance is used), drawn up to the page's size bilinearly. [strength] 0 leaves the page, 1 lifts fully; the lift is at
     * most 4x, and a value that is not a number counts as fully lit. Luminance takes the full lift; colour is lifted no further
     * than the classic pass could and only from a smoothed colour, a nearly grey lifted pixel takes the evenly lit paper's
     * colour, and lifted noise below 1.5 levels is dropped, so a shadow's tint and the camera's noise do not become patches.
     */
    fun relight(bitmap: Bitmap, map: FloatArray, size: Int, strength: Float = 1f) {
        checkBitmap(bitmap)
        require(size in MIN_LIGHTING_SIZE..MAX_LIGHTING_SIZE) { "A lighting square of $size is out of range" }
        require(map.size == PLANES * size * size) {
            "A $size x $size lighting map has ${PLANES * size * size} values, got ${map.size}"
        }
        val status = nativeLighting(bitmap, OP_RELIGHT, map, size, strength.coerceIn(0f, 1f))
        check(status == 0) { "Native relight failed with status $status" }
    }

    /** The neighbourhood [binarize] compares against on a picture of this size: about a thirtieth of the shorter side, and odd. */
    fun windowFor(width: Int, height: Int): Int = (minOf(width, height) / WINDOW_DIVISOR).coerceAtLeast(MIN_WINDOW) or 1

    private fun apply(bitmap: Bitmap, op: Int, a: Float = 0f, b: Float = 0f) {
        checkBitmap(bitmap)
        val status = nativeApply(bitmap, op, a, b)
        check(status == 0) { "Native filter $op failed with status $status" }
    }

    private fun checkBitmap(bitmap: Bitmap) {
        require(bitmap.isMutable) { "A filter edits the bitmap in place, so it must be mutable" }
        require(bitmap.config == Bitmap.Config.ARGB_8888) { "Filters work on ARGB_8888, got ${bitmap.config}" }
    }

    @JvmStatic
    private external fun nativeApply(bitmap: Bitmap, op: Int, a: Float, b: Float): Int

    @JvmStatic
    private external fun nativeLighting(bitmap: Bitmap, op: Int, map: FloatArray, size: Int, strength: Float): Int

    private const val OP_GRAY = 0
    private const val OP_WHITE_BALANCE = 1
    private const val OP_SHADOWS = 2
    private const val OP_WHITEN = 3
    private const val OP_UNSHARP = 4
    private const val OP_BINARIZE = 5
    private const val OP_SATURATE = 6
    private const val OP_SHADOWS_AFTER_RELIGHT = 7
    private const val OP_BINARIZE_SOFT = 8
    private const val WINDOW_DIVISOR = 30
    private const val MIN_WINDOW = 15
    private const val OP_LIGHTING_INPUT = 0
    private const val OP_RELIGHT = 1
    private const val PLANES = 3
    private const val MIN_LIGHTING_SIZE = 2
    private const val MAX_LIGHTING_SIZE = 2048
}
