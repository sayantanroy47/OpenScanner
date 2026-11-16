// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.ComposedPage
import app.openscanner.engine.pdf.ExtractedImage
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfComposition
import app.openscanner.engine.pdf.PdfEncryption
import app.openscanner.engine.pdf.PdfImageExtraction
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfPiece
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
 * The composer on MuPDF (phase 5.1, ADR-0002): it writes pages the workbench drew, and reads images out of a file untouched.
 *
 * It uses the same session as [MuPdfEditor], so each call opens its sources, builds one output and ends the session. A composed page
 * is a new blank page that [NativePdfEdit.drawPage] fills, and the pieces it draws are registered once in the output.
 */
class MuPdfComposer(
    private val dispatchers: AppDispatchers,
) : PdfComposer {
    override suspend fun compose(composition: PdfComposition): PdfWriteResult = withContext(dispatchers.io) {
        val target = File(composition.destination)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfWriteResult.Failed(REASON_ENGINE)
        try {
            if (composition.pages.isEmpty()) return@withContext PdfWriteResult.Failed(REASON_NO_PAGES)
            val documents = IntArray(composition.sources.size)
            for ((position, source) in composition.sources.withIndex()) {
                val document = NativePdfEdit.open(session, source.path, source.password.orEmpty())
                if (document < 0) return@withContext PdfWriteResult.Failed(openReason(document))
                documents[position] = document
            }
            val output = NativePdfEdit.createOutput(session)
            check(output >= 0) { NativePdfEdit.lastError(session) }

            // Only the pieces a page draws are written, each once, so an overlay used on every page costs one copy.
            val used = composition.pages.flatMap { it.pieces }.toSet()
            val handles = IntArray(composition.pieces.size) { -1 }
            for (index in composition.pieces.indices) {
                if (index !in used) continue
                handles[index] = register(session, output, documents, composition.pieces[index])
                check(handles[index] >= 0) { NativePdfEdit.lastError(session) }
            }

            for ((pageIndex, page) in composition.pages.withIndex()) {
                ensureActive()
                check(NativePdfEdit.appendBlank(session, output, page.widthPt, page.heightPt) == 0) {
                    NativePdfEdit.lastError(session)
                }
                draw(session, output, pageIndex, page, handles)
                // The annotations of each source page the page draws come with it, through the matrix it was drawn by (phase 5.1).
                for (placement in page.placements) {
                    val piece = composition.pieces[placement.piece] as? PdfPiece.SourcePage ?: continue
                    NativePdfEdit.carryPlacedAnnotations(
                        session,
                        output,
                        pageIndex,
                        documents[piece.source],
                        piece.page,
                        placement.a,
                        placement.b,
                        placement.c,
                        placement.d,
                        placement.e,
                        placement.f,
                    )
                }
                composition.onPage?.invoke(pageIndex + 1, composition.pages.size)
            }

            // The outline comes with the pages, as an assembly writes it (R06a-010): its page indexes are already the output's. One that
            // names a page the output does not have is left out rather than failing the whole job.
            val bookmarks = composition.bookmarks.filter { it.pageIndex in composition.pages.indices }
            if (bookmarks.isNotEmpty()) {
                val titles = bookmarks.map { it.title }.toTypedArray()
                val layout = IntArray(bookmarks.size * 2)
                bookmarks.forEachIndexed { index, bookmark ->
                    layout[2 * index] = bookmark.pageIndex
                    layout[2 * index + 1] = bookmark.depth
                }
                check(NativePdfEdit.setBookmarks(session, output, titles, layout) == 0) { NativePdfEdit.lastError(session) }
            }

            val protection = PdfEncryption.NONE
            check(
                NativePdfEdit.save(
                    session = session,
                    output = output,
                    destination = temp.absolutePath,
                    title = composition.title,
                    objectStreams = false,
                    id = identifierOf(composition),
                    encryption = protection,
                    permissions = PdfPermissions.ALL.toBits(),
                    userPassword = "",
                    ownerPassword = "",
                ) == 0,
            ) { NativePdfEdit.lastError(session) }
            ensureActive()
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            PdfWriteResult.Written(target.absolutePath, target.length())
        } catch (cancelled: CancellationException) {
            temp.delete()
            throw cancelled
        } catch (throwable: Throwable) {
            temp.delete()
            PdfWriteResult.Failed(REASON_WRITE, throwable)
        } finally {
            NativePdfEdit.end(session)
        }
    }

    override suspend fun extractImages(
        path: String,
        password: String?,
        pages: List<Int>,
        sink: (ExtractedImage) -> Unit,
    ): PdfImageExtraction = withContext(dispatchers.io) {
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfImageExtraction.Failed(REASON_ENGINE)
        try {
            val document = NativePdfEdit.open(session, path, password.orEmpty())
            when (document) {
                NativePdfEdit.PASSWORD_REQUIRED, NativePdfEdit.WRONG_PASSWORD -> return@withContext PdfImageExtraction.PasswordRequired
                else -> if (document < 0) return@withContext PdfImageExtraction.Failed(REASON_UNREADABLE)
            }
            var count = 0
            var skipped = 0
            for (page in pages) {
                ensureActive()
                val listed = NativePdfEdit.listImages(session, document, page)
                if (listed < 0) return@withContext PdfImageExtraction.Failed(REASON_UNREADABLE)
                for (index in 0 until listed) {
                    ensureActive()
                    // A stream that is a whole JPEG or JPEG 2000 file is written as it is stored, so it keeps its quality. Any other
                    // stream (Flate, LZW, CCITT, a chain of filters) is decoded and written as a PNG, because its stored bytes are no
                    // image file a viewer opens (R10a-009). One that cannot be decoded (a stencil mask, an image over the size limit)
                    // is counted as skipped, so the result can say so.
                    val filter = NativePdfEdit.imageFilter(session, index)
                    val stored = filter == FILTER_JPEG || filter == FILTER_JPEG2000
                    val bytes = if (stored) NativePdfEdit.imageBytes(session, index) else NativePdfEdit.imagePng(session, index)
                    if (bytes == null) {
                        skipped++
                        continue
                    }
                    val geometry = NativePdfEdit.imageGeometry(session, index)
                    sink(
                        ExtractedImage(
                            page = page,
                            index = index,
                            filter = filter,
                            widthPx = geometry[0],
                            heightPx = geometry[1],
                            bitsPerComponent = geometry[2],
                            bytes = bytes,
                            png = !stored,
                        ),
                    )
                    count++
                }
            }
            PdfImageExtraction.Extracted(count, skipped)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            PdfImageExtraction.Failed(REASON_READ, throwable)
        } finally {
            NativePdfEdit.end(session)
        }
    }

    override suspend fun removeImages(
        path: String,
        password: String?,
        pages: List<Int>,
        destination: String,
        title: String,
    ): PdfWriteResult = withContext(dispatchers.io) {
        val target = File(destination)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfWriteResult.Failed(REASON_ENGINE)
        try {
            val document = NativePdfEdit.open(session, path, password.orEmpty())
            if (document < 0) return@withContext PdfWriteResult.Failed(openReason(document))
            if (NativePdfEdit.encrypted(session, document)) return@withContext PdfWriteResult.Failed(REASON_ENCRYPTED)
            for (page in pages) {
                val listed = NativePdfEdit.listImages(session, document, page)
                if (listed < 0) return@withContext PdfWriteResult.Failed(REASON_UNREADABLE)
                // An image inside a form has no name on the page to remove by, so only the page's own images are named here.
                val names = (0 until listed).map { NativePdfEdit.imageName(session, it) }.filter { it.isNotEmpty() }
                if (names.isEmpty()) continue
                check(NativePdfEdit.removeImages(session, document, page, names.toTypedArray()) == 0) {
                    NativePdfEdit.lastError(session)
                }
            }
            check(NativePdfEdit.saveDocument(session, document, temp.absolutePath) == 0) { NativePdfEdit.lastError(session) }
            ensureActive()
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            PdfWriteResult.Written(target.absolutePath, target.length())
        } catch (cancelled: CancellationException) {
            temp.delete()
            throw cancelled
        } catch (throwable: Throwable) {
            temp.delete()
            PdfWriteResult.Failed(REASON_WRITE, throwable)
        } finally {
            NativePdfEdit.end(session)
        }
    }

    private fun register(session: Long, output: Int, documents: IntArray, piece: PdfPiece): Int = when (piece) {
        is PdfPiece.SourcePage -> NativePdfEdit.registerPage(session, output, documents[piece.source], piece.page)

        is PdfPiece.Jpeg -> NativePdfEdit.registerJpeg(
            session,
            output,
            piece.bytes,
            piece.widthPx,
            piece.heightPx,
            piece.components,
        )
    }

    private fun draw(session: Long, output: Int, pageIndex: Int, page: ComposedPage, handles: IntArray) {
        val ids = page.pieces.toIntArray()
        val slots = IntArray(ids.size) { handles[ids[it]] }
        check(slots.all { it >= 0 }) { "a page draws a piece that was not registered" }
        check(
            NativePdfEdit.drawPage(
                session,
                output,
                pageIndex,
                page.content,
                ids,
                slots,
                page.alphas.toFloatArray(),
            ) == 0,
        ) { NativePdfEdit.lastError(session) }
    }

    /** Sixteen bytes that depend only on what the composition says, so the same composition always writes the same `/ID`. */
    private fun identifierOf(composition: PdfComposition): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(composition.title.toByteArray(Charsets.UTF_8))
        for (page in composition.pages) {
            digest.update("${page.widthPt}x${page.heightPt}:${page.pieces};".toByteArray(Charsets.UTF_8))
            digest.update(page.content)
        }
        composition.bookmarks.forEach { digest.update("${it.title}@${it.pageIndex}/${it.depth};".toByteArray(Charsets.UTF_8)) }
        return digest.digest().copyOf(ID_BYTES)
    }

    private fun openReason(status: Int): String = when (status) {
        NativePdfEdit.PASSWORD_REQUIRED -> REASON_PASSWORD_REQUIRED
        NativePdfEdit.WRONG_PASSWORD -> REASON_WRONG_PASSWORD
        else -> REASON_UNREADABLE
    }

    private companion object {
        const val ID_BYTES = 16
        const val FILTER_JPEG = "DCTDecode"
        const val FILTER_JPEG2000 = "JPXDecode"
        const val REASON_ENGINE = "pdf_engine_unavailable"
        const val REASON_UNREADABLE = "pdf_unreadable"
        const val REASON_READ = "pdf_image_read_failed"
        const val REASON_PASSWORD_REQUIRED = "pdf_password_required"
        const val REASON_WRONG_PASSWORD = "pdf_wrong_password"
        const val REASON_NO_PAGES = "pdf_no_pages"
        const val REASON_WRITE = "pdf_write_failed"
        const val REASON_ENCRYPTED = "pdf_edit_encrypted_rewrite"
    }
}
