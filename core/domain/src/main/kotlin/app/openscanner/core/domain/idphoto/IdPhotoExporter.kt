// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.SizeOptimizer
import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage

/**
 * The file a portal takes: the photograph as a JPEG that is **no more than the preset's kilobytes** (M1 1.20-02).
 *
 * A passport portal rejects a photograph over a size (240 KB for a US application, 300 KB for some Indian ones), and rejects it
 * without saying what to change. The search is the app's own export optimiser ([SizeOptimizer], FR-PDF-005) with the one axis
 * that cannot move turned off: **the picture's size in pixels is the rule**, so only the JPEG's quality is lowered, from the
 * best down, until the file fits. When even the lowest quality does not fit (a photograph with a great deal of fine detail at a
 * tiny cap), the smallest file made is returned and [Exported.fits] says it is too big, so the screen can tell the person
 * instead of giving them a file the portal will refuse.
 */
class IdPhotoExporter(
    private val codec: PixelCodec,
    private val dispatchers: AppDispatchers,
) {
    class Exported(
        val jpeg: ByteArray,
        /** The JPEG quality that made it. */
        val quality: Int,
        /** True when the file is within the preset's limit (or the preset has none). */
        val fits: Boolean,
        /** True when the file is smaller than a preset that names a minimum allows. */
        val belowMinimum: Boolean,
    )

    /** [photo] as a JPEG for [preset], or null when it cannot be encoded at all. */
    suspend fun export(photo: PixelImage, preset: IdPhotoPreset): Exported? {
        val limit = preset.maxKb.toLong() * BYTES_PER_KB
        if (limit <= 0L) {
            val jpeg = encode(photo, TOP_QUALITY, preset) ?: return null
            return Exported(jpeg, TOP_QUALITY, fits = true, belowMinimum = jpeg.size < preset.minKb * BYTES_PER_KB)
        }
        val longEdge = maxOf(photo.width, photo.height)
        // The resolution axis is switched off by making its floor the picture's own size.
        val optimizer = SizeOptimizer(
            dispatchers,
            SizeOptimizer.Config(
                minimumQuality = MIN_QUALITY,
                qualityStep = STEP,
                minimumLongEdge = longEdge,
                maxAttempts = ATTEMPTS,
                safetyMargin = 1f,
            ),
        )
        val encoded = HashMap<Int, ByteArray>()
        val base = ExportSpec(ExportFormat.JPG, quality = TOP_QUALITY, maxLongEdgePx = longEdge)
        val outcome = optimizer.fit(base, limit) { spec ->
            val bytes = encode(photo, spec.quality, preset)
            if (bytes == null) {
                OsResult.failure(OsError.Failed("idphoto_encode"))
            } else {
                encoded[spec.quality] = bytes
                OsResult.success(bytes.size.toLong())
            }
        }
        return when (outcome) {
            is SizeOptimizer.FitOutcome.Fits -> finish(encoded, outcome.spec.quality, preset, fits = true)
            is SizeOptimizer.FitOutcome.ClosestAttempt -> finish(encoded, outcome.spec.quality, preset, fits = false)
            is SizeOptimizer.FitOutcome.Failed -> null
        }
    }

    /** [photo] at [quality], with the preset's dpi in its header so it prints at the true size; the size is measured with the header in. */
    private fun encode(photo: PixelImage, quality: Int, preset: IdPhotoPreset): ByteArray? =
        codec.encode(photo, quality)?.let { JpegDensity.withDpi(it, preset.dpi) }

    private fun finish(encoded: Map<Int, ByteArray>, quality: Int, preset: IdPhotoPreset, fits: Boolean): Exported? {
        val jpeg = encoded[quality] ?: return null
        return Exported(jpeg, quality, fits, belowMinimum = jpeg.size < preset.minKb * BYTES_PER_KB)
    }

    private companion object {
        const val TOP_QUALITY = 95
        const val MIN_QUALITY = 35
        const val STEP = 5
        const val ATTEMPTS = 16
        const val BYTES_PER_KB = 1024
    }
}
