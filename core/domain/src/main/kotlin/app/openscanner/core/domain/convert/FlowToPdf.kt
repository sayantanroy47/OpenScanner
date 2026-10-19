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
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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

/** What a conversion made: where the PDF is and how many pages it has. */
data class FlowConversion(
    val path: String,
    val pageCount: Int,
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
     */
    suspend fun convert(
        source: FlowSource,
        layout: FlowLayout,
        destination: File,
    ): FlowConversion {
        val content = contentOf(source, layout)
        return withContext(dispatchers.default) {
            destination.absoluteFile.parentFile?.mkdirs()
            val written = destination.outputStream().use { out ->
                FlowPdfWriter(layout, typefaces).writeWithMarks(content.text, out, content.marks)
            }
            if (written.marks.isNotEmpty()) writeOutline(destination, written)
            FlowConversion(destination.absolutePath, written.pageCount)
        }
    }

    /**
     * Writes the bookmarks of [written] into [file], the PDF just made, through the editor's bookmark writer. The editor writes a copy beside
     * [file] and the copy replaces [file] only when it is whole, so a failure leaves [file] as it was: a valid PDF without its outline.
     */
    private suspend fun writeOutline(file: File, written: FlowWritten) {
        val copy = File(file.parentFile, "${file.name}.outline")
        try {
            val assembly = PdfAssembly(
                destination = copy.absolutePath,
                title = file.nameWithoutExtension,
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

    /** The styled text of [source], with its pictures placed and its outline marks. Failures are the caller's [ConversionException]s. */
    private suspend fun contentOf(source: FlowSource, layout: FlowLayout): FlowContent = withContext(dispatchers.io) {
        val maxWidth = layout.contentWidthPt
        val maxHeight = layout.contentHeightPt * PICTURE_HEIGHT_SHARE / 100
        val dataPictures = PictureLookup { src -> pictureFromDataUri(src, maxWidth, maxHeight) }
        try {
            when (source) {
                is FlowSource.PlainText -> FlowContent(TextDecoding.decode(readBounded(source.file)))
                is FlowSource.Markdown -> FlowContent(Markdown.toSpans(TextDecoding.decode(readBounded(source.file)), dataPictures))
                is FlowSource.Html -> FlowContent(HtmlFlow.toSpans(HtmlFlow.decode(readBounded(source.file)), dataPictures))
                is FlowSource.Epub -> epubContent(source.file, maxWidth, maxHeight)
                is FlowSource.Fb2 -> Fb2.toFlow(Fb2.parse(readBounded(source.file)), maxWidth, maxHeight)
                is FlowSource.Mobi -> mobiContent(source.file, maxWidth, maxHeight)
                is FlowSource.Web -> FlowContent(webContent(source.url, maxWidth, maxHeight))
            }
        } catch (failure: ConversionException) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw ConversionException(ConversionFailure.UNREADABLE_FILE, failure)
        }
    }

    /**
     * Every chapter, in reading order, each with its pictures taken from the archive. A chapter's mark is its contents entry's title and
     * depth when the book's contents name its file, else its first heading, else its number; the chapter's text starts at the mark.
     */
    private fun epubContent(file: File, maxWidth: Int, maxHeight: Int): FlowContent {
        val out = SpannableStringBuilder()
        val marks = ArrayList<FlowMark>()
        EpubBook.open(file).use { book: EpubBook ->
            val contentsByPath: Map<String, EpubNavPoint> = book.navigation.distinctBy { it.path }.associateBy { it.path }
            book.chapters.forEachIndexed { index, chapter ->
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
    private fun mobiContent(file: File, maxWidth: Int, maxHeight: Int): FlowContent {
        val book = MobiBook.open(readBounded(file))
        val pictures = PictureLookup { src -> book.pictureBytes(src)?.let { decodePicture(it, maxWidth, maxHeight) } }
        val out = SpannableStringBuilder()
        val marks = ArrayList<FlowMark>()
        book.chapters.forEachIndexed { index, chapter ->
            marks += FlowMark(HtmlFlow.firstHeading(chapter) ?: chapterTitle(index + 1), offset = out.length, depth = 0)
            out.append(HtmlFlow.toSpans(chapter, pictures))
            out.append("\n\n")
        }
        return FlowContent(out, marks)
    }

    /**
     * The title of a chapter that has no title in its book. It is written into the PDF's outline, which is not part of the app's
     * interface, so it is a plain English label.
     */
    private fun chapterTitle(number: Int): String = "Chapter $number"

    private suspend fun webContent(url: String, maxWidth: Int, maxHeight: Int): CharSequence {
        val page = web.fetch(url)
        val lookup = PictureLookup { src ->
            page.pictures[src]?.let { decodePicture(it, maxWidth, maxHeight) } ?: pictureFromDataUri(src, maxWidth, maxHeight)
        }
        return HtmlFlow.toSpans(page.html, lookup)
    }

    /** The bytes of [file], refused when it is larger than [MAX_FILE_BYTES]. */
    private fun readBounded(file: File): ByteArray {
        if (file.length() > MAX_FILE_BYTES) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
        return file.readBytes()
    }

    companion object {
        /** A text, book or page larger than this is not read into memory for one PDF. */
        const val MAX_FILE_BYTES = 30L * 1024 * 1024

        /** The share of the content height one picture may take, in percent: a picture never fills a page on its own. */
        private const val PICTURE_HEIGHT_SHARE = 80
    }
}
