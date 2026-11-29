// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.core.graphics.createBitmap
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.pdf.annot.PdfImage
import java.io.ByteArrayOutputStream

/**
 * Reads a picture chosen from the photo picker into the form an image stamp keeps (M3 3.3, FR-ANN-004): a JPEG no wider or taller
 * than [MAX_EDGE] pixels, with its aspect ratio. The picture is kept small so that a history of changes that holds it stays a
 * few hundred kilobytes a step, not the size of the photograph.
 *
 * The picture is turned upright by the shared decoder, which reads the EXIF orientation: a portrait photograph is stored
 * landscape with a tag saying so, and is placed as the person saw it. Returns null when the content cannot be opened or decoded: a picker
 * URI can be revoked or unreadable, and that is said on screen rather than thrown out of the picker's callback. Blocking: call it off the
 * main thread.
 */
internal fun decodePicture(resolver: ContentResolver, uri: Uri): PdfImage? = try {
    decodeFlat(resolver, uri)
} catch (unreadable: Exception) {
    // A missing file, a revoked grant (SecurityException) or bytes that are not a picture.
    OsLog.w("AnnotatePictures", "a picture could not be read: ${unreadable.javaClass.simpleName}")
    null
}

private fun decodeFlat(resolver: ContentResolver, uri: Uri): PdfImage? {
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val picture = UprightBitmap.decode(bytes, maxEdge = MAX_EDGE) ?: return null
    try {
        if (picture.width <= 0 || picture.height <= 0) return null
        // A JPEG has no transparency, and a transparent pixel is stored black, so the picture is laid on white first: a signature
        // or a logo with a clear background keeps a white page instead of turning black.
        val flat = createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(flat).apply {
                drawColor(Color.WHITE)
                drawBitmap(picture, 0f, 0f, null)
            }
            val out = ByteArrayOutputStream()
            if (!flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return null
            return PdfImage(out.toByteArray(), flat.width.toFloat() / flat.height.toFloat())
        } finally {
            flat.recycle()
        }
    } finally {
        picture.recycle()
    }
}

/** The longest edge a placed picture is kept at, in pixels. */
internal const val MAX_EDGE: Int = 2048

private const val JPEG_QUALITY: Int = 90
