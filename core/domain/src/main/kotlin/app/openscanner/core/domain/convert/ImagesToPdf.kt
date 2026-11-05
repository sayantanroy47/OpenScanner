// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How big each page of an images-to-PDF file is (FR-CNV-001). */
enum class ImagePageSize {
    /** The picture's own size, so the page keeps the picture's shape and pixels. */
    ORIGINAL,

    /** A4 with the picture fitted inside the margins. */
    A4,

    /** US Letter with the picture fitted inside the margins. */
    LETTER,
}

/** Which way a fitted page is turned. Ignored for [ImagePageSize.ORIGINAL], whose page is the picture. */
enum class PageOrientation {
    /** Landscape for a picture that is wider than it is tall, portrait otherwise. */
    AUTO,
    PORTRAIT,
    LANDSCAPE,
}

/** The white border round a fitted picture, in PDF points (1/72 inch). */
enum class PageMargin(val points: Float) {
    NONE(0f),
    SMALL(18f),
    LARGE(36f),
}

/** What an images-to-PDF conversion is asked to make. */
data class ImagesToPdfOptions(
    val pageSize: ImagePageSize = ImagePageSize.A4,
    val orientation: PageOrientation = PageOrientation.AUTO,
    val margin: PageMargin = PageMargin.SMALL,
    /** 1-100; the JPEG quality each fitted page is encoded at. */
    val quality: Int = DEFAULT_QUALITY,
) {
    companion object {
        const val DEFAULT_QUALITY = 90
    }
}

/** A picture to put on a page: the file that holds it, and the name the person knows it by. */
data class ImageSource(val file: File, val name: String)

/** What a conversion made: where the PDF is, how many pages it has, and the pictures that could not be read. */
data class ImagesToPdfResult(
    val path: String,
    val pageCount: Int,
    /** The names of pictures that were left out because no decoder could read them. */
    val skipped: List<String>,
)

/** Why a conversion failed. The screen turns each one into a sentence. */
enum class ConversionFailure {
    NO_IMAGES,
    NO_READABLE_IMAGES,

    /** The file that was picked could not be copied or opened. */
    UNREADABLE_FILE,

    /** A PDF is protected with a password this conversion does not have. The person opens it in the viewer with the password first. */
    PASSWORD_PROTECTED,
    NO_PAGES,
    RENDER_FAILED,
    WRITE_FAILED,

    /** The file was made but the background import that adds it to the library could not be queued. */
    QUEUE_FAILED,

    /** A file holds more pages, pictures or text than a conversion will read in one go. */
    ARCHIVE_TOO_LARGE,

    /** The web page could not be fetched: the address is not https, the server did not answer with the page, or it was too large. */
    WEB_UNAVAILABLE,

    /** The web page could not be fetched because the person's approval did not reach the request. */
    WEB_REFUSED,

    /** The pages have no text to read: a PDF with no text layer that the recogniser found no words on, or no recogniser in this build. */
    NO_TEXT,

    /** The pages are scans and the recogniser could not read them (a page could not be drawn or read), so no text came out (A5-009). */
    RECOGNITION_FAILED,
    /** A Kindle book is encrypted (DRM or a password). It is refused, never decrypted. */
    ENCRYPTED_FILE,

    /** A Kindle book is packed with a compression the reader does not do (the Huffman and CDIC form). */
    UNSUPPORTED_COMPRESSION,
}

/** A conversion that could not finish. */
class ConversionException(val failure: ConversionFailure, cause: Throwable? = null) : Exception(failure.name, cause)

/**
 * Makes one PDF from pictures, one picture per page, in the order given (FR-CNV-001).
 *
 * Each picture is read through the image importer, so every format the import takes works here too, and a picture that
 * no decoder can read is left out and named rather than failing the whole file. A fitted page is composed on a white sheet
 * at [PAGE_DPI], with the picture centred inside the margins, and encoded as one JPEG so the PDF engine embeds it without
 * a second encoding. An original-size page embeds the picture's own JPEG and is not re-encoded at all, unless the picture
 * is turned by its EXIF tag, in which case it is decoded upright and encoded once.
 *
 * Every page is written to a scratch file beside the destination as soon as it is laid out, and the PDF writer then reads
 * the pages back one at a time. A batch therefore holds one decoded picture and one encoded page in memory, however many
 * pictures it has, and the scratch folder is deleted whether the write succeeds or not.
 */
class ImagesToPdf(
    private val importer: ImageImporter,
    private val pdf: PdfExporter,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Writes the PDF to [destination] and returns what was made. Throws [ConversionException] when nothing could be made, and then no
     * file is left at [destination].
     *
     * [onPage] is called after each picture is laid out, with how many are done of how many, for real progress (R.14).
     */
    suspend fun build(
        sources: List<ImageSource>,
        options: ImagesToPdfOptions,
        title: String,
        destination: File,
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ImagesToPdfResult = withContext(dispatchers.default) {
        if (sources.isEmpty()) throw ConversionException(ConversionFailure.NO_IMAGES)
        val folder = File(destination.absoluteFile.parentFile, "pages-${UUID.randomUUID()}")
        val sheets = SheetPool()
        val skipped = mutableListOf<String>()
        val staged = ArrayList<StagedPage>(sources.size)
        try {
            folder.mkdirs()
            for ((index, source) in sources.withIndex()) {
                val page = pageFor(source, options, File(folder, "page-$index.jpg"), sheets)
                if (page == null) skipped += source.name else staged += page
                onPage(index + 1, sources.size)
            }
            sheets.release()
            if (staged.isEmpty()) throw ConversionException(ConversionFailure.NO_READABLE_IMAGES)
            val pages = staged.asSequence().map { it.toPdfPage() }
            when (val result = pdf.write(destination.absolutePath, title, pages)) {
                is PdfWriteResult.Written -> ImagesToPdfResult(result.path, staged.size, skipped)
                is PdfWriteResult.Failed -> throw ConversionException(ConversionFailure.WRITE_FAILED, result.cause)
            }
        } catch (failure: IOException) {
            // A page that cannot be written, on a full disk for instance, fails the conversion rather than the app.
            destination.delete()
            throw ConversionException(ConversionFailure.WRITE_FAILED, failure)
        } catch (failure: Throwable) {
            destination.delete()
            throw failure
        } finally {
            sheets.release()
            folder.deleteRecursively()
        }
    }

    /** Lays out one picture and writes its page to [target]; null when no decoder can read the picture. */
    private suspend fun pageFor(source: ImageSource, options: ImagesToPdfOptions, target: File, sheets: SheetPool): StagedPage? {
        val longEdge = if (options.pageSize == ImagePageSize.ORIGINAL) ORIGINAL_MAX_EDGE_PX else MAX_SOURCE_EDGE_PX
        val imported = importer.import(source.file, longEdge) ?: return null
        return when (options.pageSize) {
            ImagePageSize.ORIGINAL -> original(imported, target)
            ImagePageSize.A4 -> fitted(imported, PAPER_A4_MM, options, target, sheets)
            ImagePageSize.LETTER -> fitted(imported, PAPER_LETTER_MM, options, target, sheets)
        }
    }

    /**
     * An original-size page. The picture's JPEG is written as it is when no EXIF tag turns it, because it is then already upright
     * and its size is its pixels. A turned picture is not passed through: its bytes are the sensor's, with the width and height
     * the other way round, so it is decoded upright and encoded once, and the page takes the size of the upright pixels.
     */
    private fun original(imported: ImportedImage, target: File): StagedPage? {
        if (UprightBitmap.rotationOf(imported.jpeg) == 0) {
            target.writeBytes(imported.jpeg)
            return StagedPage(
                file = target,
                widthPx = imported.widthPx,
                heightPx = imported.heightPx,
                widthPt = imported.widthPx * POINTS_PER_INCH / NOMINAL_DPI,
                heightPt = imported.heightPx * POINTS_PER_INCH / NOMINAL_DPI,
            )
        }
        // Decoded with the sample size the page needs, so a turned 48 MP original is never held at its full size (A5-016). The
        // decode keeps the turn: the page takes the size of these upright pixels.
        val upright = UprightBitmap.decode(imported.jpeg, maxEdge = MAX_SOURCE_EDGE_PX) ?: return null
        try {
            writeJpeg(upright, target, REENCODE_QUALITY)
            return StagedPage(
                file = target,
                widthPx = upright.width,
                heightPx = upright.height,
                widthPt = upright.width * POINTS_PER_INCH / NOMINAL_DPI,
                heightPt = upright.height * POINTS_PER_INCH / NOMINAL_DPI,
            )
        } finally {
            upright.recycle()
        }
    }

    private fun fitted(
        imported: ImportedImage,
        paperMm: Pair<Float, Float>,
        options: ImagesToPdfOptions,
        target: File,
        sheets: SheetPool,
    ): StagedPage? {
        val sheet = composeSheet(imported, paperMm, options, sheets) ?: return null
        writeJpeg(sheet, target, options.quality.coerceIn(1, 100))
        return StagedPage(
            file = target,
            widthPx = sheet.width,
            heightPx = sheet.height,
            widthPt = sheet.width * POINTS_PER_INCH / PAGE_DPI,
            heightPt = sheet.height * POINTS_PER_INCH / PAGE_DPI,
        )
    }

    /** Encodes [bitmap] as a JPEG into [target]. A failed encode is a page that could not be drawn, as a conversion failure. */
    private fun writeJpeg(bitmap: Bitmap, target: File, quality: Int) {
        target.outputStream().use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                throw ConversionException(ConversionFailure.RENDER_FAILED)
            }
        }
    }

    /** The picture centred on a white sheet of the paper, inside the margins. The sheet belongs to [sheets], not the caller. */
    private fun composeSheet(
        imported: ImportedImage,
        paperMm: Pair<Float, Float>,
        options: ImagesToPdfOptions,
        sheets: SheetPool,
    ): Bitmap? {
        val (portraitW, portraitH) = paperMm
        // The picture is drawn into the sheet at no more than the sheet's own pixels, so it is decoded at that size: a 4000 px picture
        // held at full size was 64 MB beside a 15 MB sheet, for detail the 200 DPI page then threw away.
        val sheetLongEdge = millimetresToPixels(max(portraitW, portraitH))
        val picture = UprightBitmap.decode(imported.jpeg, maxEdge = sheetLongEdge) ?: return null
        try {
            val landscape = when (options.orientation) {
                PageOrientation.AUTO -> picture.width > picture.height
                PageOrientation.PORTRAIT -> false
                PageOrientation.LANDSCAPE -> true
            }
            val widthPx = millimetresToPixels(if (landscape) portraitH else portraitW)
            val heightPx = millimetresToPixels(if (landscape) portraitW else portraitH)
            val sheet = sheets.blank(widthPx, heightPx)
            Canvas(sheet).apply {
                val margin = options.margin.points / POINTS_PER_INCH * PAGE_DPI
                val area = RectF(margin, margin, widthPx - margin, heightPx - margin)
                val scale = min(area.width() / picture.width, area.height() / picture.height)
                val drawWidth = picture.width * scale
                val drawHeight = picture.height * scale
                val left = area.left + (area.width() - drawWidth) / 2f
                val top = area.top + (area.height() - drawHeight) / 2f
                drawBitmap(
                    picture,
                    null,
                    RectF(left, top, left + drawWidth, top + drawHeight),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            }
            return sheet
        } finally {
            picture.recycle()
        }
    }

    private fun millimetresToPixels(mm: Float): Int = max(1, (mm / MM_PER_INCH * PAGE_DPI).roundToInt())

    /** A page that is laid out and written to [file], with the geometry the PDF gives it. */
    private class StagedPage(
        val file: File,
        val widthPx: Int,
        val heightPx: Int,
        val widthPt: Float,
        val heightPt: Float,
    ) {
        /** The page as the writer takes it: read from its file now, so only the page being written is in memory. */
        fun toPdfPage(): PdfPageImage = PdfPageImage.Jpeg(
            bytes = file.readBytes(),
            widthPx = widthPx,
            heightPx = heightPx,
            widthPt = widthPt,
            heightPt = heightPt,
        )
    }

    /**
     * The one sheet a fitted page is composed on, reused for every page of the same shape. A batch then allocates a sheet when
     * the shape changes, not for every page, so the decoded-page churn is one sheet rather than one per picture.
     */
    private class SheetPool {
        private var sheet: Bitmap? = null

        /** A white sheet of [width] by [height]: the held bitmap, erased, when its shape matches, and a new one otherwise. */
        fun blank(width: Int, height: Int): Bitmap {
            val held = sheet
            if (held != null && held.width == width && held.height == height) {
                held.eraseColor(Color.WHITE)
                return held
            }
            held?.recycle()
            // ARGB_8888: a 565 sheet bands the light greys and the photographs it is given, as a scan of a page is made of them.
            // A new bitmap is transparent, which a JPEG writes as black: it is painted white like a reused one, or the first page
            // of every batch, and each page of a new shape, had black margins.
            return createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                sheet = it
            }
        }

        fun release() {
            sheet?.recycle()
            sheet = null
        }
    }

    companion object {
        /** The resolution fitted pages are composed at: 200 DPI is a legible scan that is not a 40 MP file on A4. */
        const val PAGE_DPI = 200

        /** Original-size pages are sized at the nominal 150 DPI the PDF exporter uses for a picture with no paper. */
        const val NOMINAL_DPI = 150f

        /** The longest side a picture is decoded to; a fitted page never needs more than [PAGE_DPI] allows. */
        const val MAX_SOURCE_EDGE_PX = 4000

        /**
         * The longest side an [ImagePageSize.ORIGINAL] page keeps: a 12 MP phone photo passes through with its own pixels. A
         * 48 MP picture is kept at this size, not its own, because the whole picture is decoded before it is encoded, and a
         * larger decode is what runs a phone out of memory.
         */
        const val ORIGINAL_MAX_EDGE_PX = 6000

        /** The quality a turned original is encoded at once upright; the same as an imported picture is kept at. */
        private const val REENCODE_QUALITY = 95

        private const val MM_PER_INCH = 25.4f
        private const val POINTS_PER_INCH = 72f

        /** A4 in millimetres, portrait. */
        val PAPER_A4_MM: Pair<Float, Float> = 210f to 297f

        /** US Letter in millimetres, portrait. */
        val PAPER_LETTER_MM: Pair<Float, Float> = 215.9f to 279.4f
    }
}

/**
 * Where a conversion puts a file it hands to the library. It is app storage rather than a cache, because the import that
 * reads the file runs later in the background and must still find it.
 */
class ConversionWorkspace(val root: File) {
    /** A new, empty file in the workspace with a unique name and [extension]. The name is never shown to the person. */
    fun newFile(extension: String): File {
        root.mkdirs()
        return File(root, "${UUID.randomUUID()}.$extension")
    }
}
