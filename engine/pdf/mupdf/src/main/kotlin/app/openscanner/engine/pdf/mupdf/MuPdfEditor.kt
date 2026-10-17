// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.BLANK_PAGE_HEIGHT_PT
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.BLANK_PAGE_WIDTH_PT
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfEncryption
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * The PDF editor on MuPDF (M3 phase 3.5, ADR-0002).
 *
 * Each call is one session of [NativePdfEdit], and the session is always ended, so no native memory outlives the call.
 * Writes follow the same safe-saving rule as the scan writer: the new bytes go to a temporary file, are flushed to storage,
 * and are renamed over the destination in one step (FR-PDF-008). A failed write removes its temporary file and leaves the
 * destination as it was.
 *
 * The output of [assemble] is deterministic: the `/ID` is a hash of the title and the page list, and MuPDF's reproducible
 * option keeps the rest of the bytes the same for the same input.
 */
class MuPdfEditor(
    private val dispatchers: AppDispatchers,
) : PdfEditor {
    override suspend fun inspect(path: String, password: String?): PdfOpenResult = withContext(dispatchers.io) {
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfOpenResult.Unreadable(REASON_ENGINE)
        try {
            val document = NativePdfEdit.open(session, path, password.orEmpty())
            when {
                document == NativePdfEdit.PASSWORD_REQUIRED -> PdfOpenResult.PasswordRequired
                document == NativePdfEdit.WRONG_PASSWORD -> PdfOpenResult.WrongPassword
                document < 0 -> PdfOpenResult.Unreadable(REASON_UNREADABLE)
                else -> readInfo(session, document)
            }
        } finally {
            NativePdfEdit.end(session)
        }
    }

    override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult = withContext(dispatchers.io) {
        val target = File(assembly.destination)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfWriteResult.Failed(REASON_ENGINE)
        try {
            val documents = HashMap<String, Int>()
            for (source in assembly.sources) {
                if (documents.containsKey(source.path)) continue
                val document = NativePdfEdit.open(session, source.path, source.password.orEmpty())
                if (document < 0) return@withContext PdfWriteResult.Failed(openReason(document))
                documents[source.path] = document
            }
            val output = NativePdfEdit.createOutput(session)
            check(output >= 0) { NativePdfEdit.lastError(session) }
            var pageCount = 0
            for (source in assembly.sources) {
                val document = documents.getValue(source.path)
                for (page in source.pages) {
                    val status = if (page.index == BLANK_PAGE_INDEX) {
                        NativePdfEdit.appendBlank(session, output, BLANK_PAGE_WIDTH_PT, BLANK_PAGE_HEIGHT_PT)
                    } else {
                        NativePdfEdit.appendPage(session, output, document, page.index, page.rotation)
                    }
                    check(status == 0) { NativePdfEdit.lastError(session) }
                    // A crop is written once the page is in the output, so it is measured on the page the output shows (phase 5.1).
                    page.crop?.takeIf { page.index != BLANK_PAGE_INDEX }?.let { crop ->
                        check(
                            NativePdfEdit.setDisplayCrop(session, output, pageCount, crop.x0, crop.y0, crop.x1, crop.y1) == 0,
                        ) { NativePdfEdit.lastError(session) }
                    }
                    pageCount++
                }
            }
            if (pageCount == 0) return@withContext PdfWriteResult.Failed(REASON_NO_PAGES)
            // The annotations, link destinations and form fields of the source pages come with their pages (FR-PDF-002, 003, 004, 007).
            check(NativePdfEdit.carryAnnotations(session, output) == 0) { NativePdfEdit.lastError(session) }

            if (assembly.bookmarks.isNotEmpty()) {
                require(assembly.bookmarks.all { it.pageIndex in 0 until pageCount }) { "a bookmark names a page outside the output" }
                val titles = assembly.bookmarks.map { it.title }.toTypedArray()
                check(NativePdfEdit.setBookmarks(session, output, titles, layoutOf(assembly.bookmarks)) == 0) {
                    NativePdfEdit.lastError(session)
                }
            }
            assembly.compression?.let { compression ->
                check(
                    NativePdfEdit.rewriteImages(
                        session,
                        output,
                        compression.maxDpi,
                        compression.jpegQuality,
                        compression.colorMode.code,
                    ) == 0,
                ) { NativePdfEdit.lastError(session) }
            }

            val protection = assembly.protection
            val encryption = if (protection == null) PdfEncryption.NONE else PdfEncryption.AES_256
            check(
                NativePdfEdit.save(
                    session = session,
                    output = output,
                    destination = temp.absolutePath,
                    title = assembly.title,
                    id = identifierOf(assembly),
                    encryption = encryption,
                    permissions = protection?.permissions?.toBits() ?: PdfPermissions.ALL.toBits(),
                    userPassword = protection?.userPassword.orEmpty(),
                    ownerPassword = protection?.ownerPassword.orEmpty(),
                ) == 0,
            ) { NativePdfEdit.lastError(session) }
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            PdfWriteResult.Written(target.absolutePath, target.length())
        } catch (throwable: Throwable) {
            temp.delete()
            PdfWriteResult.Failed(REASON_WRITE, throwable)
        } finally {
            NativePdfEdit.end(session)
        }
    }

    override suspend fun editInPlace(
        path: String,
        password: String?,
        pages: List<PdfSourcePage>,
    ): PdfInPlaceResult = withContext(dispatchers.io) {
        require(pages.isNotEmpty()) { "a file cannot be emptied in place" }
        val source = File(path)
        val temp = File(source.parentFile, "${source.name}.edit")
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfInPlaceResult.Failed(REASON_ENGINE)
        try {
            Files.copy(source.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            val document = NativePdfEdit.open(session, temp.absolutePath, password.orEmpty())
            if (document < 0) return@withContext PdfInPlaceResult.Failed(openReason(document))
            when (
                NativePdfEdit.editInPlace(
                    session = session,
                    document = document,
                    keep = IntArray(pages.size) { pages[it].index },
                    rotations = IntArray(pages.size) { pages[it].rotation },
                )
            ) {
                0 -> Unit
                NativePdfEdit.NOT_FLAT -> return@withContext PdfInPlaceResult.NeedsRewrite
                else -> return@withContext PdfInPlaceResult.Failed(REASON_WRITE)
            }
            // An incremental save can refuse a repaired file. The rewrite is then the honest way to save it.
            if (NativePdfEdit.saveIncremental(session, document) != 0) return@withContext PdfInPlaceResult.NeedsRewrite
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            Files.move(temp.toPath(), source.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            PdfInPlaceResult.Saved(source.length())
        } catch (throwable: Throwable) {
            PdfInPlaceResult.Failed(REASON_WRITE, throwable)
        } finally {
            temp.delete()
            NativePdfEdit.end(session)
        }
    }

    private fun readInfo(session: Long, document: Int): PdfOpenResult {
        val count = NativePdfEdit.pageCount(session, document)
        if (count < 0) return PdfOpenResult.Unreadable(REASON_UNREADABLE)
        val pages = ArrayList<PdfPageInfo>(count)
        for (index in 0 until count) {
            val box = NativePdfEdit.pageBox(session, document, index)
            if (box.size != 3) return PdfOpenResult.Unreadable(REASON_UNREADABLE)
            pages += PdfPageInfo(widthPt = box[0], heightPt = box[1], rotation = box[2].roundToInt())
        }
        val titles = NativePdfEdit.bookmarkTitles(session, document) ?: return PdfOpenResult.Unreadable(REASON_UNREADABLE)
        val layout = NativePdfEdit.bookmarkLayout(session, document) ?: return PdfOpenResult.Unreadable(REASON_UNREADABLE)
        if (layout.size != titles.size * 2) return PdfOpenResult.Unreadable(REASON_UNREADABLE)
        val bookmarks = titles.indices.map { PdfBookmark(titles[it], layout[2 * it], layout[2 * it + 1]) }
        return PdfOpenResult.Opened(
            PdfInfo(
                pageCount = count,
                pages = pages,
                bookmarks = bookmarks,
                encrypted = NativePdfEdit.encrypted(session, document),
                permissions = PdfPermissions.fromBits(NativePdfEdit.permissions(session, document)),
            ),
        )
    }

    private fun openReason(status: Int): String = when (status) {
        NativePdfEdit.PASSWORD_REQUIRED -> REASON_PASSWORD_REQUIRED
        NativePdfEdit.WRONG_PASSWORD -> REASON_WRONG_PASSWORD
        else -> REASON_UNREADABLE
    }

    private fun layoutOf(bookmarks: List<PdfBookmark>): IntArray {
        val layout = IntArray(bookmarks.size * 2)
        bookmarks.forEachIndexed { index, bookmark ->
            layout[2 * index] = bookmark.pageIndex
            layout[2 * index + 1] = bookmark.depth
        }
        return layout
    }

    /** Sixteen bytes that depend only on what the file says, so the same edit always writes the same `/ID`. */
    private fun identifierOf(assembly: PdfAssembly): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(assembly.title.toByteArray(Charsets.UTF_8))
        for (source in assembly.sources) {
            digest.update(source.path.toByteArray(Charsets.UTF_8))
            source.pages.forEach { digest.update("${it.index}:${it.rotation};".toByteArray(Charsets.UTF_8)) }
        }
        assembly.bookmarks.forEach { digest.update("${it.title}@${it.pageIndex}/${it.depth};".toByteArray(Charsets.UTF_8)) }
        return digest.digest().copyOf(ID_BYTES)
    }

    private companion object {
        const val ID_BYTES = 16
        const val REASON_ENGINE = "pdf_engine_unavailable"
        const val REASON_UNREADABLE = "pdf_unreadable"
        const val REASON_PASSWORD_REQUIRED = "pdf_password_required"
        const val REASON_WRONG_PASSWORD = "pdf_wrong_password"
        const val REASON_NO_PAGES = "pdf_no_pages"
        const val REASON_WRITE = "pdf_write_failed"
    }
}
