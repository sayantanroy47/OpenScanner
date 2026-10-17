// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.text.SpannableStringBuilder
import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.flow.EpubBook
import app.openscanner.engine.flow.Fb2
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowPdfWriter
import app.openscanner.engine.flow.FlowTypefaces
import app.openscanner.engine.flow.HtmlFlow
import app.openscanner.engine.flow.Markdown
import app.openscanner.engine.flow.PictureLookup
import app.openscanner.engine.flow.TextDecoding
import app.openscanner.engine.flow.decodePicture
import app.openscanner.engine.flow.pictureFromDataUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File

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
 */
class FlowToPdf(
    private val typefaces: FlowTypefaces,
    private val web: WebPages,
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
        val text = contentOf(source, layout)
        return withContext(dispatchers.default) {
            destination.absoluteFile.parentFile?.mkdirs()
            val pages = destination.outputStream().use { out ->
                FlowPdfWriter(layout, typefaces).write(text, out)
            }
            FlowConversion(destination.absolutePath, pages)
        }
    }

    /** The styled text of [source], with its pictures placed. Failures are the caller's [ConversionException]s. */
    private suspend fun contentOf(source: FlowSource, layout: FlowLayout): CharSequence = withContext(dispatchers.io) {
        val maxWidth = layout.contentWidthPt
        val maxHeight = layout.contentHeightPt * PICTURE_HEIGHT_SHARE / 100
        val dataPictures = PictureLookup { src -> pictureFromDataUri(src, maxWidth, maxHeight) }
        try {
            when (source) {
                is FlowSource.PlainText -> TextDecoding.decode(readBounded(source.file))
                is FlowSource.Markdown -> Markdown.toSpans(TextDecoding.decode(readBounded(source.file)), dataPictures)
                is FlowSource.Html -> HtmlFlow.toSpans(HtmlFlow.decode(readBounded(source.file)), dataPictures)
                is FlowSource.Epub -> epubContent(source.file, maxWidth, maxHeight)
                is FlowSource.Fb2 -> Fb2.toSpans(Fb2.parse(readBounded(source.file)), maxWidth, maxHeight)
                is FlowSource.Mobi -> mobiContent(source.file, maxWidth, maxHeight)
                is FlowSource.Web -> webContent(source.url, maxWidth, maxHeight)
            }
        } catch (failure: ConversionException) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw ConversionException(ConversionFailure.UNREADABLE_FILE, failure)
        }
    }

    /** Every chapter, in reading order, each with its pictures taken from the archive. */
    private fun epubContent(file: File, maxWidth: Int, maxHeight: Int): CharSequence {
        val out = SpannableStringBuilder()
        EpubBook.open(file).use { book: EpubBook ->
            for (chapter in book.chapters) {
                out.append(HtmlFlow.toSpans(chapter.html, book.picturesOf(chapter, maxWidth, maxHeight)))
                out.append("\n\n")
            }
        }
        return out
    }

    /** Every chapter of a MOBI book, in reading order, each with its pictures taken from the book's own records. */
    private fun mobiContent(file: File, maxWidth: Int, maxHeight: Int): CharSequence {
        val book = MobiBook.open(readBounded(file))
        val pictures = PictureLookup { src -> book.pictureBytes(src)?.let { decodePicture(it, maxWidth, maxHeight) } }
        val out = SpannableStringBuilder()
        for (chapter in book.chapters) {
            out.append(HtmlFlow.toSpans(chapter, pictures))
            out.append("\n\n")
        }
        return out
    }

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
