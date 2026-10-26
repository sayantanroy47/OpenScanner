// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfAttachment
import app.openscanner.engine.pdf.PdfEngineVersion
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The scan-PDF writer, on MuPDF (M1 1.11-03, ADR-0002).
 *
 * What the interface promises, and how it is kept:
 *
 * - **a page at a time**: each page is taken from the sequence, handed to MuPDF and let go; MuPDF keeps the encoded bytes
 *   (a scan page is a few hundred kilobytes of JPEG or tens of kilobytes of G4), never a decoded bitmap;
 * - **JPEG bytes unchanged**: a JPEG is the image stream as it is, so no generation loss; a bilevel page is encoded as
 *   CCITT Group 4, which is lossless;
 * - **deterministic**: nothing in the file depends on the clock, and the `/ID` is a hash of the content, so the same input
 *   is the same bytes - which export caching and the size tests rest on;
 * - **safe saving**: the file is written beside the destination, flushed to storage, and renamed over it, so the
 *   destination is the old file or the whole new one and never half of either.
 */
class MuPdfExporter(
    private val dispatchers: AppDispatchers,
) : PdfExporter {
    override val engineVersion: String = PdfEngineVersion.MUPDF

    override suspend fun write(
        destination: String,
        title: String,
        pages: Sequence<PdfPageImage>,
        textFor: ((index: Int) -> List<PdfWord>)?,
        attachments: List<PdfAttachment>,
    ): PdfWriteResult = withContext(dispatchers.io) {
        val target = File(destination)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        val handle = runCatching { NativePdf.begin() }.getOrDefault(0L)
        if (handle == 0L) return@withContext PdfWriteResult.Failed("export_pdf_unavailable")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(title.toByteArray(Charsets.UTF_8))
            if (textFor != null) {
                val made = NativePdf.makeTextFont(
                    handle, GlyphlessFont.program, GlyphlessFont.cidToGid, GlyphlessFont.toUnicode,
                    GlyphlessFont.zeroWidthRanges,
                )
                check(made == 0) { NativePdf.lastError(handle) }
            }
            var count = 0
            for ((index, page) in pages.withIndex()) {
                // A long export is stopped between pages when its caller goes, rather than running on to the save.
                ensureActive()
                val words = textFor?.invoke(index).orEmpty()
                digest.update(
                    when (page) {
                        is PdfPageImage.Jpeg -> page.bytes
                        is PdfPageImage.Bilevel -> page.bits
                    },
                )
                words.forEach { digest.update(it.text.toByteArray(Charsets.UTF_8)) }
                val status = when (page) {
                    is PdfPageImage.Jpeg -> NativePdf.addPage(
                        handle, KIND_JPEG, page.bytes, page.widthPx, page.heightPx, page.components,
                        page.widthPt, page.heightPt, PageContent.of(page, words), textFor != null,
                    )

                    is PdfPageImage.Bilevel -> NativePdf.addPage(
                        handle, KIND_BILEVEL, page.bits, page.widthPx, page.heightPx, 1,
                        page.widthPt, page.heightPt, PageContent.of(page, words), textFor != null,
                    )
                }
                check(status == 0) { NativePdf.lastError(handle) }
                count++
            }
            if (count == 0) return@withContext PdfWriteResult.Failed("export_no_pages")
            for (file in attachments.sortedBy { it.name }) {
                digest.update(file.bytes)
                val attached = NativePdf.attach(handle, file.name, file.mimeType, file.bytes)
                check(attached == 0) { NativePdf.lastError(handle) }
            }

            check(NativePdf.save(handle, temp.absolutePath, title, digest.digest().copyOf(ID_BYTES)) == 0) {
                NativePdf.lastError(handle)
            }
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            PdfWriteResult.Written(target.absolutePath, target.length())
        } catch (cancelled: CancellationException) {
            temp.delete()
            throw cancelled
        } catch (throwable: Throwable) {
            temp.delete()
            PdfWriteResult.Failed("export_pdf_failed", throwable)
        } finally {
            NativePdf.close(handle)
        }
    }

    private companion object {
        const val KIND_JPEG = 0
        const val KIND_BILEVEL = 1
        const val ID_BYTES = 16
    }
}
