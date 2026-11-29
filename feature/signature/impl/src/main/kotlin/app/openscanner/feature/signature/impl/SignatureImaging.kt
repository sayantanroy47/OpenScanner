// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openscanner.engine.signature.SignatureBitmap
import java.io.ByteArrayOutputStream

/**
 * The platform's side of a signature: the conversions between an Android bitmap and the engine's [SignatureBitmap], the PNG that is
 * sealed in the library, and the typed signature (M3 3.4, FR-SIG-001).
 *
 * The engine never sees an Android type. Everything here is a conversion at the edge, so a host test checks the engine and a device
 * test checks this.
 */
object SignatureImaging {
    /** The weight the typed signature is set in: a little heavier than the UI's regular, so a pen-like line survives a small size. */
    const val TYPED_WEIGHT: Int = 520

    /** The slant of a typed signature, as a skew of the glyphs: about 14 degrees, the slope of a quick hand. */
    const val TYPED_SKEW: Float = -0.25f

    /** The space around typed text, as a fraction of its size, so the slant and the descenders are not clipped. */
    private const val TYPED_PADDING = 0.4f

    /** The ARGB pixels of [bitmap], un-premultiplied, as the engine reads them. */
    fun fromBitmap(bitmap: Bitmap): SignatureBitmap {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return SignatureBitmap(width, height, pixels)
    }

    /** The picture as an ARGB bitmap, for drawing on the screen. */
    fun toBitmap(signature: SignatureBitmap): Bitmap =
        Bitmap.createBitmap(signature.argb, signature.width, signature.height, Bitmap.Config.ARGB_8888)

    /** The picture as a PNG, which keeps its transparency. This is what the library seals. */
    fun encodePng(signature: SignatureBitmap): ByteArray {
        val output = ByteArrayOutputStream()
        val bitmap = toBitmap(signature)
        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, output)
        } finally {
            bitmap.recycle()
        }
        return output.toByteArray()
    }

    /** The picture a PNG holds, or null when the bytes are not a picture this device can read. */
    fun decodePng(bytes: ByteArray): SignatureBitmap? {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return try {
            fromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The name [text] written in [typeface] and slanted, as ink in [colour] on transparency, cut down to its ink. Null when the text
     * is blank. [sizePx] is the height of the letters in pixels.
     */
    fun typedSignature(
        text: String,
        typeface: Typeface,
        colour: Int,
        sizePx: Float,
        skew: Float = TYPED_SKEW,
        framed: Boolean = false,
    ): SignatureBitmap? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = sizePx
            textSkewX = skew
            color = colour or OPAQUE
            setFontVariationSettings("'wght' $TYPED_WEIGHT")
        }
        val pad = sizePx * TYPED_PADDING
        val width = (paint.measureText(trimmed) + 2 * pad).toInt().coerceAtLeast(1)
        val height = (sizePx + 2 * pad).toInt().coerceAtLeast(1)
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            // The baseline sits where the letters' ink starts, leaving the padding above and below.
            canvas.drawText(trimmed, pad, pad + sizePx * BASELINE_FRACTION, paint)
            if (framed) {
                // A stamp is set in a frame: a rounded outline just inside the bitmap, in the same ink.
                val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = sizePx * FRAME_WIDTH_EM
                    color = colour or OPAQUE
                }
                val inset = frame.strokeWidth / 2f + 1f
                canvas.drawRoundRect(
                    inset,
                    inset,
                    width - inset,
                    height - inset,
                    sizePx * FRAME_RADIUS_EM,
                    sizePx * FRAME_RADIUS_EM,
                    frame,
                )
            }
            return fromBitmap(bitmap).cropToInk()
        } finally {
            bitmap.recycle()
        }
    }

    /** The frame of a stamp: its line is this much of the letters' size, and its corners are this round. */
    private const val FRAME_WIDTH_EM = 0.09f
    private const val FRAME_RADIUS_EM = 0.25f

    private const val PNG_QUALITY = 100
    private const val OPAQUE = 0xFF000000.toInt()

    /** Where the baseline sits in the letters' box, as a fraction of the size: the cap height is about 0.72 of it. */
    private const val BASELINE_FRACTION = 0.8f
}
