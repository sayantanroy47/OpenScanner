// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.export

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The hOCR and ALTO writers (M3 5.2, FR-OCR-015). The output is parsed back as a DOM and its structure checked against what
 * the formats require: the element nesting, the namespaces, the attributes a reader needs, and integer pixel positions.
 */
class OcrExportsTest {
    private fun word(text: String, x0: Float, y0: Float, x1: Float, y1: Float, confidence: Float = 0.95f) = OcrWord(
        text = text,
        corners = listOf(Point(x0, y0), Point(x1, y0), Point(x1, y1), Point(x0, y1)),
        confidence = confidence,
    )

    private fun page(vararg lines: OcrLine, pageId: String = "p1") = OcrPageResult(
        pageId = pageId,
        lines = lines.toList(),
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
    )

    private val twoBlocks = page(
        OcrLine(listOf(word("Hello", 0.1f, 0.1f, 0.2f, 0.12f), word("world", 0.21f, 0.1f, 0.3f, 0.12f)), blockIndex = 0),
        OcrLine(listOf(word("Second", 0.1f, 0.2f, 0.2f, 0.22f)), blockIndex = 0),
        OcrLine(listOf(word("Sidebar", 0.6f, 0.1f, 0.8f, 0.12f, confidence = 0.5f)), blockIndex = 1),
    )

    private fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filter { it.nodeType == Node.ELEMENT_NODE }.map { it as Element }

    private fun Element.attr(name: String): String = getAttribute(name)

    private fun Element.hasClass(name: String): Boolean = attr("class").split(" ").contains(name)

    private fun Element.descendants(): List<Element> {
        val out = ArrayList<Element>()
        fun walk(node: Element) {
            node.children().forEach {
                out += it
                walk(it)
            }
        }
        walk(this)
        return out
    }

    // ----------------------------------------------------------------- hOCR

    @Test
    fun hocr_is_well_formed_xhtml_with_the_ocr_capabilities_declared() {
        val xml = HocrWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400)))

        val root = parse(xml).documentElement

        assertThat(root.localName).isEqualTo("html")
        assertThat(root.namespaceURI).isEqualTo("http://www.w3.org/1999/xhtml")
        val meta = root.descendants().single { it.localName == "meta" && it.attr("name") == "ocr-capabilities" }
        assertThat(meta.attr("content")).contains("ocrx_word")
    }

    @Test
    fun each_page_block_paragraph_line_and_word_is_nested_as_hocr_requires() {
        val root = parse(HocrWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400)))).documentElement

        val page = root.descendants().single { it.hasClass("ocr_page") }
        val blocks = page.children().filter { it.hasClass("ocr_carea") }
        assertThat(blocks).hasSize(2)
        val firstParagraph = blocks.first().children().single { it.hasClass("ocr_par") }
        val lines = firstParagraph.children().filter { it.hasClass("ocr_line") }
        assertThat(lines).hasSize(2)
        assertThat(lines.first().children().filter { it.hasClass("ocrx_word") }.map { it.textContent })
            .containsExactly("Hello", "world").inOrder()
    }

    @Test
    fun word_boxes_are_pixels_of_the_page_and_carry_the_confidence_as_x_wconf() {
        val root = parse(HocrWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400)))).documentElement

        val sidebar = root.descendants().single { it.hasClass("ocrx_word") && it.textContent == "Sidebar" }
        assertThat(sidebar.attr("title")).isEqualTo("bbox 600 140 800 168; x_wconf 50")
        assertThat(root.descendants().single { it.hasClass("ocr_page") }.attr("title")).isEqualTo("bbox 0 0 1000 1400")
    }

    @Test
    fun a_word_without_a_box_is_left_out_rather_than_placed_at_the_origin() {
        val result = page(OcrLine(listOf(word("kept", 0.1f, 0.1f, 0.2f, 0.12f), OcrWord("lost", emptyList(), 0.9f))))

        val words = parse(HocrWriter.write(listOf(OcrExportPage(result, 500, 500)))).documentElement.descendants()
            .filter { it.hasClass("ocrx_word") }

        assertThat(words.map { it.textContent }).containsExactly("kept")
    }

    @Test
    fun a_block_with_no_usable_word_is_left_out_entirely() {
        val result = page(
            OcrLine(listOf(OcrWord("ghost", emptyList(), 0.9f)), blockIndex = 0),
            OcrLine(listOf(word("real", 0.1f, 0.1f, 0.2f, 0.12f)), blockIndex = 1),
        )

        val blocks = parse(HocrWriter.write(listOf(OcrExportPage(result, 500, 500)))).documentElement.descendants()
            .filter { it.hasClass("ocr_carea") }

        assertThat(blocks).hasSize(1)
    }

    @Test
    fun a_word_with_markup_characters_is_escaped_so_it_cannot_break_the_document() {
        val result = page(OcrLine(listOf(word("A&B<\"x\">", 0.1f, 0.1f, 0.2f, 0.12f))))

        val text = parse(HocrWriter.write(listOf(OcrExportPage(result, 500, 500)))).documentElement.descendants()
            .single { it.hasClass("ocrx_word") }.textContent

        assertThat(text).isEqualTo("A&B<\"x\">")
    }

    @Test
    fun several_pages_each_get_their_own_ocr_page() {
        val xml = HocrWriter.write(listOf(OcrExportPage(twoBlocks, 100, 100), OcrExportPage(twoBlocks, 100, 100)))

        val pages = parse(xml).documentElement.descendants().filter { it.hasClass("ocr_page") }

        assertThat(pages.map { it.attr("id") }).containsExactly("page_1", "page_2").inOrder()
    }

    // ----------------------------------------------------------------- ALTO

    @Test
    fun alto_root_is_the_version_four_namespace_with_description_styles_then_layout() {
        val root = parse(AltoWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400, imageName = "scan.jpg")))).documentElement

        assertThat(root.localName).isEqualTo("alto")
        assertThat(root.namespaceURI).isEqualTo(AltoWriter.NAMESPACE)
        assertThat(root.children().map { it.localName }).containsExactly("Description", "Styles", "Layout").inOrder()
        val description = root.children().first()
        assertThat(description.children().first { it.localName == "MeasurementUnit" }.textContent).isEqualTo("pixel")
        assertThat(description.children().first { it.localName == "sourceImageInformation" }.textContent).isEqualTo("scan.jpg")
    }

    @Test
    fun alto_nests_page_print_space_text_block_text_line_and_string() {
        val root = parse(AltoWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400)))).documentElement

        val page = root.children().single { it.localName == "Layout" }.children().single()
        assertThat(page.localName).isEqualTo("Page")
        assertThat(page.attr("WIDTH")).isEqualTo("1000")
        assertThat(page.attr("HEIGHT")).isEqualTo("1400")
        val printSpace = page.children().single()
        assertThat(printSpace.localName).isEqualTo("PrintSpace")
        val blocks = printSpace.children().filter { it.localName == "TextBlock" }
        assertThat(blocks).hasSize(2)
        val lines = blocks.first().children().filter { it.localName == "TextLine" }
        assertThat(lines).hasSize(2)
        assertThat(lines.first().children().map { it.localName }).containsExactly("String", "SP", "String").inOrder()
    }

    @Test
    fun alto_strings_carry_content_confidence_and_integer_positions() {
        val root = parse(AltoWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400)))).documentElement

        val hello = root.descendants().single { it.localName == "String" && it.attr("CONTENT") == "Hello" }
        assertThat(hello.attr("WC")).isEqualTo("0.95")
        assertThat(hello.attr("HPOS")).isEqualTo("100")
        assertThat(hello.attr("VPOS")).isEqualTo("140")
        assertThat(hello.attr("WIDTH")).isEqualTo("100")
        assertThat(hello.attr("HEIGHT")).isEqualTo("28")
        root.descendants().filter { it.localName == "String" }.forEach { s ->
            listOf("HPOS", "VPOS", "WIDTH", "HEIGHT").forEach { name -> assertThat(s.attr(name).toIntOrNull()).isNotNull() }
        }
    }

    @Test
    fun alto_text_is_escaped_and_reads_back_unchanged() {
        val result = page(OcrLine(listOf(word("Tom&Jerry", 0.1f, 0.1f, 0.4f, 0.12f))))

        val content = parse(AltoWriter.write(listOf(OcrExportPage(result, 500, 500)))).documentElement.descendants()
            .single { it.localName == "String" }.attr("CONTENT")

        assertThat(content).isEqualTo("Tom&Jerry")
    }

    @Test
    fun alto_has_one_page_per_export_page_and_the_positions_stay_inside_the_page() {
        val xml = AltoWriter.write(listOf(OcrExportPage(twoBlocks, 1000, 1400), OcrExportPage(twoBlocks, 800, 600)))

        val pages = parse(xml).documentElement.descendants().filter { it.localName == "Page" }

        assertThat(pages.map { it.attr("PHYSICAL_IMG_NR") }).containsExactly("1", "2").inOrder()
        val second = pages[1]
        val widthLimit = second.attr("WIDTH").toInt()
        second.descendants().filter { it.localName == "String" }.forEach { s ->
            assertThat(s.attr("HPOS").toInt() + s.attr("WIDTH").toInt()).isAtMost(widthLimit)
        }
    }

    @Test
    fun a_page_with_no_text_still_has_a_valid_empty_print_space() {
        val root = parse(AltoWriter.write(listOf(OcrExportPage(OcrPageResult.empty("p", "en", "t", "1"), 100, 100)))).documentElement

        val printSpace = root.descendants().single { it.localName == "PrintSpace" }
        assertThat(printSpace.children()).isEmpty()
    }
}
