// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfPathOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.PdfWriteException
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes placed pictures into a PDF with MuPDF (M3 3.4, FR-SIG-004).
 *
 * The work happens on a staging copy beside the original. The first attempt is an incremental save onto that copy, which keeps
 * the document's own bytes and appends the pictures. A document MuPDF had to repair cannot take an incremental save, so the
 * second attempt writes a complete file instead. Only a finished file replaces the original, by a rename within the folder, so a
 * crash or a failed save leaves the person's document as it was.
 */
class MuPdfOverlayWriter(
    private val dispatchers: AppDispatchers,
) : PdfOverlayWriter {
    override suspend fun apply(source: File, overlays: List<PdfOverlay>) {
        if (overlays.isEmpty()) return
        withContext(dispatchers.io) {
            if (!source.isFile) throw PdfWriteException("The document is not on disk: ${source.name}")
            val staging = File(source.parentFile, "${source.name}.overlay.tmp")
            val complete = File(source.parentFile, "${source.name}.overlay-full.tmp")
            try {
                val failure = stage(source, staging, overlays, destination = staging, incremental = true)
                val finished = if (failure == null) {
                    staging
                } else {
                    val full = stage(source, staging, overlays, destination = complete, incremental = false)
                    if (full != null) throw PdfWriteException("The pictures could not be written: $full")
                    complete
                }
                // The file is on storage before it replaces the document, as in the other writers (FR-PDF-008).
                RandomAccessFile(finished, "rw").use { it.fd.sync() }
                Files.move(finished.toPath(), source.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (io: IOException) {
                // A copy or a rename that the storage refused is reported as a write failure, not as a raw I/O error.
                throw PdfWriteException("The pictures could not be written: ${io.message ?: io::class.java.simpleName}")
            } finally {
                staging.delete()
                complete.delete()
            }
        }
    }

    /**
     * Copies [source] to [destination]'s work file, places every overlay in the copy and saves it to [destination]. Returns null
     * when the save succeeded, or the reason it did not.
     */
    private fun stage(
        source: File,
        work: File,
        overlays: List<PdfOverlay>,
        destination: File,
        incremental: Boolean,
    ): String? {
        source.copyTo(work, overwrite = true)
        val handle = NativePdfEditor.open(work.path)
        if (handle == 0L) return "The PDF editor could not start"
        try {
            if (NativePdfEditor.pageCount(handle) < 0) return NativePdfEditor.lastError(handle)
            for (overlay in overlays) {
                val rect = overlay.rect
                val code = when (overlay) {
                    is PdfImageOverlay -> NativePdfEditor.addImage(
                        handle = handle,
                        pageIndex = overlay.pageIndex,
                        png = overlay.png,
                        x0 = rect.left,
                        y0 = rect.top,
                        width = rect.width,
                        height = rect.height,
                        degrees = overlay.rotationDegrees,
                    )

                    is PdfPathOverlay -> NativePdfEditor.addPaths(
                        handle = handle,
                        pageIndex = overlay.pageIndex,
                        points = pathPoints(overlay.polygons),
                        counts = IntArray(overlay.polygons.size) { overlay.polygons[it].size / 2 },
                        x0 = rect.left,
                        y0 = rect.top,
                        width = rect.width,
                        height = rect.height,
                        degrees = overlay.rotationDegrees,
                        rgb = overlay.rgb,
                    )

                    is PdfTextOverlay -> NativePdfEditor.addText(
                        handle = handle,
                        pageIndex = overlay.pageIndex,
                        text = overlay.text,
                        x0 = rect.left,
                        y0 = rect.top,
                        width = rect.width,
                        height = rect.height,
                        degrees = overlay.rotationDegrees,
                        rgb = overlay.rgb,
                    )
                }
                if (code != 0) return NativePdfEditor.lastError(handle)
            }
            if (NativePdfEditor.save(handle, destination.path, incremental) != 0) {
                return NativePdfEditor.lastError(handle)
            }
            return null
        } finally {
            NativePdfEditor.close(handle)
        }
    }

    /** Every shape's points in turn, two floats each, as the native side reads them. */
    private fun pathPoints(polygons: List<FloatArray>): FloatArray {
        val out = FloatArray(polygons.sumOf { it.size })
        var at = 0
        for (polygon in polygons) {
            polygon.copyInto(out, at)
            at += polygon.size
        }
        return out
    }
}
