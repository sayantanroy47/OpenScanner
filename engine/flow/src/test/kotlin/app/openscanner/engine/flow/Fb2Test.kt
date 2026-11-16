// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Bitmap
import android.graphics.Color
import android.text.style.ImageSpan
import androidx.core.graphics.createBitmap
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * A FictionBook 2 document (FR-CNV-011): the title from the description, the body's headings and paragraphs in order, the nested
 * section depth as heading levels, and the base64 pictures decoded for the layout.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Fb2Test {
    private fun png(): ByteArray {
        val bitmap = createBitmap(10, 5, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    /**
     * The book with [picture] as its `cover.png` binary. The base64 is put in after the indent is removed: wrapped base64 has lines with no
     * indent, which would stop the indent from being removed from the rest of the document.
     */
    private fun fb2(picture: ByteArray): ByteArray = """
        <?xml version="1.0" encoding="UTF-8"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
          <description>
            <title-info><book-title>The Small Book</book-title><annotation><p>An annotation, not body text.</p></annotation></title-info>
          </description>
          <body>
            <section>
              <title><p>Part One</p></title>
              <p>First paragraph.</p>
              <image l:href="#cover.png"/>
              <section>
                <title><p>Inner</p></title>
                <p>Second paragraph &amp; more.</p>
              </section>
            </section>
          </body>
          <binary id="cover.png" content-type="image/png">BINARY_BASE64</binary>
        </FictionBook>
        """.trimIndent().replace("BINARY_BASE64", Base64.getMimeEncoder().encodeToString(picture)).toByteArray(Charsets.UTF_8)

    @Test
    fun the_title_comes_from_the_description_and_the_annotation_is_not_body_text() {
        val book = Fb2.parse(fb2(png()))

        assertThat(book.title).isEqualTo("The Small Book")
        assertThat(book.blocks.filterIsInstance<Fb2Block.Paragraph>().map { it.text })
            .doesNotContain("An annotation, not body text.")
    }

    @Test
    fun the_body_comes_in_reading_order_with_headings_levelled_by_section_depth() {
        val blocks = Fb2.parse(fb2(png())).blocks

        assertThat(blocks).containsExactly(
            Fb2Block.Heading("Part One", 1),
            Fb2Block.Paragraph("First paragraph."),
            Fb2Block.Picture("cover.png"),
            Fb2Block.Heading("Inner", 2),
            Fb2Block.Paragraph("Second paragraph & more."),
        ).inOrder()
    }

    @Test
    fun a_binary_picture_is_decoded_to_the_bytes_it_was_written_from() {
        val picture = png()

        val book = Fb2.parse(fb2(picture))

        assertThat(book.pictures.getValue("cover.png").toList()).isEqualTo(picture.toList())
    }

    @Test
    fun the_book_becomes_styled_text_with_its_picture_placed() {
        val text = Fb2.toSpans(Fb2.parse(fb2(png())), maxWidthPt = 400, maxHeightPt = 400)

        assertThat(text.getSpans(0, text.length, ImageSpan::class.java)).hasLength(1)
        assertThat(text.toString()).contains("Part One")
        assertThat(text.toString()).contains("First paragraph.")
    }

    @Test
    fun a_picture_the_book_does_not_hold_is_marked_not_dropped() {
        // The body still points at cover.png, but the binary is now named other.png, so the picture is not in the book.
        val source = fb2(png()).toString(Charsets.UTF_8).replace("id=\"cover.png\"", "id=\"other.png\"").toByteArray(Charsets.UTF_8)
        val book = Fb2.parse(source)

        val text = Fb2.toSpans(book, 400, 400).toString()

        assertThat(text).contains("[image]")
    }

    @Test
    fun each_titled_section_is_an_outline_entry_at_its_level_and_starts_where_its_title_does() {
        val source = """
            <?xml version="1.0" encoding="UTF-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <body>
                <section><title><p>Part One</p></title>
                  <section><title><p>Chapter A</p></title><p>Words.</p></section>
                  <section><title><p>Chapter B</p></title><p>More words.</p></section>
                </section>
                <section><title><p>Part Two</p></title><p>Tail.</p></section>
              </body>
            </FictionBook>
        """.trimIndent().toByteArray()

        val flow = Fb2.toFlow(Fb2.parse(source), maxWidthPt = 400, maxHeightPt = 400)

        assertThat(flow.marks.map { it.title }).containsExactly("Part One", "Chapter A", "Chapter B", "Part Two").inOrder()
        assertThat(flow.marks.map { it.depth }).containsExactly(0, 1, 1, 0).inOrder()
        flow.marks.forEach { mark -> assertThat(flow.text.toString().substring(mark.offset)).startsWith(mark.title) }
    }

    @Test
    fun a_picture_inside_a_paragraph_is_placed_after_that_paragraph_and_not_dropped() {
        val source = """
            <FictionBook xmlns:l="http://www.w3.org/1999/xlink"><body>
              <section><p>Text with <image l:href="#cover.png"/> inside.</p><p>Next.</p></section>
            </body></FictionBook>
        """.trimIndent().toByteArray()

        val blocks = Fb2.parse(source).blocks

        assertThat(blocks).containsExactly(
            Fb2Block.Paragraph("Text with inside."),
            Fb2Block.Picture("cover.png"),
            Fb2Block.Paragraph("Next."),
        ).inOrder()
    }

    @Test
    fun a_book_with_no_titled_section_has_no_outline_entries() {
        val source = "<FictionBook><body><section><p>Words only.</p></section></body></FictionBook>".toByteArray()

        assertThat(Fb2.toFlow(Fb2.parse(source), 400, 400).marks).isEmpty()
    }
}
