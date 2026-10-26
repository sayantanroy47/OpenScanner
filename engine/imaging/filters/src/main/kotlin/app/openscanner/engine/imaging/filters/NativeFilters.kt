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

    /** Divides out uneven lighting, so a page lit from one side stops being darker on that side. */
    fun removeShadows(bitmap: Bitmap, strength: Float = 1f) = apply(bitmap, OP_SHADOWS, strength.coerceIn(0f, 1f))

    /** Stretches the levels so paper becomes paper-white while ink stays ink. */
    fun whiten(bitmap: Bitmap, strength: Float = 1f) = apply(bitmap, OP_WHITEN, strength.coerceIn(0f, 1f))

    /** Adds back [amount] of the detail a blur of [radius] pixels removes. */
    fun unsharp(bitmap: Bitmap, amount: Float, radius: Int = 2) = apply(bitmap, OP_UNSHARP, amount, radius.toFloat())

    /**
     * True black and white, measured against the page's own lighting: a pixel is ink when it is clearly darker than the
     * paper under the same light, or a little darker than its [window] of neighbours. Following the lighting keeps the
     * dark corner of a shadowed page readable, and measuring against the paper rather than a local mean keeps thin print.
     */
    fun binarize(bitmap: Bitmap, window: Int) = apply(bitmap, OP_BINARIZE, window.toFloat())

    /** Colour intensity: 0 is grey, 1 leaves the picture, above 1 is more vivid. */
    fun saturate(bitmap: Bitmap, factor: Float) = apply(bitmap, OP_SATURATE, factor)

    /** The neighbourhood [binarize] compares against on a picture of this size: about a thirtieth of the shorter side, and odd. */
    fun windowFor(width: Int, height: Int): Int = (minOf(width, height) / WINDOW_DIVISOR).coerceAtLeast(MIN_WINDOW) or 1

    private fun apply(bitmap: Bitmap, op: Int, a: Float = 0f, b: Float = 0f) {
        require(bitmap.isMutable) { "A filter edits the bitmap in place, so it must be mutable" }
        require(bitmap.config == Bitmap.Config.ARGB_8888) { "Filters work on ARGB_8888, got ${bitmap.config}" }
        val status = nativeApply(bitmap, op, a, b)
        check(status == 0) { "Native filter $op failed with status $status" }
    }

    @JvmStatic
    private external fun nativeApply(bitmap: Bitmap, op: Int, a: Float, b: Float): Int

    private const val OP_GRAY = 0
    private const val OP_WHITE_BALANCE = 1
    private const val OP_SHADOWS = 2
    private const val OP_WHITEN = 3
    private const val OP_UNSHARP = 4
    private const val OP_BINARIZE = 5
    private const val OP_SATURATE = 6
    private const val WINDOW_DIVISOR = 30
    private const val MIN_WINDOW = 15
}
