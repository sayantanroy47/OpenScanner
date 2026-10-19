// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Bitmap
import android.graphics.Color
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.ImageSpan
import android.text.style.TypefaceSpan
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
 * HTML becomes styled text (FR-CNV-011): the body and nothing else, the platform's headings and lists, `<pre>` kept as monospace lines,
 * and pictures from the document itself or from the lookup it is given.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HtmlFlowTest {
    private fun <T : Any> Spanned.spans(type: Class<T>): List<T> = getSpans(0, length, type).toList()

    private fun pngBase64(): String {
        val bitmap = createBitmap(6, 4, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return Base64.getEncoder().encodeToString(out.toByteArray())
    }

    @Test
    fun the_head_its_title_and_its_styles_and_scripts_are_not_printed() {
        val html = """
            <html><head><title>Page title</title><style>p { color: red }</style><script>var hidden = 1</script></head>
            <body><p>Visible words.</p></body></html>
        """.trimIndent()

        val text = HtmlFlow.toSpans(html).toString()

        assertThat(text).contains("Visible words.")
        assertThat(text).doesNotContain("Page title")
        assertThat(text).doesNotContain("color")
        assertThat(text).doesNotContain("hidden")
    }

    @Test
    fun a_heading_and_a_list_come_through_the_platform_reader() {
        val text = HtmlFlow.toSpans("<body><h1>Heading</h1><ul><li>first item</li><li>second</li></ul></body>")

        assertThat(text.toString()).contains("Heading")
        assertThat(text.spans(BulletSpan::class.java)).isNotEmpty()
    }

    @Test
    fun a_preformatted_block_stays_monospace_with_its_lines_and_spacing() {
        val text = HtmlFlow.toSpans("<body><pre>code  line\nnext line</pre><p>after</p></body>")

        val mono = text.spans(TypefaceSpan::class.java).single { it.family == "monospace" }
        // The block keeps its spaces as no-break spaces, so the text is compared with those read as ordinary spaces.
        val inside = text.substring(text.getSpanStart(mono), text.getSpanEnd(mono)).replace('\u00A0', ' ')
        assertThat(inside).contains("next line")
        assertThat(inside).contains("code  line")
        assertThat(inside).contains("\n")
    }

    @Test
    fun a_picture_inlined_as_a_data_address_is_placed_without_any_other_file() {
        val html = """<body><p>Before</p><img src="data:image/png;base64,${pngBase64()}" alt="blue"/><p>After</p></body>"""

        val text = HtmlFlow.toSpans(html)

        assertThat(text.spans(ImageSpan::class.java)).hasSize(1)
        assertThat(text.toString()).contains("Before")
        assertThat(text.toString()).contains("After")
    }

    @Test
    fun a_picture_the_lookup_knows_is_placed_and_one_it_does_not_is_left_out_quietly() {
        // A real picture: a missing one is left out by design, so it could not show as placed.
        val picture = pictureFromDataUri("data:image/png;base64,${pngBase64()}", maxWidthPt = 480, maxHeightPt = 600)!!
        val html = """<body><img src="known.png"/><img src="unknown.png"/><p>Text</p></body>"""

        val text = HtmlFlow.toSpans(html, PictureLookup { src -> picture.takeIf { src == "known.png" } })

        assertThat(text.spans(ImageSpan::class.java)).hasSize(1)
        assertThat(text.toString()).contains("Text")
    }

    @Test
    fun a_document_with_no_body_is_read_whole() {
        assertThat(HtmlFlow.toSpans("<p>Just a fragment</p>").toString()).contains("Just a fragment")
    }

    @Test
    fun the_charset_a_meta_tag_names_is_the_one_the_bytes_are_read_in() {
        val bytes = "<html><head><meta charset=\"ISO-8859-1\"></head><body>café</body></html>".toByteArray(Charsets.ISO_8859_1)

        assertThat(HtmlFlow.decode(bytes)).contains("café")
    }

    @Test
    fun the_body_is_the_only_part_of_a_document_that_is_taken() {
        assertThat(HtmlFlow.bodyOf("<html><head><title>T</title></head><body class=\"x\">inside</body></html>")).isEqualTo("inside")
        assertThat(HtmlFlow.bodyOf("no body here")).isEqualTo("no body here")
    }

    @Test
    fun the_first_heading_with_any_text_is_the_chapter_title_with_its_entities_resolved() {
        val html = "<body><p>Lead in.</p><h2>   </h2><h3>Tom &amp;  <em>Jerry</em></h3><h1>Later</h1></body>"

        assertThat(HtmlFlow.firstHeading(html)).isEqualTo("Tom & Jerry")
    }

    @Test
    fun a_chapter_with_no_heading_has_no_title_from_its_text() {
        assertThat(HtmlFlow.firstHeading("<body><p>Only a paragraph.</p></body>")).isNull()
        assertThat(HtmlFlow.firstHeading("<body><h1>  </h1></body>")).isNull()
    }
}
