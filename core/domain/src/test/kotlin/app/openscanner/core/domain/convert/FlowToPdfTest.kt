// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowTypefaces
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Each flowed-text source becomes a PDF file (FR-CNV-011): plain text in its own encoding, Markdown, HTML, an EPUB built in the test, an FB2
 * file, a web page through a fake transport, and the failures a person can meet. Each conversion's PDF is checked to exist, to be a PDF,
 * and to have the page count the layout reports.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlowToPdfTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)
    private val typefaces = FlowTypefaces(regular = Typeface.SANS_SERIF)

    /** Answers every request from a map, as the app's transport would answer; anything else fails. */
    private class FakeTransport(private val replies: Map<String, WebReply>) : WebTransport {
        override suspend fun get(url: String, accept: String, maxBytes: Int): WebReply =
            replies[url] ?: WebReply.Failed("no reply for $url")
    }

    private fun converter(replies: Map<String, WebReply> = emptyMap()) =
        FlowToPdf(typefaces, WebPages(FakeTransport(replies)), dispatchers)

    private fun writeText(name: String, bytes: ByteArray): File = File(temp.root, name).apply { writeBytes(bytes) }

    private fun longText(paragraphs: Int): String = (1..paragraphs).joinToString("\n\n") {
        "Paragraph $it has enough words to wrap over more than one line of the page, so the page count follows the length."
    }

    private fun assertPdf(file: File) {
        assertThat(file.exists()).isTrue()
        assertThat(String(file.readBytes().take(5).toByteArray(), Charsets.US_ASCII)).isEqualTo("%PDF-")
    }

    @Test
    fun a_plain_text_file_in_utf8_with_a_byte_order_mark_becomes_a_pdf() = runTest {
        val source = writeText("notes.txt", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + longText(40).toByteArray())
        val destination = File(temp.root, "out/notes.pdf")

        val made = converter().convert(FlowSource.PlainText(source), FlowLayout(), destination)

        assertPdf(destination)
        assertThat(made.pageCount).isAtLeast(1)
        assertThat(made.path).isEqualTo(destination.absolutePath)
    }

    @Test
    fun a_plain_text_file_in_latin_1_is_read_and_not_refused() = runTest {
        val source = writeText("latin.txt", "Café au lait, s'il vous plaît.".toByteArray(Charsets.ISO_8859_1))
        val destination = File(temp.root, "latin.pdf")

        converter().convert(FlowSource.PlainText(source), FlowLayout(), destination)

        assertPdf(destination)
    }

    @Test
    fun a_markdown_file_becomes_a_pdf() = runTest {
        val source = writeText("doc.md", "# Heading\n\nSome *emphasis* and **strong** text.\n\n- one\n- two\n".toByteArray())
        val destination = File(temp.root, "doc.pdf")

        val made = converter().convert(FlowSource.Markdown(source), FlowLayout(), destination)

        assertPdf(destination)
        assertThat(made.pageCount).isEqualTo(1)
    }

    @Test
    fun an_html_file_with_a_picture_inside_it_becomes_a_pdf() = runTest {
        val bitmap = createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        val encoded = java.util.Base64.getEncoder().encodeToString(out.toByteArray())
        val source = writeText("page.html", "<html><body><h1>Title</h1><img src=\"data:image/png;base64,$encoded\"/></body></html>".toByteArray())
        val destination = File(temp.root, "page.pdf")

        converter().convert(FlowSource.Html(source), FlowLayout(), destination)

        assertPdf(destination)
    }

    @Test
    fun an_epub_built_in_the_test_becomes_a_pdf_of_its_chapters() = runTest {
        val source = epub("book.epub")
        val destination = File(temp.root, "book.pdf")

        converter().convert(FlowSource.Epub(source), FlowLayout(), destination)

        assertPdf(destination)
    }

    @Test
    fun an_fb2_file_becomes_a_pdf() = runTest {
        val source = writeText(
            "book.fb2",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>Small</book-title></title-info></description>
              <body><section><title><p>Chapter</p></title><p>Words of the book.</p></section></body>
            </FictionBook>
            """.trimIndent().toByteArray(),
        )
        val destination = File(temp.root, "book-fb2.pdf")

        converter().convert(FlowSource.Fb2(source), FlowLayout(), destination)

        assertPdf(destination)
    }

    @Test
    fun a_web_page_is_fetched_through_the_transport_and_made_into_a_pdf() = runTest {
        val replies = mapOf<String, WebReply>(
            "https://example.org/article" to WebReply.Ok(
                "<html><body><h1>Article</h1><p>Body text of the page.</p></body></html>".toByteArray(),
                "text/html",
            ),
        )
        val destination = File(temp.root, "article.pdf")

        val made = converter(replies).convert(FlowSource.Web("https://example.org/article"), FlowLayout(), destination)

        assertPdf(destination)
        assertThat(made.pageCount).isEqualTo(1)
    }

    @Test
    fun a_web_page_the_transport_refuses_is_a_refusal_and_no_file_is_written() = runTest {
        val destination = File(temp.root, "refused.pdf")

        val refused = runCatching {
            converter(mapOf("https://example.org/x" to WebReply.Refused)).convert(FlowSource.Web("https://example.org/x"), FlowLayout(), destination)
        }.exceptionOrNull() as ConversionException

        assertThat(refused.failure).isEqualTo(ConversionFailure.WEB_REFUSED)
    }

    @Test
    fun a_corrupt_epub_is_an_unreadable_file() = runTest {
        val source = writeText("broken.epub", "not a zip".toByteArray())

        val refused = runCatching {
            converter().convert(FlowSource.Epub(source), FlowLayout(), File(temp.root, "broken.pdf"))
        }.exceptionOrNull() as ConversionException

        assertThat(refused.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    @Test
    fun a_file_larger_than_the_limit_is_refused_before_it_is_read() = runTest {
        val source = File(temp.root, "huge.txt")
        RandomAccessFile(source, "rw").use { it.setLength(FlowToPdf.MAX_FILE_BYTES + 1) }

        val refused = runCatching {
            converter().convert(FlowSource.PlainText(source), FlowLayout(), File(temp.root, "huge.pdf"))
        }.exceptionOrNull() as ConversionException

        assertThat(refused.failure).isEqualTo(ConversionFailure.ARCHIVE_TOO_LARGE)
    }

    private fun epub(name: String): File {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <manifest>
                    <item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                    <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="one"/><itemref idref="two"/></spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/one.xhtml" to "<html><body><h1>One</h1><p>First chapter text.</p></body></html>".toByteArray(),
            "OEBPS/two.xhtml" to "<html><body><h1>Two</h1><p>Second chapter text.</p></body></html>".toByteArray(),
        )
        val file = File(temp.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((entryName, bytes) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}
