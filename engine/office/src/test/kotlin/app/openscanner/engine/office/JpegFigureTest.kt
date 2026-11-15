// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * A photographic figure is carried as the JPEG it was cut as (a fifth of the PNG of camera grain): every writer names it `.jpg` and types
 * it `image/jpeg`, so Word, PowerPoint, an EPUB reader and a browser all open it.
 */
class JpegFigureTest {
    /** The fixture document with its one figure replaced by a JPEG (the bytes are only carried, never decoded, by the writers). */
    private fun document(): OfficeDocument {
        val base = Fixtures.document()
        val first = base.pages[0]
        val jpeg = OfficePicture(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()), 4, 2, jpeg = true)
        val page = OfficePage(first.index, first.widthPt, first.heightPt, first.layout, first.pictures.mapValues { jpeg })
        return OfficeDocument(base.title, listOf(page) + base.pages.drop(1), base.created, base.language, base.source, base.tags)
    }

    @Test
    fun a_docx_names_and_types_the_jpeg_as_a_jpeg() {
        val parts = Fixtures.unzip(DocxWriter.write(document()))

        assertThat(parts.keys).contains("word/media/image1.jpg")
        assertThat(String(parts.getValue("word/_rels/document.xml.rels"))).contains("Target=\"media/image1.jpg\"")
        assertThat(String(parts.getValue("[Content_Types].xml"))).contains("<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>")
    }

    @Test
    fun a_pptx_names_and_types_the_jpeg_as_a_jpeg() {
        val parts = Fixtures.unzip(PptxWriter.write(document()))

        assertThat(parts.keys).contains("ppt/media/image1.jpg")
        assertThat(String(parts.getValue("ppt/slides/_rels/slide1.xml.rels"))).contains("Target=\"../media/image1.jpg\"")
        assertThat(String(parts.getValue("[Content_Types].xml"))).contains("<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>")
    }

    @Test
    fun an_epub_lists_the_jpeg_with_its_media_type() {
        val parts = Fixtures.unzip(EpubWriter.write(document()))
        val jpg = parts.keys.single { it.startsWith("OEBPS/images/") }

        assertThat(jpg).endsWith(".jpg")
        val opf = String(parts.getValue("OEBPS/content.opf"))
        assertThat(opf).contains("href=\"images/${jpg.removePrefix("OEBPS/images/")}\" media-type=\"image/jpeg\"")
    }

    @Test
    fun html_and_markdown_carry_the_jpeg_as_a_jpeg() {
        assertThat(HtmlWriter.write(document())).contains("src=\"data:image/jpeg;base64,")
        val pictures = MarkdownWriter.pictureFiles(document(), "q")
        assertThat(pictures.single().name).endsWith(".jpg")
        assertThat(pictures.single().mimeType).isEqualTo("image/jpeg")
        assertThat(MarkdownWriter.write(document(), "q")).contains("(${pictures.single().name})")
    }
}
