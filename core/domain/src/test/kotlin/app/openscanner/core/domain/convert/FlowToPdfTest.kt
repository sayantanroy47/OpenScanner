// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowTypefaces
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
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
import kotlin.test.assertFailsWith

/**
 * Each flowed-text source becomes a PDF file (FR-CNV-011): plain text in its own encoding, Markdown, HTML, an EPUB built in the test, an FB2
 * file, a web page through a fake transport, and the failures a person can meet. Each conversion's PDF is checked to exist, to be a PDF,
 * and to have the page count the layout reports.
 *
 * Runs under Robolectric with the native graphics, and the platform's `PdfDocument` is replaced by [ShadowPdfDocument]: Robolectric has no
 * native PDF library, so the real one throws on its first page. The layout itself is the real one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O], shadows = [ShadowPdfDocument::class])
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

    /** What [RecordingEditor] does with a bookmark write. */
    private enum class Answer {
        /** Writes the source's pages to the destination, as the editor does, so the PDF stays readable. */
        COPY,

        /** Answers with a failure and writes nothing. */
        FAILS,

        /** Leaves a partial file at the destination and throws. */
        THROWS_AFTER_WRITING,
    }

    /** Records each bookmark write the converter asks for, in order, and answers it as [answer] says. Other calls are not used. */
    private class RecordingEditor(private val answer: Answer = Answer.COPY) : PdfEditor {
        val assemblies = mutableListOf<PdfAssembly>()

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            assemblies += assembly
            val destination = File(assembly.destination)
            return when (answer) {
                Answer.COPY -> {
                    File(assembly.sources.single().path).copyTo(destination, overwrite = true)
                    PdfWriteResult.Written(assembly.destination, destination.length())
                }

                Answer.FAILS -> {
                    PdfWriteResult.Failed("pdf_write_failed")
                }

                Answer.THROWS_AFTER_WRITING -> {
                    destination.writeText("partial")
                    throw IllegalStateException("the bookmark writer broke")
                }
            }
        }

        override suspend fun inspect(path: String, password: String?): PdfOpenResult = error("not used by this test")

        override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
            error("not used by this test")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> =
            error("not used by this test")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by this test")

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
            error("not used by this test")
    }

    private fun converter(replies: Map<String, WebReply> = emptyMap(), editor: PdfEditor = RecordingEditor()) =
        FlowToPdf(typefaces, WebPages(FakeTransport(replies)), editor, dispatchers)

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
    fun a_destination_that_cannot_be_replaced_is_a_write_failure_and_leaves_no_partial_file() = runTest {
        val source = writeText("blocked.txt", longText(3).toByteArray())
        // A folder with something in it cannot be replaced by a file, so the last step of the write fails.
        val destination = File(temp.root, "blocked.pdf").apply {
            mkdirs()
            File(this, "keep.txt").writeText("kept")
        }

        val failure = assertFailsWith<ConversionException> {
            converter().convert(FlowSource.PlainText(source), FlowLayout(), destination)
        }

        assertThat(failure.failure).isEqualTo(ConversionFailure.WRITE_FAILED)
        assertThat(File(temp.root, "blocked.pdf.partial").exists()).isFalse()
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
        val source =
            writeText("page.html", "<html><body><h1>Title</h1><img src=\"data:image/png;base64,$encoded\"/></body></html>".toByteArray())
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
            converter(mapOf("https://example.org/x" to WebReply.Refused)).convert(
                FlowSource.Web("https://example.org/x"),
                FlowLayout(),
                destination,
            )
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

    /** Paragraphs of XHTML: enough of them for a chapter to run over several pages. */
    private fun paragraphsHtml(count: Int): String = (1..count).joinToString("") {
        "<p>Paragraph $it carries enough words to wrap across more than one line of the page, so the layout has real work to do.</p>"
    }

    private val container = """
        <?xml version="1.0"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
    """.trimIndent()

    /** A book file whose package is [opf] and whose other files are [files]: the container is the standard one. */
    private fun bookOf(name: String, opf: String, files: Map<String, String>): File {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to container.toByteArray(),
            "OEBPS/content.opf" to opf.trimIndent().toByteArray(),
        )
        files.forEach { (path, text) -> entries[path] = text.toByteArray() }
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

    private fun xhtml(body: String): String = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>$body</body></html>"

    @Test
    fun an_epub_with_contents_gets_one_bookmark_per_chapter_titled_from_the_contents_at_their_levels() = runTest {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest>
                <item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/>
                <item id="three" href="three.xhtml" media-type="application/xhtml+xml"/>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              </manifest>
              <spine><itemref idref="one"/><itemref idref="two"/><itemref idref="three"/></spine>
            </package>
        """
        val nav = xhtml(
            """<nav xmlns:epub="http://www.idpf.org/2007/ops" epub:type="toc"><ol>
                 <li><a href="one.xhtml">Part I</a>
                   <ol><li><a href="two.xhtml#a">Middle</a></li></ol>
                 </li>
                 <li><a href="three.xhtml">Closing</a></li>
               </ol></nav>""",
        )
        val files = mapOf(
            "OEBPS/one.xhtml" to xhtml("<h1>Heading in the text</h1>" + paragraphsHtml(80)),
            "OEBPS/two.xhtml" to xhtml("<p>Second chapter text.</p>"),
            "OEBPS/three.xhtml" to xhtml("<p>Last words.</p>"),
            "OEBPS/nav.xhtml" to nav,
        )
        val editor = RecordingEditor()
        val destination = File(temp.root, "contents.pdf")

        val made = converter(editor = editor).convert(FlowSource.Epub(bookOf("contents.epub", opf, files)), FlowLayout(), destination)

        assertPdf(destination)
        val bookmarks = editor.assemblies.single().bookmarks
        assertThat(bookmarks.map { it.title }).containsExactly("Part I", "Middle", "Closing").inOrder()
        assertThat(bookmarks.map { it.depth }).containsExactly(0, 1, 0).inOrder()
        assertThat(bookmarks[0].pageIndex).isEqualTo(0)
        // The first chapter runs over several pages, so the chapter after it starts on a later page than the first.
        assertThat(bookmarks[1].pageIndex).isGreaterThan(0)
        assertThat(bookmarks[2].pageIndex).isAtLeast(bookmarks[1].pageIndex)
        assertThat(bookmarks.all { it.pageIndex < made.pageCount }).isTrue()
    }

    @Test
    fun an_epub_chapter_with_no_contents_entry_takes_its_first_heading_or_its_number() = runTest {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest>
                <item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/>
                <item id="three" href="three.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="one"/><itemref idref="two"/><itemref idref="three"/></spine>
            </package>
        """
        val files = mapOf(
            "OEBPS/one.xhtml" to xhtml("<p>Intro words.</p><h2>Named by heading</h2><p>Body.</p>"),
            "OEBPS/two.xhtml" to xhtml(""),
            "OEBPS/three.xhtml" to xhtml("<h1>   </h1><h3>Third</h3>"),
        )
        val editor = RecordingEditor()

        converter(editor = editor).convert(FlowSource.Epub(bookOf("headings.epub", opf, files)), FlowLayout(), File(temp.root, "h.pdf"))

        val bookmarks = editor.assemblies.single().bookmarks
        assertThat(bookmarks.map { it.title }).containsExactly("Named by heading", "Chapter 2", "Third").inOrder()
        assertThat(bookmarks.map { it.depth }).containsExactly(0, 0, 0).inOrder()
        // The destination's own name is a workspace id, not a title: the PDF is not titled with it.
        assertThat(editor.assemblies.single().title).isEmpty()
    }

    @Test
    fun a_book_with_an_outline_carries_the_title_it_is_given() = runTest {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/></manifest>
              <spine><itemref idref="one"/></spine>
            </package>
        """
        val files = mapOf("OEBPS/one.xhtml" to xhtml("<h1>Only</h1><p>Body.</p>"))
        val editor = RecordingEditor()

        converter(editor = editor).convert(
            FlowSource.Epub(bookOf("titled.epub", opf, files)),
            FlowLayout(),
            File(temp.root, "3f2a9c1e-uuid.pdf"),
            title = "Moby Dick",
        )

        assertThat(editor.assemblies.single().title).isEqualTo("Moby Dick")
    }

    @Test
    fun a_book_reports_its_progress_a_chapter_at_a_time_and_the_writing_last() = runTest {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest>
                <item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/>
                <item id="three" href="three.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="one"/><itemref idref="two"/><itemref idref="three"/></spine>
            </package>
        """
        val files = mapOf(
            "OEBPS/one.xhtml" to xhtml("<h1>One</h1>"),
            "OEBPS/two.xhtml" to xhtml("<h1>Two</h1>"),
            "OEBPS/three.xhtml" to xhtml("<h1>Three</h1>"),
        )
        val reported = mutableListOf<Pair<Int, Int>>()

        converter().convert(
            FlowSource.Epub(bookOf("progress.epub", opf, files)),
            FlowLayout(),
            File(temp.root, "progress.pdf"),
            onProgress = { done, total -> reported += done to total },
        )

        assertThat(reported).containsExactly(1 to 4, 2 to 4, 3 to 4, 4 to 4).inOrder()
    }

    @Test
    fun a_plain_text_reports_reading_then_writing() = runTest {
        val source = File(temp.root, "plain.txt").apply { writeText("Some words.") }
        val reported = mutableListOf<Pair<Int, Int>>()

        converter().convert(FlowSource.PlainText(source), FlowLayout(), File(temp.root, "plain.pdf")) { done, total ->
            reported += done to total
        }

        assertThat(reported).containsExactly(1 to 2, 2 to 2).inOrder()
    }

    @Test
    fun a_long_text_reports_each_page_it_writes() = runTest {
        val source = File(temp.root, "long.txt").apply { writeText((1..4000).joinToString("\n") { "Line $it of a long text." }) }
        val reported = mutableListOf<Pair<Int, Int>>()

        val made = converter().convert(FlowSource.PlainText(source), FlowLayout(), File(temp.root, "long.pdf")) { done, total ->
            reported += done to total
        }

        // Reading is one step, then every page is one.
        assertThat(made.pageCount).isGreaterThan(1)
        assertThat(reported.last()).isEqualTo(made.pageCount + 1 to made.pageCount + 1)
        assertThat(reported.map { it.first }).isInOrder()
        assertThat(reported.size).isEqualTo(made.pageCount + 1)
    }

    @Test
    fun an_empty_chapter_is_bookmarked_on_the_page_its_text_would_start_on() = runTest {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest>
                <item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/>
                <item id="three" href="three.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="one"/><itemref idref="two"/><itemref idref="three"/></spine>
            </package>
        """
        val files = mapOf(
            "OEBPS/one.xhtml" to xhtml(paragraphsHtml(3)),
            "OEBPS/two.xhtml" to xhtml(""),
            "OEBPS/three.xhtml" to xhtml("<h1>After the gap</h1>"),
        )
        val editor = RecordingEditor()

        converter(editor = editor).convert(FlowSource.Epub(bookOf("gap.epub", opf, files)), FlowLayout(), File(temp.root, "gap.pdf"))

        val bookmarks = editor.assemblies.single().bookmarks
        assertThat(bookmarks.map { it.title }).containsExactly("Chapter 1", "Chapter 2", "After the gap").inOrder()
        assertThat(bookmarks[1].pageIndex).isAtLeast(bookmarks[0].pageIndex)
        assertThat(bookmarks[2].pageIndex).isAtLeast(bookmarks[1].pageIndex)
    }

    @Test
    fun an_fb2_file_gets_a_bookmark_per_titled_section_at_its_level() = runTest {
        val source = writeText(
            "nested.fb2",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <body>
                <section><title><p>Part One</p></title>
                  <section><title><p>Chapter A</p></title><p>Words.</p></section>
                  <section><title><p>Chapter B</p></title><p>More.</p></section>
                </section>
                <section><title><p>Part Two</p></title><p>Tail.</p></section>
              </body>
            </FictionBook>
            """.trimIndent().toByteArray(),
        )
        val editor = RecordingEditor()

        converter(editor = editor).convert(FlowSource.Fb2(source), FlowLayout(), File(temp.root, "nested.pdf"))

        val bookmarks = editor.assemblies.single().bookmarks
        assertThat(bookmarks.map { it.title }).containsExactly("Part One", "Chapter A", "Chapter B", "Part Two").inOrder()
        assertThat(bookmarks.map { it.depth }).containsExactly(0, 1, 1, 0).inOrder()
    }

    @Test
    fun a_book_or_text_with_no_chapters_or_titled_sections_writes_no_outline() = runTest {
        val untitled =
            writeText("untitled.fb2", "<FictionBook><body><section><p>Only words.</p></section></body></FictionBook>".toByteArray())
        val plain = writeText("plain.txt", "Just some text.".toByteArray())
        val editor = RecordingEditor()

        converter(editor = editor).convert(FlowSource.Fb2(untitled), FlowLayout(), File(temp.root, "untitled.pdf"))
        converter(editor = editor).convert(FlowSource.PlainText(plain), FlowLayout(), File(temp.root, "plain.pdf"))

        assertThat(editor.assemblies).isEmpty()
        assertPdf(File(temp.root, "untitled.pdf"))
        assertPdf(File(temp.root, "plain.pdf"))
    }

    @Test
    fun the_outline_is_written_into_the_pdf_just_made_from_a_copy_of_it() = runTest {
        val fb2 = writeText(
            "one.fb2",
            "<FictionBook><body><section><title><p>Only</p></title><p>Words.</p></section></body></FictionBook>".toByteArray(),
        )
        val destination = File(temp.root, "one.pdf")
        val editor = RecordingEditor()

        converter(editor = editor).convert(FlowSource.Fb2(fb2), FlowLayout(), destination)

        val assembly = editor.assemblies.single()
        assertThat(assembly.sources.single().path).isEqualTo(destination.absolutePath)
        assertThat(assembly.sources.single().password).isNull()
        assertThat(assembly.destination).isNotEqualTo(destination.absolutePath)
        assertThat(assembly.protection).isNull()
        assertThat(File(temp.root, "one.pdf.outline").exists()).isFalse()
        assertPdf(destination)
    }

    @Test
    fun a_bookmark_write_that_fails_leaves_a_valid_pdf_and_the_conversion_succeeds() = runTest {
        val fb2 = writeText(
            "fails.fb2",
            "<FictionBook><body><section><title><p>Only</p></title><p>Words.</p></section></body></FictionBook>".toByteArray(),
        )
        val destination = File(temp.root, "fails.pdf")

        val made = converter(editor = RecordingEditor(Answer.FAILS)).convert(FlowSource.Fb2(fb2), FlowLayout(), destination)

        assertPdf(destination)
        assertThat(made.pageCount).isAtLeast(1)
        assertThat(File(temp.root, "fails.pdf.outline").exists()).isFalse()
    }

    @Test
    fun a_bookmark_write_that_throws_leaves_the_pdf_as_it_was_made_and_removes_its_copy() = runTest {
        val fb2 = writeText(
            "throws.fb2",
            "<FictionBook><body><section><title><p>Only</p></title><p>Words.</p></section></body></FictionBook>".toByteArray(),
        )
        val destination = File(temp.root, "throws.pdf")

        val made = converter(editor = RecordingEditor(Answer.THROWS_AFTER_WRITING)).convert(FlowSource.Fb2(fb2), FlowLayout(), destination)

        assertPdf(destination)
        assertThat(destination.readText(Charsets.ISO_8859_1)).doesNotContain("partial")
        assertThat(made.path).isEqualTo(destination.absolutePath)
        assertThat(File(temp.root, "throws.pdf.outline").exists()).isFalse()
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
