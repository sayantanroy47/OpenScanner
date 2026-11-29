// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.core.graphics.createBitmap
import app.openscanner.core.common.UprightBitmap
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max

/**
 * Reads a picture the person chose for an image watermark (FR-PDF-013) as a JPEG with its pixel size. The picture is decoded at a size
 * that keeps its longer edge within [MAX_EDGE_PX], so a camera photo does not fill memory, then flattened onto white (a transparent
 * area would otherwise turn black in a JPEG) and encoded at [JPEG_QUALITY].
 */
object WatermarkImages {
    const val MAX_EDGE_PX = 2000
    private const val JPEG_QUALITY = 90

    /**
     * The power-of-two sample size that brings a [width] by [height] picture's longer edge to no more than [maxEdge] pixels, or 1 when
     * it is already that small.
     */
    fun sampleSizeFor(width: Int, height: Int, maxEdge: Int): Int {
        require(maxEdge > 0) { "a size limit is positive" }
        var sample = 1
        val longer = max(width, height)
        while (longer / sample > maxEdge) sample *= 2
        return sample
    }

    /**
     * The bytes of the picture at [uri], or null when they cannot be read: the file may have gone, or the app may no longer be
     * allowed to open it. That is a picture that cannot be used, not a crash.
     */
    private fun readBytes(context: Context, uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (error: IOException) {
        null
    } catch (error: SecurityException) {
        null
    }

    /** The picture at [uri] as a JPEG with its pixel size, or null when it cannot be read as an image. */
    fun load(context: Context, uri: Uri): WatermarkImageSource? {
        // The bytes are read once: a camera photo carries its rotation in an EXIF tag, which only UprightBitmap reads, so the
        // picture is turned upright from them. A picture that is not a camera photo has no tag and decodes as it is stored.
        val bytes = readBytes(context, uri) ?: return null
        val decoded = UprightBitmap.decode(bytes, MAX_EDGE_PX) ?: return null
        val flat = createBitmap(decoded.width, decoded.height)
        Canvas(flat).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(decoded, 0f, 0f, null)
        }
        val width = flat.width
        val height = flat.height
        decoded.recycle()
        val out = ByteArrayOutputStream()
        val encoded = flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        flat.recycle()
        return if (encoded) WatermarkImageSource(out.toByteArray(), width, height) else null
    }
}
