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
import java.io.ByteArrayOutputStream
import java.io.File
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

    /** The pages have no text to read: a PDF with no text layer, or a document never recognised. Making it searchable comes first (M5 5.3). */
    NO_TEXT,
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
 * a second encoding. An original-size page embeds the picture's own JPEG and is not re-encoded at all.
 *
 * Pages are built one at a time and handed to the writer as a list of their bytes, so the largest decoded bitmap is one
 * page at a time; the encoded pages are held until the writer finishes.
 */
class ImagesToPdf(
    private val importer: ImageImporter,
    private val pdf: PdfExporter,
    private val dispatchers: AppDispatchers,
) {
    /** Writes the PDF to [destination] and returns what was made. Throws [ConversionException] when nothing could be made. */
    suspend fun build(
        sources: List<ImageSource>,
        options: ImagesToPdfOptions,
        title: String,
        destination: File,
    ): ImagesToPdfResult = withContext(dispatchers.default) {
        if (sources.isEmpty()) throw ConversionException(ConversionFailure.NO_IMAGES)
        val skipped = mutableListOf<String>()
        val pages = ArrayList<PdfPageImage>(sources.size)
        for (source in sources) {
            val page = pageFor(source, options)
            if (page == null) skipped += source.name else pages += page
        }
        if (pages.isEmpty()) throw ConversionException(ConversionFailure.NO_READABLE_IMAGES)
        destination.absoluteFile.parentFile?.mkdirs()
        when (val result = pdf.write(destination.absolutePath, title, pages)) {
            is PdfWriteResult.Written -> ImagesToPdfResult(result.path, pages.size, skipped)
            is PdfWriteResult.Failed -> throw ConversionException(ConversionFailure.WRITE_FAILED, result.cause)
        }
    }

    private suspend fun pageFor(source: ImageSource, options: ImagesToPdfOptions): PdfPageImage? {
        val imported = importer.import(source.file, MAX_SOURCE_EDGE_PX) ?: return null
        return when (options.pageSize) {
            ImagePageSize.ORIGINAL -> original(imported)
            ImagePageSize.A4 -> fitted(imported, PAPER_A4_MM, options)
            ImagePageSize.LETTER -> fitted(imported, PAPER_LETTER_MM, options)
        }
    }

    private fun original(imported: ImportedImage): PdfPageImage = PdfPageImage.Jpeg(
        bytes = imported.jpeg,
        widthPx = imported.widthPx,
        heightPx = imported.heightPx,
        widthPt = imported.widthPx * POINTS_PER_INCH / NOMINAL_DPI,
        heightPt = imported.heightPx * POINTS_PER_INCH / NOMINAL_DPI,
    )

    private fun fitted(imported: ImportedImage, paperMm: Pair<Float, Float>, options: ImagesToPdfOptions): PdfPageImage? {
        val sheet = composeSheet(imported, paperMm, options) ?: return null
        try {
            val bytes = ByteArrayOutputStream().use { out ->
                val quality = options.quality.coerceIn(1, 100)
                check(sheet.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "page encoding failed" }
                out.toByteArray()
            }
            return PdfPageImage.Jpeg(
                bytes = bytes,
                widthPx = sheet.width,
                heightPx = sheet.height,
                widthPt = sheet.width * POINTS_PER_INCH / PAGE_DPI,
                heightPt = sheet.height * POINTS_PER_INCH / PAGE_DPI,
            )
        } finally {
            sheet.recycle()
        }
    }

    /** The picture centred on a white sheet of the paper, inside the margins. The caller recycles the sheet. */
    private fun composeSheet(imported: ImportedImage, paperMm: Pair<Float, Float>, options: ImagesToPdfOptions): Bitmap? {
        val picture = UprightBitmap.decode(imported.jpeg) ?: return null
        try {
            val (portraitW, portraitH) = paperMm
            val landscape = when (options.orientation) {
                PageOrientation.AUTO -> picture.width > picture.height
                PageOrientation.PORTRAIT -> false
                PageOrientation.LANDSCAPE -> true
            }
            val widthPx = millimetresToPixels(if (landscape) portraitH else portraitW)
            val heightPx = millimetresToPixels(if (landscape) portraitW else portraitH)
            val sheet = createBitmap(widthPx, heightPx, Bitmap.Config.RGB_565)
            Canvas(sheet).apply {
                drawColor(Color.WHITE)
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

    companion object {
        /** The resolution fitted pages are composed at: 200 DPI is a legible scan that is not a 40 MP file on A4. */
        const val PAGE_DPI = 200

        /** Original-size pages are sized at the nominal 150 DPI the PDF exporter uses for a picture with no paper. */
        const val NOMINAL_DPI = 150f

        /** The longest side a picture is decoded to; a fitted page never needs more than [PAGE_DPI] allows. */
        const val MAX_SOURCE_EDGE_PX = 4000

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
