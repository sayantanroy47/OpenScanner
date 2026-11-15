// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.domain.convert.withResolution
import app.openscanner.core.model.Document
import app.openscanner.core.model.PaperPreset
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * One JPEG per page (FR-SND-001).
 *
 * A multi-page JPG export is a folder of files, so the artifact this returns is the directory and the
 * share sheet hands out every file in it. The bytes are the pages' own JPEGs: re-encoding an
 * already-compressed scan would only lose quality, which is why `quality` is ignored here rather
 * than silently applied. Only the resolution in the JFIF header is filled in ([printDpi]), so the page prints at its size.
 */
class JpegExporter(
    private val dispatchers: AppDispatchers,
    /** Writes one file and flushes it to storage; a parameter so a test can make a write fail part-way. */
    private val writeFile: (File, ByteArray) -> Unit = { file, bytes ->
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    },
    /** The paper a page that names none is printed on, which its resolution is worked out from (see [printDpi]). */
    private val regionPaper: () -> PaperPreset = RegionPaper::default,
) : Exporter {
    override val format: ExportFormat = ExportFormat.JPG

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        val directory = File(destination)
        val stem = FilenameTemplate.withExtension(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
            ExportFormat.JPG,
        ).substringBeforeLast('.')

        // The folder is written beside its destination and renamed into place, so a write that fails part-way leaves no
        // folder of some of the pages (M1 1.11-08).
        val paper = regionPaper()
        AtomicDirectory.write(directory) { staging ->
            pages.forEachIndexed { position, page ->
                val bytes = withResolution(page.jpeg, printDpi(page, spec, paper))
                writeFile(File(staging, "${stem}_${(position + 1).toString().padStart(3, '0')}.jpg"), bytes)
            }
        }
        val total = directory.listFiles().orEmpty().sumOf { it.length() }
        ExportArtifact(
            path = directory.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = total,
            displayName = stem,
        )
    }
}

/**
 * One PNG per page (A10a-011): lossless, so text and line art keep their edges, at several times the size of the JPEG of the same
 * page. Each page is decoded from its JPEG and written as an opaque picture: the bitmap is marked as having no alpha, so the PNG holds
 * RGB only, with no transparency for a viewer to show through the page. A multi-page export is a folder of files, as a JPG export is.
 */
class PngExporter(
    private val dispatchers: AppDispatchers,
    /** The paper a page that names none is printed on, which its resolution is worked out from (see [printDpi]). */
    private val regionPaper: () -> PaperPreset = RegionPaper::default,
) : Exporter {
    override val format: ExportFormat = ExportFormat.PNG

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        val directory = File(destination)
        val stem = FilenameTemplate.withExtension(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
            ExportFormat.PNG,
        ).substringBeforeLast('.')

        // Written beside its destination and renamed into place, as a JPG folder is: a failure part-way leaves no folder of some pages.
        // The fill is not a suspend block, so the export's own context is taken here and checked before each page is decoded.
        val export = currentCoroutineContext()
        val paper = regionPaper()
        AtomicDirectory.write(directory) { staging ->
            pages.forEachIndexed { position, page ->
                export.ensureActive()
                val bitmap = UprightBitmap.decode(page.jpeg) ?: throw ExportException("export_decode_failed")
                val png = try {
                    bitmap.setHasAlpha(false)
                    java.io.ByteArrayOutputStream().use { buffer ->
                        if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, PNG_IGNORED_QUALITY, buffer)) {
                            throw ExportException("export_encode_failed")
                        }
                        buffer.toByteArray()
                    }
                } finally {
                    bitmap.recycle()
                }
                FileOutputStream(File(staging, "${stem}_${(position + 1).toString().padStart(3, '0')}.png")).use { out ->
                    out.write(withResolution(png, printDpi(page, spec, paper)))
                    out.flush()
                    out.fd.sync()
                }
            }
        }
        val total = directory.listFiles().orEmpty().sumOf { it.length() }
        ExportArtifact(
            path = directory.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = total,
            displayName = stem,
        )
    }

    private companion object {
        /** PNG is lossless: the compressor ignores the quality argument, which Android still takes, so it is passed as 100. */
        const val PNG_IGNORED_QUALITY = 100
    }
}

/**
 * A ZIP of one JPEG per page (FR-SND-001).
 *
 * `STORED` rather than `DEFLATED`, because JPEG data does not compress: deflating it spends CPU and
 * battery for a fraction of a percent. The ZIP's own container overhead is what the entry headers
 * cost, and a stored entry keeps the archive's pictures the pages' own, with only their resolution filled in ([printDpi]).
 */
class ZipExporter(
    private val dispatchers: AppDispatchers,
    /** The paper a page that names none is printed on, which its resolution is worked out from (see [printDpi]). */
    private val regionPaper: () -> PaperPreset = RegionPaper::default,
) : Exporter {
    override val format: ExportFormat = ExportFormat.ZIP

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        val target = File(destination)
        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )

        val paper = regionPaper()
        AtomicFile.write(target) { temp ->
            FileOutputStream(temp).use { fileOut ->
                ZipOutputStream(fileOut).use { zip ->
                    pages.forEachIndexed { position, page ->
                        val name = "${stem}_${(position + 1).toString().padStart(3, '0')}.jpg"
                        val bytes = withResolution(page.jpeg, printDpi(page, spec, paper))
                        val entry = ZipEntry(name).apply {
                            // A fixed timestamp keeps the archive deterministic for the same input, which
                            // is what the export cache and the reproducibility check rely on.
                            time = DETERMINISTIC_TIME
                            // Stored as it is: deflate at level 0 still wrapped each 64 KB in a block header and a data descriptor.
                            method = ZipEntry.STORED
                            size = bytes.size.toLong()
                            compressedSize = bytes.size.toLong()
                            crc = java.util.zip.CRC32().apply { update(bytes) }.value
                        }
                        zip.putNextEntry(entry)
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                    // Synced inside: closing the zip closes the file under it, and syncing a closed file threw
                    // SyncFailedException, so every ZIP export failed.
                    zip.finish()
                    fileOut.fd.sync()
                }
            }
        }
        ExportArtifact(
            path = target.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem, format),
        )
    }

    private companion object {
        /** 2020-01-01T00:00:00Z: a fixed instant, so identical input yields identical bytes. */
        const val DETERMINISTIC_TIME = 1_577_836_800_000L
    }
}

/**
 * The resolution a page's picture prints at, in dots per inch: its pixels over the paper its PDF page is (see [pageSizeInPoints]), so
 * an A4 scan saved as a JPG or PNG prints as A4 rather than at the viewer's guess of 72 or 96 DPI, which makes it three or four times
 * too large. The picture fits inside the paper, so the larger of the two axes' resolutions is the one it is printed at. 0 when the
 * page has no size, and then the picture is written as it is.
 */
internal fun printDpi(page: ExportPage, spec: ExportSpec, regionPaper: PaperPreset): Int {
    if (page.widthPx <= 0 || page.heightPx <= 0) return 0
    val (widthPt, heightPt) = pageSizeInPoints(page, spec.pageSize, regionPaper)
    if (widthPt <= 0f || heightPt <= 0f) return 0
    val across = page.widthPx / (widthPt / POINTS_PER_INCH)
    val down = page.heightPx / (heightPt / POINTS_PER_INCH)
    return maxOf(across, down).roundToInt()
}

private const val POINTS_PER_INCH = 72f

/**
 * A JPEG written a band of rows at a time (M1 1.11-12); `JpegStreamWriter` in production. An interface because the encoder is
 * native and lives in the codec module, which this one does not depend on.
 */
fun interface BandedJpeg {
    /** A writer for a [width] x [height] JPEG at [file], or null when one cannot be started. */
    fun open(file: File, width: Int, height: Int, quality: Int): BandWriter?
}

interface BandWriter : java.io.Closeable {
    /** Writes [rows] rows of interleaved RGB; false when the encoder failed. */
    fun write(rgb: ByteArray, rows: Int): Boolean

    /** Ends the file; false when it could not be completed. */
    fun finish(): Boolean
}

/**
 * One tall image: the pages stitched vertically (FR-CNV-003).
 *
 * The stitch is done on the JPEGs' *decoded* pixels, which means this exporter needs a decoder. It
 * uses `BitmapFactory`, so it lives here rather than in a pure module: an image the app produced is
 * always a JPEG it can decode, and re-encoding once is the format's own cost, not a quality decision
 * about the pages.
 *
 * A very tall document would need an impractically large bitmap, so the exporter refuses above [MAX_PAGES] pages, or
 * [MAX_PIXELS] pixels, and reports why (the sheet says so in words): a silent truncation would be worse than an error.
 * That limit is the whole-bitmap path's only: with the native [BandedJpeg] encoder (the app's), pages are stitched one at a
 * time into a JPEG written in bands, and a document longer than a JPEG can be is drawn smaller to fit (M1 1.11-12).
 */
class LongImageExporter(
    private val dispatchers: AppDispatchers,
    /** The paper a page that names none is printed on, which the picture's resolution is worked out from (see [printDpi]). */
    private val regionPaper: () -> PaperPreset = RegionPaper::default,
    /** The banded encoder; null keeps the whole-bitmap path and its page limit. */
    private val banded: BandedJpeg? = null,
) : Exporter {
    override val format: ExportFormat = ExportFormat.LONG_IMAGE

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        banded?.let { encoder ->
            return@withContext exportInBands(encoder, document, pages, spec, File(destination))
        }
        if (pages.size > MAX_PAGES) throw ExportException("export_too_many_pages")

        // Measured before anything is decoded: the sizes are the pages' own, and a picture that cannot be allocated is a
        // refusal with a reason, not an out-of-memory kill (M1 1.11-12).
        val widest = pages.maxOf { it.widthPx.toLong() }
        val tallest = pages.sumOf { it.heightPx.toLong() } + GAP_PX.toLong() * (pages.size - 1)
        if (widest * tallest > MAX_PIXELS) throw ExportException("export_too_large")

        val decoded = pages.map { decode(it.jpeg) }
        val gap = GAP_PX
        val totalWidth = decoded.maxOf { it.width }
        val totalHeight = decoded.sumOf { it.height } + gap * (decoded.size - 1).coerceAtLeast(0)

        val stitched = createBitmap(
            totalWidth,
            totalHeight,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        val target = File(destination)
        try {
            val canvas = android.graphics.Canvas(stitched)
            stitched.eraseColor(android.graphics.Color.WHITE)
            var y = 0f
            decoded.forEachIndexed { index, bitmap ->
                // Centre each page: pages of a scan are usually the same width, and a ragged export
                // looks broken even when it is correct.
                val x = (totalWidth - bitmap.width) / 2f
                canvas.drawBitmap(bitmap, x, y, null)
                y += bitmap.height
                if (index < decoded.lastIndex) y += gap
                bitmap.recycle()
            }

            AtomicFile.write(target) { temp ->
                FileOutputStream(temp).use { out ->
                    val quality = spec.quality.coerceIn(1, 100)
                    val ok = stitched.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
                    if (!ok) throw ExportException("export_encode_failed")
                    out.flush()
                    out.fd.sync()
                }
                markResolution(temp, longImageDpi(pages, spec, 1.0))
            }
        } finally {
            // The stitched picture is the largest allocation of the export: it is freed whether or not the file was written.
            stitched.recycle()
        }

        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )
        ExportArtifact(
            path = target.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem, format),
        )
    }

    /**
     * The long image stitched a page at a time into a JPEG written in bands (M1 1.11-12): only one page's pixels are held at once,
     * so the length of the document no longer decides whether it can be made. A JPEG cannot be taller than 65,500 pixels, so a
     * document longer than that is drawn smaller to fit, in proportion, rather than refused. Each page is decoded near the size it
     * is drawn at, the export stops between pages when its caller goes, and a failure removes the half-written file.
     */
    private suspend fun exportInBands(
        encoder: BandedJpeg,
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        target: File,
    ): ExportArtifact {
        val widest = pages.maxOf { it.widthPx }
        val tallest = pages.sumOf { it.heightPx.toLong() } + GAP_PX.toLong() * (pages.size - 1)
        val scale = minOf(1.0, MAX_JPEG_SIDE.toDouble() / tallest, MAX_JPEG_SIDE.toDouble() / widest)
        val width = (widest * scale).toInt().coerceAtLeast(1)
        val heights = pages.map { (it.heightPx * scale).toInt().coerceAtLeast(1) }
        val gap = (GAP_PX * scale).toInt().coerceAtLeast(1)
        val height = heights.sum() + gap * (pages.size - 1)

        AtomicFile.write(target) { temp ->
            val writer = encoder.open(temp, width, height, spec.quality.coerceIn(1, 100))
                ?: throw ExportException("export_encode_failed")
            writer.use {
                pages.forEachIndexed { index, page ->
                    currentCoroutineContext().ensureActive()
                    // Decoded near the size it is drawn at, so a long document drawn small never holds a page whole.
                    val drawnEdge = maxOf(heights[index], (page.widthPx * scale).toInt()).coerceAtLeast(1)
                    val bitmap = decode(page.jpeg, if (scale < 1.0) drawnEdge else 0)
                    val pageHeight = heights[index]
                    val pageWidth = (bitmap.width * pageHeight.toDouble() / bitmap.height).toInt().coerceIn(1, width)
                    val scaled = bitmap.scale(pageWidth, pageHeight)
                    if (scaled !== bitmap) bitmap.recycle()
                    val left = (width - pageWidth) / 2
                    // A page goes out a strip of rows at a time: the pixels held are one strip's, not the whole page's, so a tall
                    // page on a small phone costs a few megabytes rather than a few hundred. The page's pixels are freed even when
                    // the write fails or is stopped part-way (A4a-012).
                    try {
                        var top = 0
                        while (top < pageHeight) {
                            val rows = minOf(STRIP_ROWS, pageHeight - top)
                            val argb = IntArray(pageWidth * rows)
                            scaled.getPixels(argb, 0, pageWidth, 0, top, pageWidth, rows)
                            // White first, so the margins either side of a narrower page are white without being filled one by one.
                            val rgb = ByteArray(width * rows * 3) { WHITE_BYTE }
                            for (row in 0 until rows) {
                                for (x in 0 until pageWidth) {
                                    val colour = argb[row * pageWidth + x]
                                    val at = (row * width + left + x) * 3
                                    rgb[at] = (colour shr RED_SHIFT).toByte()
                                    rgb[at + 1] = (colour shr GREEN_SHIFT).toByte()
                                    rgb[at + 2] = colour.toByte()
                                }
                            }
                            if (!writer.write(rgb, rows)) throw ExportException("export_encode_failed")
                            top += rows
                        }
                    } finally {
                        scaled.recycle()
                    }
                    if (index < pages.lastIndex) {
                        val white = ByteArray(width * gap * 3) { -1 }
                        if (!writer.write(white, gap)) throw ExportException("export_encode_failed")
                    }
                }
                if (!writer.finish()) throw ExportException("export_encode_failed")
            }
            markResolution(temp, longImageDpi(pages, spec, scale))
        }
        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )
        return ExportArtifact(
            path = target.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem, format),
        )
    }

    /**
     * The resolution the long image prints at: the widest page's own ([printDpi]), times the scale the pages were drawn at, so the strip
     * prints at the width of the pages it is made of.
     */
    private fun longImageDpi(pages: List<ExportPage>, spec: ExportSpec, scale: Double): Int {
        val widest = pages.maxBy { it.widthPx }
        return (printDpi(widest, spec, regionPaper()) * scale).roundToInt()
    }

    /** Writes [dpi] into the JFIF header of the JPEG [file], in place; a file with no JFIF header, or one already marked, is left. */
    private fun markResolution(file: File, dpi: Int) {
        if (dpi <= 0) return
        java.io.RandomAccessFile(file, "rw").use { raf ->
            val head = ByteArray(JFIF_HEAD_BYTES)
            if (raf.length() < head.size) return
            raf.readFully(head)
            val marked = withResolution(head, dpi)
            if (marked.contentEquals(head)) return
            raf.seek(0)
            raf.write(marked)
        }
    }

    private fun decode(jpeg: ByteArray, maxEdge: Int = 0): android.graphics.Bitmap =
        app.openscanner.core.common.UprightBitmap.decode(jpeg, maxEdge)
            ?: throw ExportException("export_decode_failed")

    private companion object {
        /**
         * 60 pages of A4 at 300 DPI would be about 60 x 3508 px tall, which is a 210 MP bitmap and
         * far past what any phone can allocate. The cap keeps the failure a message instead of an
         * out-of-memory kill.
         */
        const val MAX_PAGES = 25

        /** Enough of a JPEG's start to hold its JFIF header and its density fields. */
        const val JFIF_HEAD_BYTES = 20
        const val GAP_PX = 8

        /** 64 megapixels is a 256 MB bitmap: the most a phone can be asked for with any confidence. */
        const val MAX_PIXELS = 64_000_000L

        /** The longest side a JPEG can have. */
        const val MAX_JPEG_SIDE = 65_500

        /** How many rows of a page are held at once while it is written: a few megabytes even for a page 3600 pixels wide. */
        const val STRIP_ROWS = 256
        const val WHITE_BYTE: Byte = -1
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
    }
}
