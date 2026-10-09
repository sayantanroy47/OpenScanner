// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.feature.camera.contract.ScanIntents
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Turns a finished export into the answer the caller reads (M1 1.13-05).
 *
 * Three ways back, because three kinds of caller exist:
 *
 * - a caller that named an **output** URI gets the bytes written there, and nothing else is shared: it chose where the scan
 *   goes, and a second copy under a different URI would be a leak it did not ask for;
 * - a caller of `ACTION_IMAGE_CAPTURE` that named none gets what the platform camera gives, a small thumbnail in `data`;
 * - everyone else gets a `content://` URI on the export, with a read grant on this one result and on nothing else.
 */
class ScanResultDelivery(private val context: Context) {
    /**
     * The result intent for [artifact].
     *
     * @throws java.io.IOException when the caller's output URI cannot be written.
     */
    fun deliver(
        request: ScanIntentRequest,
        artifact: ExportArtifact,
        pages: Int,
        documentId: String?,
    ): Intent {
        val file = File(artifact.path)
        val result = Intent()
            .putExtra(ScanIntents.EXTRA_PAGES, pages)
            .putExtra(ScanIntents.EXTRA_SIZE_BYTES, file.length())
            .putExtra(ScanIntents.EXTRA_MIME_TYPE, artifact.mimeType)
        documentId?.let { result.putExtra(ScanIntents.EXTRA_DOCUMENT, it) }

        val output = request.output
        return when {
            output != null -> {
                copyTo(file, output)
                result.setDataAndType(output, artifact.mimeType)
            }

            request.kind == ScanIntentRequest.Kind.IMAGE_CAPTURE -> {
                result.putExtra("data", thumbnailOf(file))
            }

            else -> {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                result.setDataAndType(uri, artifact.mimeType)
                result.clipData = ClipData.newRawUri(artifact.displayName, uri)
                result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun copyTo(source: File, output: Uri) {
        val stream = context.contentResolver.openOutputStream(output, "wt")
            ?: throw java.io.IOException("the caller's output could not be opened")
        stream.use { out -> source.inputStream().use { it.copyTo(out) } }
    }

    /** A picture small enough to travel in an intent, which the system limits to about a megabyte. */
    private fun thumbnailOf(jpeg: File): android.graphics.Bitmap? {
        val bytes = jpeg.readBytes()
        val bitmap = UprightBitmap.decode(bytes, maxEdge = THUMBNAIL_EDGE) ?: return null
        val out = ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, out)
        bitmap.recycle()
        return BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
    }

    private companion object {
        const val THUMBNAIL_EDGE = 512
        const val THUMBNAIL_QUALITY = 85
    }
}
