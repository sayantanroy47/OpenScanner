// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max

/** Makes the picture a placement is drawn in: the stored PNG, recoloured to the placement's ink (FR-SIG-003). Null when the PNG is unreadable. */
interface PictureRecolourer {
    fun recolour(png: ByteArray, rgb: Int): ByteArray?
}

/** The first page of a PDF as a JPEG, which becomes the document's cover after its pages were written over (FR-SIG-004). */
interface PdfCoverRenderer {
    /** A JPEG of page 0, or null when the page cannot be drawn. Throws when the file cannot be read at all. */
    suspend fun firstPage(file: File): ByteArray?
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class AndroidPictureRecolourer : PictureRecolourer {
    override fun recolour(png: ByteArray, rgb: Int): ByteArray? {
        val picture = SignatureImaging.decodePng(png) ?: return null
        return SignatureImaging.encodePng(picture.recoloured(rgb))
    }
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class AndroidPdfCoverRenderer(
    private val engine: PdfEngine,
    private val dispatchers: AppDispatchers,
) : PdfCoverRenderer {
    override suspend fun firstPage(file: File): ByteArray? = withContext(dispatchers.default) {
        val document = engine.open(PdfSource.FilePath(file))
        try {
            val page = document.pageSize(0)
            if (page.width <= 0f || page.height <= 0f) return@withContext null
            val scale = COVER_EDGE_PX / max(page.width, page.height)
            val width = ceil(page.width * scale).toInt().coerceAtLeast(1)
            val height = ceil(page.height * scale).toInt().coerceAtLeast(1)
            val tile = document.renderTile(
                TileRequest(page = 0, scale = scale, left = 0, top = 0, width = width, height = height),
            ) ?: return@withContext null
            val bitmap = createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(tile.rgba))
                val output = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, output)
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        } finally {
            document.close()
        }
    }

    private companion object {
        /** The cover's longest side in pixels: a library thumbnail, not a page to read. */
        const val COVER_EDGE_PX = 480f
        const val COVER_QUALITY = 85
    }
}
