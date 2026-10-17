// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.openscanner.engine.pdf.annot.PdfImage
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Reads a picture chosen from the photo picker into the form an image stamp keeps (M3 3.3, FR-ANN-004): a JPEG no wider or taller
 * than [MAX_EDGE] pixels, with its aspect ratio. The picture is kept small so that a history of changes that holds it stays a
 * few hundred kilobytes a step, not the size of the photograph.
 *
 * Returns null when the content cannot be opened or decoded. Blocking: call it off the main thread.
 */
internal fun decodePicture(resolver: ContentResolver, uri: Uri): PdfImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSizeFor(max(bounds.outWidth, bounds.outHeight))
    }
    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    try {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return null
        return PdfImage(out.toByteArray(), bitmap.width.toFloat() / bitmap.height.toFloat())
    } finally {
        bitmap.recycle()
    }
}

/**
 * The smallest power of two by which a picture [longestEdge] pixels long can be divided so that its longest edge is at most
 * [MAX_EDGE] pixels: decoding at this sample size costs far less memory than decoding the photograph whole.
 */
internal fun sampleSizeFor(longestEdge: Int): Int {
    var sample = 1
    while (longestEdge / sample > MAX_EDGE) sample *= 2
    return sample
}

/** The longest edge a placed picture is kept at, in pixels. */
internal const val MAX_EDGE: Int = 2048

private const val JPEG_QUALITY: Int = 90
