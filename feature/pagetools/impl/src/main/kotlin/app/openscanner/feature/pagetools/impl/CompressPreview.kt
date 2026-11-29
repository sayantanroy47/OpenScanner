// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * The picture of the first page at a compression setting, for the before and after on Make smaller (R.14a).
 *
 * The library's page picture is drawn at the chosen setting: scaled to the setting's resolution (see [CompressPreviewScale]), toned to its
 * colour mode, and encoded as a JPEG at its quality, then the screen decodes what this wrote. It shows how the setting softens and tones
 * the page; it is an approximation of the written file, not the file itself.
 *
 * The picture is cached in the cache directory under the source's modification time and the setting, so a setting that was shown
 * before is not drawn again.
 */
internal object CompressPreview {
    private const val FOLDER = "compress-preview"

    /**
     * How many pictures the cache keeps. Each setting of each edit of a document is a picture, so without a limit the folder grows
     * for as long as the app is used; the oldest are let go once there are more than this.
     */
    private const val MAX_CACHED_PICTURES = 24

    /**
     * Gain on the grey level for black and white: with it, a pixel above or below the mid grey goes to white or black, and the
     * transition is steep enough to read as a bilevel page.
     */
    private const val BLACK_AND_WHITE_GAIN = 6f

    /** The cached picture of [source] at [setting], drawing it first when it is not cached yet. Null when [source] cannot be drawn. */
    fun pictureFor(cacheDir: File, source: File, setting: PdfCompression): File? {
        if (!source.isFile) return null
        val folder = File(cacheDir, FOLDER).apply { mkdirs() }
        val name = "${source.lastModified()}-${setting.maxDpi}-${setting.jpegQuality}-${setting.colorMode.name}.jpg"
        val target = File(folder, name)
        if (target.isFile && target.length() > 0L) return target
        if (!draw(source, setting, target)) return null
        prune(folder)
        return target
    }

    /** Deletes the oldest cached pictures once the folder holds more than [MAX_CACHED_PICTURES]; the picture just drawn is the newest. */
    private fun prune(folder: File) {
        val pictures = folder.listFiles { file -> file.isFile && file.name.endsWith(".jpg") } ?: return
        pictures.sortedByDescending { it.lastModified() }.drop(MAX_CACHED_PICTURES).forEach { it.delete() }
    }

    private fun draw(source: File, setting: PdfCompression, target: File): Boolean {
        val decoded = BitmapFactory.decodeFile(source.path) ?: return false
        val scale = CompressPreviewScale.scaleFor(setting)
        val scaled = if (scale >= 1f) {
            decoded
        } else {
            decoded.scale(
                (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1),
                true,
            )
        }
        val toned = tone(scaled, setting.colorMode)
        // Written beside the target and renamed, so a half-written picture is never read as the cached one.
        val partial = File(target.parentFile, target.name + ".part")
        // A disk that is full, or a cache that cannot be written, is no picture: the screen then shows the page as paper.
        val written = try {
            FileOutputStream(partial).use { out -> toned.compress(Bitmap.CompressFormat.JPEG, setting.jpegQuality, out) }
        } catch (error: IOException) {
            partial.delete()
            false
        } finally {
            // Each picture is made for this one write, so its memory is given back here rather than left to the collector. The
            // scaled and toned pictures are the decoded one itself when nothing changed, so each is recycled once.
            if (toned !== scaled) toned.recycle()
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
        return written && partial.renameTo(target)
    }

    private fun tone(bitmap: Bitmap, mode: PdfColorMode): Bitmap {
        val matrix = when (mode) {
            PdfColorMode.KEEP -> return bitmap
            PdfColorMode.GRAYSCALE -> ColorMatrix().apply { setSaturation(0f) }
            PdfColorMode.BLACK_AND_WHITE -> ColorMatrix(blackAndWhiteRows())
        }
        val out = createBitmap(bitmap.width, bitmap.height)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
        Canvas(out).drawBitmap(bitmap, 0f, 0f, paint)
        return out
    }

    /**
     * The colour matrix for black and white: the grey level times [BLACK_AND_WHITE_GAIN], offset so that the mid grey (127.5) stays at
     * the centre of the transition.
     */
    private fun blackAndWhiteRows(): FloatArray {
        val gain = BLACK_AND_WHITE_GAIN
        val offset = 127.5f * (1f - gain)
        val red = 0.2126f * gain
        val green = 0.7152f * gain
        val blue = 0.0722f * gain
        return floatArrayOf(
            red, green, blue, 0f, offset,
            red, green, blue, 0f, offset,
            red, green, blue, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}
