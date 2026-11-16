// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.text.SpannableStringBuilder
import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.flow.EpubBook
import app.openscanner.engine.flow.EpubNavPoint
import app.openscanner.engine.flow.Fb2
import app.openscanner.engine.flow.FlowContent
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowMark
import app.openscanner.engine.flow.FlowPdfWriter
import app.openscanner.engine.flow.FlowTypefaces
import app.openscanner.engine.flow.FlowWritten
import app.openscanner.engine.flow.HtmlFlow
import app.openscanner.engine.flow.Markdown
import app.openscanner.engine.flow.PictureLookup
import app.openscanner.engine.flow.TextDecoding
import app.openscanner.engine.flow.decodePicture
import app.openscanner.engine.flow.pictureFromDataUri
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.CoroutineContext

/** What a flowed-text conversion reads. */
sealed interface FlowSource {
    /** A plain-text file, read with its byte-order mark or the encoding its bytes give. */
    data class PlainText(val file: File) : FlowSource

    /** A Markdown file (CommonMark basics). */
    data class Markdown(val file: File) : FlowSource

    /** An HTML file, with any pictures it holds inside itself. */
    data class Html(val file: File) : FlowSource

    /** An EPUB, read chapter by chapter in its reading order. */
    data class Epub(val file: File) : FlowSource

    /** A FictionBook 2 file. */
    data class Fb2(val file: File) : FlowSource

    /** A DRM-free MOBI, AZW or PRC book, read chapter by chapter (see [MobiBook]). */
    data class Mobi(val file: File) : FlowSource

    /** A web page the person typed the address of. */
    data class Web(val url: String) : FlowSource
}

/**
 * What a conversion made: where the PDF is, how many pages it has, and how many pictures of a web page were left out because they are on
 * another site (A5-013), so the person is told rather than given a picture-less page with no reason.
 */
data class FlowConversion(
    val path: String,
    val pageCount: Int,
    val picturesSkipped: Int = 0,
)

/**
 * Turns flowed text into a PDF (FR-CNV-011): plain text, Markdown, HTML, EPUB, FB2, MOBI and a web page.
 *
 * Each source becomes styled text with its pictures placed, and the text is laid out and written by [FlowPdfWriter] on the page
 * the [FlowLayout] describes. The fonts come from the app's bundled face, which the caller loads, so the PDF uses the same type as the rest
 * of the app. A file is read whole, and one larger than [MAX_FILE_BYTES] is refused before it is read.
 *
 * An EPUB, a FB2 file and a MOBI book get one bookmark per chapter (or per section heading, for FB2), written into the PDF through [editor]
 * once the PDF is made. The bookmark titles come from the EPUB's contents where it has them, else from the chapter's first heading. A PDF
 * whose bookmarks cannot be written is kept without them: the conversion still succeeds.
 */
class FlowToPdf(
    private val typefaces: FlowTypefaces,
    private val web: WebPages,
    private val editor: PdfEditor,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Writes [source] to [destination] as a PDF and returns what was made. Throws [ConversionException] when the source cannot be read,
     * is too large, or (for a web page) cannot be fetched.
     *
     * [title] is the document title the PDF carries when its outline is written. Null leaves it empty: the destination is a workspace
     * file named by a random id, and that id was the title a viewer showed for every converted book.
     *
     * [onProgress] is told `(steps done, steps)`: a book counts one step a chapter it reads, any other source one step for reading it, and
     * then every page written is a step. A cancelled conversion stops between chapters and between pages.
     */
    suspend fun convert(
        source: FlowSource,
        layout: FlowLayout,
        destination: File,
        title: String? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): FlowConversion {
        val progress = Progress(onProgress)
        val (content, picturesSkipped) = contentOf(source, layout, progress)
        // Reading is done: every step but the writing of the pages.
        progress.reach(progress.total - 1)
        currentCoroutineContext().ensureActive()
        return withContext(dispatchers.default) {
            val context = currentCoroutineContext()
            destination.absoluteFile.parentFile?.mkdirs()
            // The PDF is written beside its destination and moved into place only when it is whole, so a cancelled or failed write
            // leaves no partial file behind for the person to find.
            val partial = File(destination.absoluteFile.parentFile, "${destination.name}.partial")
            val written = try {
                val result = partial.outputStream().use { file ->
                    val out = CancellableOutput(file, context)
                    try {
                        FlowPdfWriter(layout, typefaces).writeWithMarks(
                            content.text,
                            out,
                            content.marks,
                            onPage = { page, pages -> progress.writing(page, pages) },
                            checkCancelled = { context.ensureActive() },
                        )
                    } catch (memory: OutOfMemoryError) {
                        throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE, memory)
                    }
                }
                Files.move(partial.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                result
            } catch (failure: IOException) {
                // A disk that fills up, or a destination that refuses the move, fails the conversion as a write, and leaves nothing behind.
                partial.delete()
                throw ConversionException(ConversionFailure.WRITE_FAILED, failure)
            } catch (failure: Throwable) {
                partial.delete()
                throw failure
            }
            if (written.marks.isNotEmpty()) writeOutline(destination, written, title.orEmpty())
            progress.reach(progress.total)
            FlowConversion(destination.absolutePath, written.pageCount, picturesSkipped)
        }
    }

    /**
     * An output stream that stops the write when its coroutine is cancelled. The writer is synchronous, so without this check a
     * cancelled conversion would run to the last page before anyone noticed.
     */
    private class CancellableOutput(out: OutputStream, private val context: CoroutineContext) : FilterOutputStream(out) {
        override fun write(b: Int) {
            context.ensureActive()
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            context.ensureActive()
            out.write(b, off, len)
        }
    }

    /**
     * Writes the bookmarks of [written] into [file], the PDF just made, through the editor's bookmark writer. The editor writes a copy beside
     * [file] and the copy replaces [file] only when it is whole, so a failure leaves [file] as it was: a valid PDF without its outline.
     */
    private suspend fun writeOutline(file: File, written: FlowWritten, title: String) {
        val copy = File(file.parentFile, "${file.name}.outline")
        try {
            val assembly = PdfAssembly(
                destination = copy.absolutePath,
                title = title,
                sources = listOf(PdfSource(file.absolutePath, null, List(written.pageCount) { PdfSourcePage(it, 0) })),
                bookmarks = written.marks.map { PdfBookmark(it.title, it.pageIndex, it.depth) },
            )
            if (editor.assemble(assembly) is PdfWriteResult.Written) {
                Files.move(copy.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The outline is an addition: a failure here leaves the PDF as the writer made it, without its bookmarks.
        } finally {
            copy.delete()
        }
    }

    /**
     * The styled text of [source], with its pictures placed and its outline marks, and how many of a web page's pictures were left out
     * because they are on another site. Failures are the caller's [ConversionException]s.
     */
    private suspend fun contentOf(
        source: FlowSource,
        layout: FlowLayout,
        progress: Progress,
    ): Pair<FlowContent, Int> = withContext(dispatchers.io) {
        val context = currentCoroutineContext()
        val maxWidth = layout.contentWidthPt
        val maxHeight = layout.contentHeightPt * PICTURE_HEIGHT_SHARE / 100
        val dataPictures = PictureLookup { src -> pictureFromDataUri(src, maxWidth, maxHeight) }
        try {
            when (source) {
                is FlowSource.PlainText -> {
                    FlowContent(TextDecoding.decode(readBounded(source.file))) to 0
                }

                is FlowSource.Markdown -> {
                    FlowContent(Markdown.toSpans(TextDecoding.decode(readBounded(source.file)), dataPictures)) to 0
                }

                is FlowSource.Html -> {
                    FlowContent(HtmlFlow.toSpans(HtmlFlow.decode(readBounded(source.file)), dataPictures)) to 0
                }

                is FlowSource.Epub -> {
                    // An EPUB is a zip, so its size is checked here as well: its entries are read whole and the book is not refused elsewhere.
                    checkSize(source.file)
                    epubContent(source.file, maxWidth, maxHeight, context, progress) to 0
                }

                is FlowSource.Fb2 -> {
                    Fb2.toFlow(Fb2.parse(readBounded(source.file)), maxWidth, maxHeight) to 0
                }

                is FlowSource.Mobi -> {
                    mobiContent(source.file, maxWidth, maxHeight, context, progress) to 0
                }

                is FlowSource.Web -> {
                    webContent(source.url, maxWidth, maxHeight)
                }
            }
        } catch (failure: ConversionException) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (memory: OutOfMemoryError) {
            // A book whose text or pictures do not fit in memory is too large to convert, not a crash of the app.
            throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE, memory)
        } catch (failure: Exception) {
            throw ConversionException(ConversionFailure.UNREADABLE_FILE, failure)
        }
    }

    /**
     * Every chapter, in reading order, each with its pictures taken from the archive. A chapter's mark is its contents entry's title and
     * depth when the book's contents name its file, else its first heading, else its number; the chapter's text starts at the mark.
     */
    private fun epubContent(file: File, maxWidth: Int, maxHeight: Int, context: CoroutineContext, progress: Progress): FlowContent {
        val out = SpannableStringBuilder()
        val marks = ArrayList<FlowMark>()
        EpubBook.open(file).use { book: EpubBook ->
            val contentsByPath: Map<String, EpubNavPoint> = book.navigation.distinctBy { it.path }.associateBy { it.path }
            val chapters = book.chapters
            progress.total = chapters.size + 1
            chapters.forEachIndexed { index, chapter ->
                context.ensureActive()
                if (index > 0) progress.step()
                val entry = contentsByPath[chapter.path]
                val title = entry?.title?.takeIf { it.isNotEmpty() } ?: HtmlFlow.firstHeading(chapter.html) ?: chapterTitle(index + 1)
                marks += FlowMark(title, offset = out.length, depth = entry?.depth ?: 0)
                out.append(HtmlFlow.toSpans(chapter.html, book.picturesOf(chapter, maxWidth, maxHeight)))
                out.append("\n\n")
            }
        }
        return FlowContent(out, marks)
    }

    /**
     * Every chapter of a MOBI book, in reading order, each with its pictures taken from the book's own records. A chapter's mark is its
     * first heading, else its number: the book's own contents are not read.
     */
    private fun mobiContent(file: File, maxWidth: Int, maxHeight: Int, context: CoroutineContext, progress: Progress): FlowContent {
        val book = MobiBook.open(readBounded(file))
        val pictures = PictureLookup { src -> book.pictureBytes(src)?.let { decodePicture(it, maxWidth, maxHeight) } }
        val out = SpannableStringBuilder()
        val marks = ArrayList<FlowMark>()
        val chapters = book.chapters
        progress.total = chapters.size + 1
        chapters.forEachIndexed { index, chapter ->
            context.ensureActive()
            if (index > 0) progress.step()
            marks += FlowMark(HtmlFlow.firstHeading(chapter) ?: chapterTitle(index + 1), offset = out.length, depth = 0)
            out.append(HtmlFlow.toSpans(chapter, pictures))
            out.append("\n\n")
        }
        return FlowContent(out, marks)
    }

    /**
     * The progress of one conversion, in steps: a book's chapters and the writing of its pages, or reading and writing. It only goes
     * forward and never past [total], and each new step is reported once.
     */
    private class Progress(private val report: (done: Int, total: Int) -> Unit) {
        var total = 2
        private var done = 0

        /** The steps before the pages are written, fixed when the first page is: a book's chapters, or the one reading step. */
        private var before = -1

        fun step() = reach(done + 1)

        /** Page [page] of [pages] is written: the writing step becomes one step a page. */
        fun writing(page: Int, pages: Int) {
            if (pages <= 0) return
            if (before < 0) before = (total - 1).coerceAtLeast(0)
            total = before + pages
            reach(before + page)
        }

        fun reach(value: Int) {
            val next = value.coerceIn(0, total)
            if (next <= done) return
            done = next
            report(done, total)
        }
    }

    /**
     * The title of a chapter that has no title in its book. It is written into the PDF's outline, which is not part of the app's
     * interface, so it is a plain English label.
     */
    private fun chapterTitle(number: Int): String = "Chapter $number"

    private suspend fun webContent(url: String, maxWidth: Int, maxHeight: Int): Pair<FlowContent, Int> {
        val page = web.fetch(url)
        val lookup = PictureLookup { src ->
            page.pictures[src]?.let { decodePicture(it, maxWidth, maxHeight) } ?: pictureFromDataUri(src, maxWidth, maxHeight)
        }
        return FlowContent(HtmlFlow.toSpans(page.html, lookup)) to page.picturesSkipped
    }

    /** The bytes of [file], refused when it is larger than [MAX_FILE_BYTES]. */
    private fun readBounded(file: File): ByteArray {
        checkSize(file)
        return file.readBytes()
    }

    /** Refuses [file] when it is larger than [MAX_FILE_BYTES], before anything is read from it. */
    private fun checkSize(file: File) {
        if (file.length() > MAX_FILE_BYTES) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
    }

    companion object {
        /** A text, book or page larger than this is not read into memory for one PDF. */
        const val MAX_FILE_BYTES = 30L * 1024 * 1024

        /** The share of the content height one picture may take, in percent: a picture never fills a page on its own. */
        private const val PICTURE_HEIGHT_SHARE = 80
    }
}
