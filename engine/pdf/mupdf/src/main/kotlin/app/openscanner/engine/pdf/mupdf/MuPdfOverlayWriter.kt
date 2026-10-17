// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.PdfWriteException
import kotlinx.coroutines.withContext
import java.io.File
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
                Files.move(finished.toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
}
