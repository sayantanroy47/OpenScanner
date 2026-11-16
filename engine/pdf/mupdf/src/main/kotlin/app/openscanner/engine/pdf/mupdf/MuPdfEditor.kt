// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.BLANK_PAGE_HEIGHT_PT
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.BLANK_PAGE_WIDTH_PT
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfEncryption
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * The PDF editor on MuPDF (M3 phase 3.5, ADR-0002).
 *
 * Each call is one session of [NativePdfEdit], and the session is always ended, so no native memory outlives the call.
 * Writes follow the same safe-saving rule as the scan writer: the new bytes go to a temporary file, are flushed to storage,
 * and are renamed over the destination in one step (FR-PDF-008). A failed write removes its temporary file and leaves the
 * destination as it was.
 *
 * The output of [assemble] is deterministic for the same input and the same [clock]: the `/ID` is a hash of the title and the page
 * list, MuPDF's reproducible option keeps the rest of the bytes the same, and the one date the writer adds - the modification date,
 * because the file is made now (A4d-021) - comes from [clock], which a test fixes.
 */
class MuPdfEditor(
    private val dispatchers: AppDispatchers,
    /** Milliseconds since the epoch, for the output's modification date. */
    private val clock: () -> Long = System::currentTimeMillis,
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
            val total = assembly.sources.sumOf { it.pages.size }
            var pageCount = 0
            for (source in assembly.sources) {
                val document = documents.getValue(source.path)
                for (page in source.pages) {
                    // A cancelled merge or edit stops between pages, rather than writing the rest of its pages into a file nobody wants.
                    ensureActive()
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
                    assembly.onPage?.invoke(pageCount, total)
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
                // Per-image settings first (FR-PDF-020); they name the output's pages and the image names those pages draw.
                for (target in compression.imageTargets) {
                    require(target.pageIndex in 0 until pageCount) { "an image target names a page outside the output" }
                    val status = NativePdfEdit.rewriteImageOn(
                        session,
                        output,
                        target.pageIndex,
                        target.resourceName,
                        target.maxDpi,
                        target.jpegQuality,
                        target.displayWidthPt,
                        target.displayHeightPt,
                    )
                    check(status >= 0) { NativePdfEdit.lastError(session) }
                }
                check(
                    NativePdfEdit.rewriteImages(
                        session,
                        output,
                        compression.maxDpi,
                        compression.jpegQuality,
                        compression.colorMode.code,
                    ) == 0,
                ) { NativePdfEdit.lastError(session) }
                if (compression.subsetFonts) {
                    check(NativePdfEdit.subsetFonts(session, output) == 0) { NativePdfEdit.lastError(session) }
                }
                if (compression.dropThumbnails) {
                    check(NativePdfEdit.dropThumbnails(session, output) == 0) { NativePdfEdit.lastError(session) }
                }
            }

            // The first source's document information (author, creation date and the rest) comes with the output, as Acrobat's
            // Combine keeps the first file's (A4-010, A4b-014); its modification date is now (A4d-021).
            assembly.sources.firstOrNull()?.let { first ->
                check(NativePdfEdit.copyInfo(session, output, documents.getValue(first.path), pdfDate(clock())) == 0) {
                    NativePdfEdit.lastError(session)
                }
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
                    objectStreams = assembly.compression?.objectStreams == true,
                ) == 0,
            ) { NativePdfEdit.lastError(session) }
            // The last point at which the write can still be given up: once the file is renamed over the destination it is the result.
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

    override suspend fun editInPlace(
        path: String,
        password: String?,
        pages: List<PdfSourcePage>,
    ): PdfInPlaceResult = withContext(dispatchers.io) {
        require(pages.isNotEmpty()) { "a file cannot be emptied in place" }
        val source = File(path)
        // The scratch copies end in .tmp, so the start-up sweep removes one a killed save leaves beside the document (A7b-022).
        val temp = File(source.parentFile, "${source.name}.edit.tmp")
        val rewritten = File(source.parentFile, "${source.name}.edit-full.tmp")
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
            // The pages removed here must not stay recoverable: an incremental save would keep their earlier revision in the file, so the
            // edited file is written in full, garbage collected (the same rewrite the redaction path uses). A repaired file that cannot
            // be written this way is handed to the caller as a rewrite.
            if (NativePdfEdit.writeDocument(session, document, rewritten.absolutePath, false) != 0) {
                return@withContext PdfInPlaceResult.NeedsRewrite
            }
            // Cancelled before the rename, the file is left as it was; after it, the edit is saved and the caller sees that.
            ensureActive()
            RandomAccessFile(rewritten, "rw").use { it.fd.sync() }
            Files.move(rewritten.toPath(), source.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            PdfInPlaceResult.Saved(source.length())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            PdfInPlaceResult.Failed(REASON_WRITE, throwable)
        } finally {
            temp.delete()
            rewritten.delete()
            NativePdfEdit.end(session)
        }
    }

    override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = withContext(dispatchers.io) {
        withOpened(path, password) { session, document -> readImages(session, document) }
    }

    override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
        withContext(dispatchers.io) {
            withOpened(path, password) { session, document -> readTextLines(session, document, pageIndex) }
        }

    /**
     * Applies [edits] to a copy of the file, in order, and saves the copy over the file only when every edit succeeded (phase 5.5,
     * FR-PDF-012). An incremental save appends the changes; a redaction, or a file the writer cannot save incrementally, is written in
     * full to a second copy first, so the file is never left half changed.
     */
    override suspend fun editContent(
        path: String,
        password: String?,
        edits: List<PdfContentEdit>,
    ): PdfContentResult = withContext(dispatchers.io) {
        val source = File(path)
        // Scratch copies, named so the start-up sweep takes one a killed save leaves behind (A7b-022); the original is not touched until
        // the rename.
        val edited = File(source.parentFile, "${source.name}.content.tmp")
        val rewritten = File(source.parentFile, "${source.name}.rewrite.tmp")
        val session = NativePdfEdit.begin()
        if (session == 0L) return@withContext PdfContentResult.Failed(REASON_ENGINE)
        try {
            Files.copy(source.toPath(), edited.toPath(), StandardCopyOption.REPLACE_EXISTING)
            val document = NativePdfEdit.open(session, edited.absolutePath, password.orEmpty())
            if (document < 0) return@withContext PdfContentResult.Failed(openReason(document))
            for (edit in edits) {
                ensureActive()
                val status = applyEdit(session, document, edit)
                if (status == NativePdfEdit.MISSING_GLYPH) {
                    return@withContext PdfContentResult.MissingGlyph(characterOf(NativePdfEdit.lastError(session)))
                }
                if (status < 0) return@withContext PdfContentResult.Failed(REASON_EDIT)
            }
            // A redaction, a text replacement or an image replacement is never saved incrementally: an appended save would leave the
            // removed text or the replaced picture in the file's earlier revision (A4b-014).
            val incremental = edits.none {
                it is PdfContentEdit.ReplaceTextRun || it is PdfContentEdit.Redact || it is PdfContentEdit.ReplaceImage
            } &&
                NativePdfEdit.canSaveIncrementally(session, document) &&
                NativePdfEdit.saveIncremental(session, document) == 0
            val wholeFile = !incremental
            if (wholeFile) {
                check(NativePdfEdit.writeDocument(session, document, rewritten.absolutePath, false) == 0) {
                    NativePdfEdit.lastError(session)
                }
            }
            val result = if (wholeFile) rewritten else edited
            // The last point at which the edit can be given up: the rename below is the save.
            ensureActive()
            RandomAccessFile(result, "rw").use { it.fd.sync() }
            Files.move(result.toPath(), source.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            PdfContentResult.Saved(source.length(), wholeFile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            PdfContentResult.Failed(REASON_WRITE, throwable)
        } finally {
            edited.delete()
            rewritten.delete()
            NativePdfEdit.end(session)
        }
    }

    /** One edit against the open copy. A redaction removes what is under its box for good (A4b-014). Returns the native status. */
    private fun applyEdit(session: Long, document: Int, edit: PdfContentEdit): Int = when (edit) {
        is PdfContentEdit.AddText -> {
            NativePdfEdit.addText(
                session,
                document,
                edit.pageIndex,
                edit.fontBytes,
                edit.text.toByteArray(Charsets.UTF_8),
                edit.sizePt,
                edit.color.red,
                edit.color.green,
                edit.color.blue,
                edit.x,
                edit.y,
            )
        }

        is PdfContentEdit.AddImage -> {
            NativePdfEdit.addImage(
                session,
                document,
                edit.pageIndex,
                edit.bytes,
                edit.x,
                edit.y,
                edit.width,
                edit.height,
            )
        }

        is PdfContentEdit.ReplaceImage -> {
            NativePdfEdit.replaceImage(session, document, edit.pageIndex, edit.resourceName, edit.bytes)
        }

        is PdfContentEdit.Redact -> {
            redact(session, document, edit)
        }

        is PdfContentEdit.ReplaceTextRun -> {
            // The old glyphs go first: the overlay is written after them, or the clearing would remove the new text where the two
            // overlap. A missing glyph then fails the whole edit, and the copy is discarded with the file untouched. The clearing is
            // a text edit's, not a redaction's: a table rule crossing the run and an image behind it stay (A4b-015).
            val cleared = NativePdfEdit.clearTextRun(session, document, edit.pageIndex, edit.left, edit.top, edit.right, edit.bottom)
            if (cleared != 0) {
                cleared
            } else {
                NativePdfEdit.addText(
                    session,
                    document,
                    edit.pageIndex,
                    edit.fontBytes,
                    edit.text.toByteArray(Charsets.UTF_8),
                    edit.sizePt,
                    edit.color.red,
                    edit.color.green,
                    edit.color.blue,
                    edit.x,
                    edit.y,
                )
            }
        }
    }

    /**
     * A redaction (A4b-014): what is under the box goes for good (text, image pixels, line art, annotations), and so does the rest of
     * every word the box touches. The words are read before the box is applied; their glyphs keep their places, so the middles read
     * then still mark them after (DT5-A5-02). A page whose characters cannot be read fails the edit rather than leave word fragments.
     * On a scanned page the word is in the picture as well, so the picture is cleared, and a black box left, over the whole of each
     * touched word: a box over the lower half of a word used to leave its upper half readable (DT6-A5a).
     */
    private fun redact(session: Long, document: Int, edit: PdfContentEdit.Redact): Int {
        val chars = NativePdfEdit.pageCharBoxes(session, document, edit.pageIndex) ?: return NativePdfEdit.FAILED
        val box = floatArrayOf(
            minOf(edit.left, edit.right),
            minOf(edit.top, edit.bottom),
            maxOf(edit.left, edit.right),
            maxOf(edit.top, edit.bottom),
        )
        val words = RedactionWords.regions(chars, edit.left, edit.top, edit.right, edit.bottom)
        val boxed = NativePdfEdit.redactRegions(session, document, edit.pageIndex, box + words)
        if (boxed != 0) return boxed
        val points = RedactionWords.points(chars, edit.left, edit.top, edit.right, edit.bottom)
        return if (points.isEmpty()) 0 else NativePdfEdit.removeTextAt(session, document, edit.pageIndex, points)
    }

    private fun <T> withOpened(
        path: String,
        password: String?,
        read: (session: Long, document: Int) -> PdfReadResult<T>,
    ): PdfReadResult<T> {
        val session = NativePdfEdit.begin()
        if (session == 0L) return PdfReadResult.Unreadable(REASON_ENGINE)
        return try {
            val document = NativePdfEdit.open(session, path, password.orEmpty())
            when {
                document == NativePdfEdit.PASSWORD_REQUIRED -> PdfReadResult.PasswordRequired
                document == NativePdfEdit.WRONG_PASSWORD -> PdfReadResult.WrongPassword
                document < 0 -> PdfReadResult.Unreadable(REASON_UNREADABLE)
                else -> read(session, document)
            }
        } finally {
            NativePdfEdit.end(session)
        }
    }

    private fun readImages(session: Long, document: Int): PdfReadResult<List<PdfImageInfo>> {
        val count = NativePdfEdit.pageCount(session, document)
        if (count < 0) return PdfReadResult.Unreadable(REASON_UNREADABLE)
        val images = ArrayList<PdfImageInfo>()
        for (page in 0 until count) {
            val names = NativePdfEdit.pageImageNames(session, document, page) ?: return PdfReadResult.Unreadable(REASON_UNREADABLE)
            val info = NativePdfEdit.pageImageInfo(session, document, page) ?: return PdfReadResult.Unreadable(REASON_UNREADABLE)
            if (info.size != names.size * IMAGE_FIELDS) return PdfReadResult.Unreadable(REASON_UNREADABLE)
            names.forEachIndexed { index, name ->
                val row = index * IMAGE_FIELDS
                images += PdfImageInfo(
                    pageIndex = page,
                    resourceName = name,
                    objectNumber = info[row].roundToInt(),
                    pixelWidth = info[row + 1].roundToInt(),
                    pixelHeight = info[row + 2].roundToInt(),
                    bitsPerComponent = info[row + 3].roundToInt(),
                    components = info[row + 4].roundToInt(),
                    storedBytes = info[row + 5].toLong(),
                    displayWidthPt = info[row + 6],
                    displayHeightPt = info[row + 7],
                    leftPt = info[row + 8],
                    topPt = info[row + 9],
                )
            }
        }
        return PdfReadResult.Read(images)
    }

    private fun readTextLines(session: Long, document: Int, pageIndex: Int): PdfReadResult<List<PdfTextLine>> {
        val count = NativePdfEdit.pageCount(session, document)
        if (pageIndex !in 0 until count) return PdfReadResult.Unreadable(REASON_UNREADABLE)
        val texts = NativePdfEdit.pageTextLineTexts(session, document, pageIndex) ?: return PdfReadResult.Unreadable(REASON_UNREADABLE)
        val boxes = NativePdfEdit.pageTextLineBoxes(session, document, pageIndex) ?: return PdfReadResult.Unreadable(REASON_UNREADABLE)
        val lines = texts.split('\n').filter { it.isNotEmpty() }
        if (boxes.size != lines.size * LINE_FIELDS) return PdfReadResult.Unreadable(REASON_UNREADABLE)
        return PdfReadResult.Read(
            lines.mapIndexed { index, text ->
                val row = index * LINE_FIELDS
                PdfTextLine(
                    text = text,
                    left = boxes[row],
                    top = boxes[row + 1],
                    right = boxes[row + 2],
                    bottom = boxes[row + 3],
                    sizePt = boxes[row + 4],
                )
            },
        )
    }

    /** The character a missing-glyph message names ("... U+00E9"); the message itself when it names none. */
    private fun characterOf(message: String): String {
        val code = MISSING_CODE.find(message)?.groupValues?.get(1)?.toIntOrNull(16) ?: return message
        return String(Character.toChars(code))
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

    companion object {
        /**
         * [epochMillis] as a PDF date in UTC (ISO 32000-1, 7.9.4), "D:YYYYMMDDHHmmSSZ": the form every reader parses, and with no
         * zone offset to get wrong.
         */
        internal fun pdfDate(epochMillis: Long): String {
            val format = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return "D:${format.format(Date(epochMillis))}Z"
        }

        private const val ID_BYTES = 16
        /** Floats per image in [NativePdfEdit.pageImageInfo]. */
        private const val IMAGE_FIELDS = 10
        /** Floats per text line in [NativePdfEdit.pageTextLineBoxes]. */
        private const val LINE_FIELDS = 5
        private val MISSING_CODE = Regex("U\\+([0-9A-Fa-f]{4,6})")
        private const val REASON_EDIT = "pdf_edit_failed"
        private const val REASON_ENGINE = "pdf_engine_unavailable"
        private const val REASON_UNREADABLE = "pdf_unreadable"
        private const val REASON_PASSWORD_REQUIRED = "pdf_password_required"
        private const val REASON_WRONG_PASSWORD = "pdf_wrong_password"
        private const val REASON_NO_PAGES = "pdf_no_pages"
        private const val REASON_WRITE = "pdf_write_failed"
    }
}
