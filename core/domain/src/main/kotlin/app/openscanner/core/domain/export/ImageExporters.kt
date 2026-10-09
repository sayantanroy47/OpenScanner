// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import androidx.core.graphics.createBitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.Document
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * One JPEG per page (FR-SND-001).
 *
 * A multi-page JPG export is a folder of files, so the artifact this returns is the directory and the
 * share sheet hands out every file in it. The bytes are the pages' own JPEGs: re-encoding an
 * already-compressed scan would only lose quality, which is why `quality` is ignored here rather
 * than silently applied.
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
        AtomicDirectory.write(directory) { staging ->
            pages.forEachIndexed { position, page ->
                writeFile(File(staging, "${stem}_${(position + 1).toString().padStart(3, '0')}.jpg"), page.jpeg)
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
 * A ZIP of one JPEG per page (FR-SND-001).
 *
 * `STORED` rather than `DEFLATED`, because JPEG data does not compress: deflating it spends CPU and
 * battery for a fraction of a percent. The ZIP's own container overhead is what the entry headers
 * cost, and a stored entry is also what makes the archive's contents byte-identical to the pages.
 */
class ZipExporter(
    private val dispatchers: AppDispatchers,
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
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )

        FileOutputStream(temp).use { fileOut ->
            ZipOutputStream(fileOut).use { zip ->
                zip.setLevel(Deflater.NO_COMPRESSION)
                pages.forEachIndexed { position, page ->
                    val name = "${stem}_${(position + 1).toString().padStart(3, '0')}.jpg"
                    val entry = ZipEntry(name).apply {
                        // A fixed timestamp keeps the archive deterministic for the same input, which
                        // is what the export cache and the reproducibility check rely on.
                        time = DETERMINISTIC_TIME
                    }
                    zip.putNextEntry(entry)
                    zip.write(page.jpeg)
                    zip.closeEntry()
                }
            }
            fileOut.fd.sync()
        }
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                throw ExportException("export_write_failed")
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
 * One tall image: the pages stitched vertically (FR-CNV-003).
 *
 * The stitch is done on the JPEGs' *decoded* pixels, which means this exporter needs a decoder. It
 * uses `BitmapFactory`, so it lives here rather than in a pure module: an image the app produced is
 * always a JPEG it can decode, and re-encoding once is the format's own cost, not a quality decision
 * about the pages.
 *
 * A very tall document would need an impractically large bitmap, so the exporter refuses above [MAX_PAGES] pages, or
 * [MAX_PIXELS] pixels, and reports why (the sheet says so in words): a silent truncation would be worse than an error.
 * Stitching in bands would lift the limit, but Android's JPEG encoder takes a whole bitmap; the limit is the honest answer
 * until the encoder is the native one.
 */
class LongImageExporter(
    private val dispatchers: AppDispatchers,
) : Exporter {
    override val format: ExportFormat = ExportFormat.LONG_IMAGE

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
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

        val target = File(destination)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(temp).use { out ->
            val quality = spec.quality.coerceIn(1, 100)
            val ok = stitched.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
            if (!ok) throw ExportException("export_encode_failed")
            out.flush()
            out.fd.sync()
        }
        stitched.recycle()
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                throw ExportException("export_write_failed")
            }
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

    private fun decode(jpeg: ByteArray): android.graphics.Bitmap =
        app.openscanner.core.common.UprightBitmap.decode(jpeg)
            ?: throw ExportException("export_decode_failed")

    private companion object {
        /**
         * 60 pages of A4 at 300 DPI would be about 60 x 3508 px tall, which is a 210 MP bitmap and
         * far past what any phone can allocate. The cap keeps the failure a message instead of an
         * out-of-memory kill.
         */
        const val MAX_PAGES = 25
        const val GAP_PX = 8

        /** 64 megapixels is a 256 MB bitmap: the most a phone can be asked for with any confidence. */
        const val MAX_PIXELS = 64_000_000L
    }
}

/** Kept so the file has a stream helper the exporters can share if they need one. */
internal fun ByteArrayOutputStream.writeJpeg(jpeg: ByteArray) {
    write(jpeg)
}
