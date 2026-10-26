// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A picture placed in the text: the bitmap, and the size it is drawn at on the page. It is a [Drawable] because the text stack draws
 * images through `ImageSpan`; a picture with no bitmap (one that could not be read) takes no room and draws nothing.
 */
class FlowPicture internal constructor(
    private val bitmap: Bitmap?,
    widthPt: Int,
    heightPt: Int,
) : Drawable() {
    init {
        setBounds(0, 0, widthPt, heightPt)
    }

    override fun draw(canvas: Canvas) {
        val picture = bitmap ?: return
        canvas.drawBitmap(picture, null, bounds, null)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = bounds.width()

    override fun getIntrinsicHeight(): Int = bounds.height()

    /** True for the placeholder of a picture that is not there, which a text leaves out rather than places. */
    internal val isMissing: Boolean get() = bitmap == null

    companion object {
        /** A picture that is not there: no room, nothing drawn. */
        fun missing(): FlowPicture = FlowPicture(null, 0, 0)
    }
}

/** Looks a picture up by the `src` a document gives it. Null when the document has no such picture. */
fun interface PictureLookup {
    fun picture(src: String): FlowPicture?

    companion object {
        /** A lookup that knows no pictures: every image is missing. */
        val NONE: PictureLookup = PictureLookup { null }
    }
}

private val DATA_URI = Regex("""(?is)\s*data:image/[A-Za-z0-9.+-]+;base64,([A-Za-z0-9+/=\s]+)\s*""")

/**
 * The picture an inline `data:image/...;base64,` address carries, fitted as [decodePicture] fits it. Null for any other address, and for
 * a data address whose bytes are not a picture. A document that holds its pictures inside itself needs nothing else to show them.
 */
fun pictureFromDataUri(src: String, maxWidthPt: Int, maxHeightPt: Int): FlowPicture? {
    val match = DATA_URI.matchEntire(src) ?: return null
    val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(match.groupValues[1]) }.getOrNull() ?: return null
    return decodePicture(bytes, maxWidthPt, maxHeightPt)
}

/**
 * Decodes [bytes] into a picture that fits inside [maxWidthPt] by [maxHeightPt] points, keeping its shape. The bitmap is sampled down
 * as it is decoded, so a large photograph never occupies its full size in memory. Null when the bytes are not a picture.
 */
fun decodePicture(bytes: ByteArray, maxWidthPt: Int, maxHeightPt: Int): FlowPicture? {
    if (maxWidthPt <= 0 || maxHeightPt <= 0 || bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val sourceWidth = bounds.outWidth
    val sourceHeight = bounds.outHeight
    if (sourceWidth <= 0 || sourceHeight <= 0) return null

    // A picture is only ever made smaller: one that already fits keeps its pixel size, as a page would show it.
    val scale = min(1f, min(maxWidthPt.toFloat() / sourceWidth, maxHeightPt.toFloat() / sourceHeight))
    val fittedWidth = sourceWidth * scale
    val fittedHeight = sourceHeight * scale

    // Decode at a size that is still at least the fitted size in both directions, so the picture is sharp when printed. The
    // test is against the fitted height as well as the width: a wide, short picture was once decoded at its full width.
    var sample = 1
    while (sourceWidth / (sample * 2f) >= fittedWidth && sourceHeight / (sample * 2f) >= fittedHeight) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null

    val width = max(1, fittedWidth.roundToInt())
    val height = max(1, fittedHeight.roundToInt())
    return FlowPicture(bitmap, width, height)
}
