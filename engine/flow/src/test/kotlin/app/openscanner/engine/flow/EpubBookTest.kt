// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * An EPUB read as a ZIP (FR-CNV-011). The archive is built in the test, so every file the reader opens is one the test wrote: the
 * container, a package whose spine lists the chapters in an order different from the manifest, chapters that link to a picture in a
 * sibling folder, and a stylesheet the reader must not treat as a chapter.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EpubBookTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun png(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun epub(name: String, entries: Map<String, ByteArray>): File {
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

    private val container = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
    """.trimIndent().toByteArray()

    /** The package lists chapter two first in the spine, so the reading order is the spine's, not the manifest's. */
    private val opf = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
          <metadata><dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Test book</dc:title></metadata>
          <manifest>
            <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
            <item id="css" href="styles/book.css" media-type="text/css"/>
            <item id="pic" href="images/a.png" media-type="image/png"/>
          </manifest>
          <spine>
            <itemref idref="ch2"/>
            <itemref idref="ch1"/>
          </spine>
        </package>
    """.trimIndent().toByteArray()

    private val chapterOne = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head>
        <body><h1>Chapter one</h1><p>The first chapter says hello.</p><img src="../images/a.png" alt="a"/></body></html>
    """.trimIndent().toByteArray()

    private val chapterTwo = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Chapter two</h1><p>The second chapter follows.</p></body></html>
    """.trimIndent().toByteArray()

    private fun standardEntries(): Map<String, ByteArray> = linkedMapOf(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to container,
        "OEBPS/content.opf" to opf,
        "OEBPS/text/ch1.xhtml" to chapterOne,
        "OEBPS/text/ch2.xhtml" to chapterTwo,
        "OEBPS/styles/book.css" to "p { color: red }".toByteArray(),
        "OEBPS/images/a.png" to png(8, 6, Color.RED),
    )

    @Test
    fun chapters_come_out_in_the_spine_order_and_not_the_manifest_order() {
        EpubBook.open(epub("book.epub", standardEntries())).use { book ->
            assertThat(book.chapters.map { it.path }).containsExactly("OEBPS/text/ch2.xhtml", "OEBPS/text/ch1.xhtml").inOrder()
            assertThat(book.chapters.first().html).contains("The second chapter follows.")
        }
    }

    @Test
    fun a_stylesheet_is_not_a_chapter() {
        EpubBook.open(epub("css.epub", standardEntries())).use { book ->
            assertThat(book.chapters.map { it.path }).doesNotContain("OEBPS/styles/book.css")
        }
    }

    @Test
    fun a_chapter_is_the_body_only_so_the_head_title_is_not_in_it() {
        EpubBook.open(epub("head.epub", standardEntries())).use { book ->
            val chapter = book.chapters.single { it.path.endsWith("ch1.xhtml") }
            assertThat(chapter.html).contains("Chapter one")
            assertThat(chapter.html).doesNotContain("<title>")
        }
    }

    @Test
    fun a_picture_is_found_relative_to_the_chapter_that_names_it() {
        EpubBook.open(epub("pic.epub", standardEntries())).use { book ->
            val chapter = book.chapters.single { it.path.endsWith("ch1.xhtml") }
            val picture = book.picturesOf(chapter, maxWidthPt = 400, maxHeightPt = 400).picture("../images/a.png")
            assertThat(picture).isNotNull()
            assertThat(picture!!.intrinsicWidth).isEqualTo(8)
            assertThat(picture.intrinsicHeight).isEqualTo(6)
        }
    }

    @Test
    fun a_picture_that_is_not_in_the_archive_is_missing_not_an_error() {
        EpubBook.open(epub("missing.epub", standardEntries())).use { book ->
            val chapter = book.chapters.single { it.path.endsWith("ch2.xhtml") }
            assertThat(book.picturesOf(chapter, 400, 400).picture("../images/none.png")).isNull()
        }
    }

    @Test
    fun a_data_address_is_left_to_the_html_reader_and_not_looked_up_in_the_archive() {
        EpubBook.open(epub("data.epub", standardEntries())).use { book ->
            val chapter = book.chapters.first()
            assertThat(book.picturesOf(chapter, 400, 400).picture("data:image/png;base64,AAAA")).isNull()
        }
    }

    @Test
    fun a_zip_without_a_container_is_refused() {
        val file = epub("bare.epub", mapOf("mimetype" to "application/epub+zip".toByteArray()))
        val refused = runCatching { EpubBook.open(file) }.exceptionOrNull()
        assertThat(refused).isInstanceOf(IOException::class.java)
    }

    @Test
    fun a_file_that_is_not_a_zip_is_refused() {
        val file = File(temp.root, "text.epub").apply { writeText("not a zip at all") }
        val refused = runCatching { EpubBook.open(file) }.exceptionOrNull()
        assertThat(refused).isInstanceOf(IOException::class.java)
    }

    @Test
    fun a_package_with_no_readable_chapter_is_refused() {
        val entries = standardEntries().toMutableMap()
        entries.remove("OEBPS/text/ch1.xhtml")
        entries.remove("OEBPS/text/ch2.xhtml")
        val refused = runCatching { EpubBook.open(epub("empty.epub", entries)) }.exceptionOrNull()
        assertThat(refused).isInstanceOf(IOException::class.java)
    }

    /** The standard book with [manifestExtra] added to its manifest and [spineAttributes] on its spine, and [files] added to the archive. */
    private fun bookWithContents(
        name: String,
        manifestExtra: String,
        spineAttributes: String = "",
        files: Map<String, ByteArray>,
    ): File {
        val package30 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest>
                <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                $manifestExtra
              </manifest>
              <spine$spineAttributes>
                <itemref idref="ch2"/>
                <itemref idref="ch1"/>
              </spine>
            </package>
        """.trimIndent().toByteArray()
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to container,
            "OEBPS/content.opf" to package30,
            "OEBPS/text/ch1.xhtml" to chapterOne,
            "OEBPS/text/ch2.xhtml" to chapterTwo,
        )
        entries.putAll(files)
        return epub(name, entries)
    }

    @Test
    fun an_epub_3_navigation_document_gives_the_contents_in_order_with_their_levels_and_fragments_dropped() {
        val nav = """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
              <nav epub:type="landmarks"><ol><li><a href="text/ch2.xhtml">Not a contents entry</a></li></ol></nav>
              <nav epub:type="toc">
                <ol>
                  <li><a href="ch1.xhtml">  Opening   chapter </a>
                    <ol><li><a href="ch1.xhtml#s2">Nested &amp; kept</a></li></ol>
                  </li>
                  <li><a href="ch2.xhtml#top">Second</a></li>
                </ol>
              </nav>
            </body></html>
        """.trimIndent().toByteArray()
        val file = bookWithContents(
            "nav3.epub",
            manifestExtra = """<item id="nav" href="text/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
            files = mapOf("OEBPS/text/nav.xhtml" to nav),
        )

        EpubBook.open(file).use { book ->
            assertThat(book.navigation.map { it.title }).containsExactly("Opening chapter", "Nested & kept", "Second").inOrder()
            assertThat(book.navigation.map { it.depth }).containsExactly(0, 1, 0).inOrder()
            assertThat(book.navigation.map { it.path }).containsExactly(
                "OEBPS/text/ch1.xhtml",
                "OEBPS/text/ch1.xhtml",
                "OEBPS/text/ch2.xhtml",
            ).inOrder()
        }
    }

    @Test
    fun an_epub_2_ncx_gives_the_contents_when_there_is_no_navigation_document() {
        val ncx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
              <navPoint id="p1" playOrder="1">
                <navLabel><text>Part One</text></navLabel>
                <content src="text/ch1.xhtml"/>
                <navPoint id="p2" playOrder="2">
                  <navLabel><text>Chapter   Two</text></navLabel>
                  <content src="text/ch2.xhtml#x"/>
                </navPoint>
              </navPoint>
            </navMap></ncx>
        """.trimIndent().toByteArray()
        val file = bookWithContents(
            "ncx.epub",
            manifestExtra = """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""",
            spineAttributes = """ toc="ncx"""",
            files = mapOf("OEBPS/toc.ncx" to ncx),
        )

        EpubBook.open(file).use { book ->
            assertThat(book.navigation.map { it.title }).containsExactly("Part One", "Chapter Two").inOrder()
            assertThat(book.navigation.map { it.depth }).containsExactly(0, 1).inOrder()
            assertThat(book.navigation.map { it.path }).containsExactly("OEBPS/text/ch1.xhtml", "OEBPS/text/ch2.xhtml").inOrder()
        }
    }

    @Test
    fun a_book_with_no_contents_opens_with_none_and_one_with_only_landmarks_has_none_either() {
        val plain = bookWithContents("plain.epub", manifestExtra = "", files = emptyMap())
        val landmarksOnly = bookWithContents(
            "landmarks.epub",
            manifestExtra = """<item id="nav" href="text/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
            files = mapOf(
                "OEBPS/text/nav.xhtml" to
                    """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="landmarks"><ol>
                       <li><a href="ch1.xhtml">Start</a></li></ol></nav></body></html>""".toByteArray(),
            ),
        )

        EpubBook.open(plain).use { book ->
            assertThat(book.chapters).hasSize(2)
            assertThat(book.navigation).isEmpty()
        }
        EpubBook.open(landmarksOnly).use { book ->
            assertThat(book.chapters).hasSize(2)
            assertThat(book.navigation).isEmpty()
        }
    }

    @Test
    fun a_contents_document_that_cannot_be_read_does_not_stop_the_book_opening() {
        val broken = "<html><body><nav epub:type=\"toc\"><ol><li><a href=\"ch1.xhtml\">A&nbsp;B</a></li></ol></nav>".toByteArray()
        val file = bookWithContents(
            "broken-nav.epub",
            manifestExtra = """<item id="nav" href="text/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
            files = mapOf("OEBPS/text/nav.xhtml" to broken),
        )

        EpubBook.open(file).use { book ->
            assertThat(book.chapters).hasSize(2)
            assertThat(book.navigation).isEmpty()
        }
    }

    @Test
    fun resolving_a_link_follows_dot_dot_and_drops_fragments_and_escapes() {
        assertThat(resolveEntry("OEBPS/text/", "../images/a.png")).isEqualTo("OEBPS/images/a.png")
        assertThat(resolveEntry("OEBPS/text/", "a%20b.png#frag")).isEqualTo("OEBPS/text/a b.png")
        assertThat(resolveEntry("OEBPS/text/", "/root/x.png")).isEqualTo("root/x.png")
        assertThat(resolveEntry("", "./x/../y.png")).isEqualTo("y.png")
    }

    @Test
    fun a_percent_encoded_utf8_name_resolves_to_the_archive_name_it_stands_for() {
        // The escapes are the two UTF-8 bytes of a letter, so the entry is named with that letter, not two Latin-1 characters.
        assertThat(resolveEntry("OEBPS/text/", "ch-%C3%B6.xhtml")).isEqualTo("OEBPS/text/ch-ö.xhtml")
        assertThat(resolveEntry("", "%D0%BA%D0%BD%D0%B8%D0%B3%D0%B0.xhtml")).isEqualTo("книга.xhtml")
    }
}
