// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import android.graphics.Bitmap
import androidx.core.graphics.scale
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.pipeline.ThumbnailWriter
import app.openscanner.core.model.Page
import app.openscanner.core.model.Quad
import java.io.ByteArrayOutputStream

/**
 * Makes the small JPEG every list, grid and tray shows (M1 1.4-15, 1.5-04).
 *
 * One implementation for every place a thumbnail is made, so a page looks the same in the camera tray as in the
 * library: same edge, same crop rule, same quality.
 */
object ThumbnailMaker {
    const val EDGE = 320
    private const val QUALITY = 80

    /**
     * [source] cropped to the bounding box of [quad] (the whole picture when null) and shrunk to [EDGE] on its long
     * side, as JPEG bytes; null if the platform could not encode it. A thumbnail shows the page, not the desk.
     */
    fun jpeg(source: Bitmap, quad: Quad?): ByteArray? = runCatching {
        val box = (quad ?: Quad.FULL).points
        val left = (box.minOf { it.x } * source.width).toInt().coerceIn(0, source.width - 1)
        val top = (box.minOf { it.y } * source.height).toInt().coerceIn(0, source.height - 1)
        val right = (box.maxOf { it.x } * source.width).toInt().coerceIn(left + 1, source.width)
        val bottom = (box.maxOf { it.y } * source.height).toInt().coerceIn(top + 1, source.height)
        val cropped = Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        val scale = EDGE.toFloat() / maxOf(cropped.width, cropped.height)
        val small = if (scale < 1f) {
            cropped.scale(
                (cropped.width * scale).toInt().coerceAtLeast(1),
                (cropped.height * scale).toInt().coerceAtLeast(1),
            )
        } else {
            cropped
        }
        try {
            ByteArrayOutputStream().use { out ->
                // A failed encode leaves nothing to show. An empty array stored as the thumbnail would be a page with no picture.
                if (!small.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) return@runCatching null
                out.toByteArray()
            }
        } finally {
            // The copies are made here, so they are freed here; the source is the caller's, and is not touched.
            if (small !== source) small.recycle()
            if (cropped !== source && cropped !== small) cropped.recycle()
        }
    }.getOrNull()
}

/** The pipeline's thumbnail step on a real device: decode the render upright, shrink it, store it. */
class PlatformThumbnailWriter(private val repository: DocumentRepository) : ThumbnailWriter {
    override suspend fun write(page: Page, sourcePath: String): String? {
        val bitmap = UprightBitmap.decodeFile(sourcePath, maxEdge = ThumbnailMaker.EDGE * 2) ?: return null
        return try {
            // A render is already cropped to the page; the original is not, so only the original uses the quad.
            val quad = page.recipe.quad.takeIf { sourcePath == page.originalPath }
            ThumbnailMaker.jpeg(bitmap, quad)?.let { repository.writeThumbnail(page.id, it) }
        } finally {
            bitmap.recycle()
        }
    }
}
