// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.signature.InkExtraction
import app.openscanner.engine.signature.InkStroke
import app.openscanner.engine.signature.SignatureBitmap
import app.openscanner.engine.signature.StrokeRenderer
import app.openscanner.engine.signature.StrokeStyle
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File

/** What came out of a picture of a signature. */
sealed interface PictureSignature {
    /** The picture, cleaned: paper and ruled lines transparent, the ink kept in its colour, cut down to the ink. */
    data class Cleaned(val signature: SignatureBitmap) : PictureSignature

    /** The picture decoded, but it holds no ink to keep (a blank page, or only lines). */
    data object NoInk : PictureSignature

    /** The file is not a picture this device can read. */
    data object Unreadable : PictureSignature
}

/**
 * Turns what the person makes into a [SignatureBitmap] (M3 3.4, FR-SIG-001): a drawn stroke list, a photo, or a picture imported from
 * the gallery. Typed signatures are rendered by [SignatureImaging.typedSignature] on the screen, which already has the typeface.
 *
 * A picture is decoded upright and no larger than [MAX_PICTURE_EDGE_PX] (a phone photo is far more than a signature needs), then its
 * paper is taken away by [InkExtraction]. The work runs off the main thread.
 */
@Inject
class SignatureCapture(
    private val importer: ImageImporter,
    private val dispatchers: AppDispatchers,
) {
    /** The cleaned signature in a picture file. Never throws for a bad picture; a bad picture is [PictureSignature.Unreadable]. */
    suspend fun fromPicture(file: File): PictureSignature = withContext(dispatchers.default) {
        // A cancelled import is a cancelled signature, not an unreadable picture: the cancellation goes up to the caller.
        val imported = try {
            importer.import(file, MAX_PICTURE_EDGE_PX)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            null
        } ?: return@withContext PictureSignature.Unreadable
        // A phone photo carries its rotation in an EXIF tag that BitmapFactory ignores, so the picture is turned upright here.
        val bitmap = UprightBitmap.decode(imported.jpeg, MAX_PICTURE_EDGE_PX)
            ?: return@withContext PictureSignature.Unreadable
        val picture = try {
            SignatureImaging.fromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
        val cleaned = InkExtraction.extractAndCrop(picture)
        if (cleaned == null) PictureSignature.NoInk else PictureSignature.Cleaned(cleaned)
    }

    /** The drawn strokes as a signature in [colour], cut down to the ink, or null when nothing was drawn. */
    suspend fun fromStrokes(strokes: List<InkStroke>, colour: Int = StrokeStyle.DEFAULT_INK): SignatureBitmap? =
        withContext(dispatchers.default) {
            StrokeRenderer.render(strokes, StrokeStyle(colour = colour), scale = DRAWN_SCALE)
        }

    companion object {
        /** The longest side a picture is decoded to. A signature is a few hundred pixels; the rest is paper. */
        const val MAX_PICTURE_EDGE_PX: Int = 1600

        /** A drawn signature is rendered at this scale, so it prints crisp at its default width (A12c-030). */
        const val DRAWN_SCALE: Float = 3f
    }
}
