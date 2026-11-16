// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/** The DOCX writer (M5 5.3, FR-CNV-006): the parts, the reading order, the styles, the tables, the figures and the sections. */
class DocxWriterTest {
    private val parts: Map<String, ByteArray> = Fixtures.unzip(DocxWriter.write(Fixtures.document()))

    private fun xml(name: String) = Fixtures.parse(parts.getValue(name))

    private fun body() = Fixtures.elements(xml("word/document.xml"), Fixtures.W_NS, "body").single()

    /** Each body child as `style|text`, `tbl`, or `sectPr`, in order. */
    private fun bodySequence(): List<String> = Fixtures.children(body()).map { child ->
        when (child.localName) {
            "p" -> {
                val style = Fixtures.elements(child, Fixtures.W_NS, "pStyle").firstOrNull()?.getAttribute("w:val")
                    ?.ifEmpty { null } ?: "Normal"
                "$style|" + Fixtures.textOf(child)
            }

            else -> {
                child.localName
            }
        }
    }

    // ---- The package -----------------------------------------------------------------------------------------------

    @Test
    fun every_xml_part_is_well_formed() {
        val xmlParts = parts.filterKeys { it.endsWith(".xml") || it.endsWith(".rels") }
        assertThat(xmlParts).isNotEmpty()
        xmlParts.forEach { (name, bytes) ->
            val document = runCatching { Fixtures.parse(bytes) }.getOrNull()
            assertWithMessage(name).that(document).isNotNull()
        }
    }

    @Test
    fun the_package_has_every_part_a_word_processor_needs() {
        assertThat(parts.keys).containsAtLeast(
            "[Content_Types].xml",
            "_rels/.rels",
            "docProps/core.xml",
            "docProps/app.xml",
            "word/document.xml",
            "word/_rels/document.xml.rels",
            "word/styles.xml",
            "word/numbering.xml",
            "word/media/image1.png",
        )
    }

    @Test
    fun the_content_types_declare_the_document_and_the_png_default() {
        val types = xml("[Content_Types].xml")
        val defaults = Fixtures.elements(types, "http://schemas.openxmlformats.org/package/2006/content-types", "Default")
            .map { it.getAttribute("Extension") }
        assertThat(defaults).containsAtLeast("rels", "xml", "png")
        val overrides = Fixtures.elements(types, "http://schemas.openxmlformats.org/package/2006/content-types", "Override")
            .associate { it.getAttribute("PartName") to it.getAttribute("ContentType") }
        assertThat(overrides["/word/document.xml"]).endsWith("wordprocessingml.document.main+xml")
        assertThat(overrides["/word/styles.xml"]).endsWith("wordprocessingml.styles+xml")
        assertThat(overrides["/word/numbering.xml"]).endsWith("wordprocessingml.numbering+xml")
    }

    @Test
    fun the_root_relationship_points_at_the_document_and_the_properties() {
        val relationships = Fixtures.elements(xml("_rels/.rels"), Fixtures.PKG_REL_NS, "Relationship")
        val byType = relationships.associate { it.getAttribute("Type").substringAfterLast('/') to it.getAttribute("Target") }
        assertThat(byType["officeDocument"]).isEqualTo("word/document.xml")
        assertThat(byType["app.xml"] ?: byType["extended-properties"]).isEqualTo("docProps/app.xml")
    }

    @Test
    fun the_document_relationships_link_styles_numbering_and_each_picture() {
        val relationships = Fixtures.elements(xml("word/_rels/document.xml.rels"), Fixtures.PKG_REL_NS, "Relationship")
        val targets = relationships.associate { it.getAttribute("Id") to it.getAttribute("Target") }
        assertThat(targets["rId1"]).isEqualTo("styles.xml")
        assertThat(targets["rId2"]).isEqualTo("numbering.xml")
        assertThat(targets["rId3"]).isEqualTo("media/image1.png")
    }

    @Test
    fun the_core_properties_carry_the_title_and_the_creation_date() {
        val core = Fixtures.textOf(xml("docProps/core.xml"))
        assertThat(core).contains("Quarterly review")
        assertThat(core).contains("2026-10-17T10:00:00Z")
    }

    // ---- Reading order and text ------------------------------------------------------------------------------------

    @Test
    fun the_body_keeps_the_reading_order_and_drops_the_running_header_and_footer() {
        assertThat(bodySequence()).containsExactly(
            "Heading1|Quarterly review",
            "Normal|Lead in. Regular body text follows.",
            "Heading2|Findings",
            "Normal|Left column text.",
            "Normal|Right column text.",
            "ListParagraph|first item",
            "ListParagraph|second item",
            "ListParagraph|step one",
            "ListParagraph|step two",
            "tbl",
            "Normal|",
            "Normal|",
            "Heading1|Appendix",
            "Normal|Appendix text.",
            "sectPr",
        ).inOrder()
    }

    @Test
    fun the_header_and_the_footer_text_is_not_written() {
        val text = Fixtures.textOf(body())
        assertThat(text).doesNotContain("Company report")
        assertThat(text).doesNotContain("Page 1")
    }

    @Test
    fun a_bold_line_is_a_bold_run_and_a_regular_line_is_not() {
        val runs = Fixtures.elements(body(), Fixtures.W_NS, "r")
        val lead = runs.first { Fixtures.textOf(it) == "Lead in." }
        assertThat(Fixtures.elements(lead, Fixtures.W_NS, "b")).isNotEmpty()
        val regular = runs.first { Fixtures.textOf(it) == "Regular body text follows." }
        assertThat(Fixtures.elements(regular, Fixtures.W_NS, "b")).isEmpty()
    }

    @Test
    fun a_run_of_text_keeps_its_space_and_reads_back_exactly() {
        val paragraph = Fixtures.children(body()).first { Fixtures.textOf(it).startsWith("Lead in.") }
        assertThat(Fixtures.textOf(paragraph)).isEqualTo("Lead in. Regular body text follows.")
    }

    @Test
    fun markup_characters_in_text_are_escaped_and_round_trip() {
        val page = OfficePage(
            index = 0,
            widthPt = 595f,
            heightPt = 842f,
            layout = PageLayout(
                0,
                listOf(LayoutBlock(BlockKind.PARAGRAPH, listOf(Fixtures.line("Tom & Jerry <3 \u0001 ok", 0.1f, 0.1f, 0.5f, 0.12f)))),
                1,
            ),
        )
        val docx = Fixtures.unzip(DocxWriter.write(OfficeDocument("A & B", listOf(page), Fixtures.CREATED)))
        val document = Fixtures.parse(docx.getValue("word/document.xml"))
        val paragraph = Fixtures.elements(document, Fixtures.W_NS, "p").first()
        assertThat(Fixtures.textOf(paragraph)).isEqualTo("Tom & Jerry <3  ok")
    }

    // ---- Styles and lists --------------------------------------------------------------------------------------------

    @Test
    fun the_headings_are_the_built_in_heading_styles_with_outline_levels() {
        val styles = xml("word/styles.xml")
        val heading1 = Fixtures.elements(styles, Fixtures.W_NS, "style").first { it.getAttribute("w:styleId") == "Heading1" }
        assertThat(heading1.getElementsByTagNameNS(Fixtures.W_NS, "name").item(0).let { (it as Element).getAttribute("w:val") })
            .isEqualTo("heading 1")
        assertThat(Fixtures.elements(heading1, Fixtures.W_NS, "outlineLvl").single().getAttribute("w:val")).isEqualTo("0")
        val heading2 = Fixtures.elements(styles, Fixtures.W_NS, "style").first { it.getAttribute("w:styleId") == "Heading2" }
        assertThat(Fixtures.elements(heading2, Fixtures.W_NS, "outlineLvl").single().getAttribute("w:val")).isEqualTo("1")
        assertThat(Fixtures.elements(styles, Fixtures.W_NS, "style").map { it.getAttribute("w:styleId") })
            .containsAtLeast("ListParagraph", "TableGrid", "Normal")
    }

    @Test
    fun a_bullet_list_and_a_numbered_list_use_their_own_numbering_definitions() {
        val paragraphs = Fixtures.children(body()).filter { Fixtures.textOf(it).contains("item") || Fixtures.textOf(it).contains("step") }
            .filter { Fixtures.elements(it, Fixtures.W_NS, "numPr").isNotEmpty() }
        val bullets = paragraphs.filter { Fixtures.textOf(it).endsWith("item") }
        val steps = paragraphs.filter { Fixtures.textOf(it).startsWith("step") }
        assertThat(bullets).hasSize(2)
        assertThat(steps).hasSize(2)
        bullets.forEach { assertThat(numId(it)).isEqualTo("1") }
        steps.forEach { assertThat(numId(it)).isEqualTo("2") }
        // The numbered items sit one level under the bullets, as the analyser found them.
        assertThat(ilvl(steps.first())).isEqualTo("1")
        assertThat(ilvl(bullets.first())).isEqualTo("0")
    }

    @Test
    fun a_numbered_list_after_another_block_starts_its_count_again() {
        val page = OfficePage(
            index = 0,
            widthPt = 595f,
            heightPt = 842f,
            layout = PageLayout(
                0,
                listOf(
                    Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("1. first", 0.1f, 0.1f, 0.4f, 0.12f)),
                    Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("2. second", 0.1f, 0.13f, 0.4f, 0.15f)),
                    Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Between the lists.", 0.1f, 0.2f, 0.6f, 0.22f)),
                    Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("1. again", 0.1f, 0.25f, 0.4f, 0.27f)),
                ),
                1,
            ),
        )
        val parts = Fixtures.unzip(DocxWriter.write(OfficeDocument("Lists", listOf(page), Fixtures.CREATED)))
        val document = Fixtures.parse(parts.getValue("word/document.xml"))
        val numbered = Fixtures.elements(document, Fixtures.W_NS, "p").filter { Fixtures.elements(it, Fixtures.W_NS, "numPr").isNotEmpty() }
        assertThat(numbered.map { numId(it) }).containsExactly("2", "2", "3").inOrder()
        // The second list is defined with its count restarted at 1; the first keeps the definition the numbering part gives it.
        val numbering = Fixtures.parse(parts.getValue("word/numbering.xml"))
        val restarted = Fixtures.elements(numbering, Fixtures.W_NS, "num").first { it.getAttribute("w:numId") == "3" }
        assertThat(Fixtures.elements(restarted, Fixtures.W_NS, "startOverride").single().getAttribute("w:val")).isEqualTo("1")
    }

    @Test
    fun a_right_to_left_paragraph_is_marked_so_Word_sets_it_right_to_left() {
        val page = OfficePage(
            index = 0,
            widthPt = 595f,
            heightPt = 842f,
            layout = PageLayout(
                0,
                listOf(
                    Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("مرحبا بالعالم", 0.1f, 0.1f, 0.6f, 0.12f)),
                    Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Hello world", 0.1f, 0.2f, 0.6f, 0.22f)),
                ),
                1,
            ),
        )
        val document = Fixtures.parse(
            Fixtures.unzip(DocxWriter.write(OfficeDocument("RTL", listOf(page), Fixtures.CREATED))).getValue("word/document.xml"),
        )
        val (arabic, latin) = Fixtures.elements(document, Fixtures.W_NS, "p")
        assertThat(Fixtures.elements(arabic, Fixtures.W_NS, "bidi")).hasSize(1)
        assertThat(Fixtures.elements(arabic, Fixtures.W_NS, "rtl")).hasSize(1)
        assertThat(Fixtures.elements(latin, Fixtures.W_NS, "bidi")).isEmpty()
        assertThat(Fixtures.elements(latin, Fixtures.W_NS, "rtl")).isEmpty()
    }

    private fun numId(paragraph: Element): String =
        Fixtures.elements(paragraph, Fixtures.W_NS, "numId").single().getAttribute("w:val")

    private fun ilvl(paragraph: Element): String =
        Fixtures.elements(paragraph, Fixtures.W_NS, "ilvl").single().getAttribute("w:val")

    @Test
    fun the_numbering_part_defines_a_bullet_list_and_a_decimal_list() {
        val numbering = xml("word/numbering.xml")
        val formats = Fixtures.elements(numbering, Fixtures.W_NS, "numFmt").map { it.getAttribute("w:val") }.toSet()
        assertThat(formats).containsAtLeast("bullet", "decimal")
        val nums = Fixtures.elements(numbering, Fixtures.W_NS, "num").map { it.getAttribute("w:numId") }
        assertThat(nums).containsExactly("1", "2").inOrder()
    }

    // ---- Tables ------------------------------------------------------------------------------------------------------

    @Test
    fun a_table_is_a_grid_with_one_column_per_widest_row_and_pads_the_short_row() {
        val table = Fixtures.elements(body(), Fixtures.W_NS, "tbl").single()
        assertThat(Fixtures.elements(table, Fixtures.W_NS, "gridCol")).hasSize(3)
        val rows = Fixtures.elements(table, Fixtures.W_NS, "tr")
        assertThat(rows).hasSize(3)
        rows.forEach { row -> assertThat(Fixtures.elements(row, Fixtures.W_NS, "tc")).hasSize(3) }
        val cells = rows.map { row -> Fixtures.elements(row, Fixtures.W_NS, "tc").map { Fixtures.textOf(it) } }
        assertThat(cells[0]).containsExactly("Item", "Qty", "Price").inOrder()
        assertThat(cells[1]).containsExactly("Widget", "3", "9.00").inOrder()
        assertThat(cells[2]).containsExactly("Gadget", "1", "").inOrder()
    }

    @Test
    fun the_table_style_is_the_grid_style_defined_in_the_styles_part() {
        val table = Fixtures.elements(body(), Fixtures.W_NS, "tbl").single()
        assertThat(Fixtures.elements(table, Fixtures.W_NS, "tblStyle").single().getAttribute("w:val")).isEqualTo("TableGrid")
    }

    // ---- Figures -----------------------------------------------------------------------------------------------------

    @Test
    fun a_figure_is_an_inline_picture_related_to_its_media_part() {
        val blip = Fixtures.elements(body(), Fixtures.A_NS, "blip").single()
        val rId = blip.getAttributeNS(Fixtures.R_NS, "embed")
        assertThat(rId).isEqualTo("rId3")
        val png = parts.getValue("word/media/image1.png")
        val decoded = ImageIO.read(ByteArrayInputStream(png))
        assertThat(decoded.width).isEqualTo(4)
        assertThat(decoded.height).isEqualTo(2)
        val extent = Fixtures.elements(body(), "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing", "extent").single()
        assertThat(extent.getAttribute("cx").toLong()).isGreaterThan(0L)
        assertThat(extent.getAttribute("cy").toLong()).isGreaterThan(0L)
    }

    @Test
    fun a_picture_on_a_page_of_two_columns_is_no_wider_than_one_column() {
        // The fixture's first page has two columns and a figure 0.4 of the page wide (238 pt); a column is (595 - 144 - 36) / 2 pt.
        val extent = Fixtures.elements(body(), "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing", "extent").single()
        val column = ((595f - 144f - 36f) / 2f * 12700).toLong()
        assertThat(extent.getAttribute("cx").toLong()).isAtMost(column)
    }

    @Test
    fun the_picture_is_the_same_bytes_that_were_given() {
        val expected = Fixtures.document().pages[0].pictures.values.single().png
        assertThat(parts.getValue("word/media/image1.png")).isEqualTo(expected)
    }

    @Test
    fun a_figure_with_no_picture_keeps_its_words_as_a_paragraph() {
        val withoutPicture = Fixtures.document().let { doc ->
            val first = doc.pages[0]
            listOf(OfficePage(first.index, first.widthPt, first.heightPt, first.layout)) + doc.pages.drop(1)
        }
        val written = Fixtures.unzip(DocxWriter.write(OfficeDocument("t", withoutPicture, Fixtures.CREATED)))
        assertThat(written.keys).doesNotContain("word/media/image1.png")
        assertThat(Fixtures.textOf(Fixtures.parse(written.getValue("word/document.xml")))).contains("Chart label")
    }

    // ---- Pages and sections ------------------------------------------------------------------------------------------

    @Test
    fun each_page_is_its_own_section_and_the_last_page_closes_the_body() {
        val sections = Fixtures.elements(body(), Fixtures.W_NS, "sectPr")
        assertThat(sections).hasSize(2)
        // The first page's section lives in the paragraph that ends it; the last page's is the body's own.
        assertThat(Fixtures.children(body()).last().localName).isEqualTo("sectPr")
    }

    @Test
    fun a_two_column_page_keeps_its_two_columns_and_a_one_column_page_has_one() {
        val columns = Fixtures.elements(body(), Fixtures.W_NS, "cols").map { it.getAttribute("w:num") }
        assertThat(columns).containsExactly("2", "1").inOrder()
    }

    @Test
    fun a_page_has_its_own_size_in_twips() {
        val sizes = Fixtures.elements(body(), Fixtures.W_NS, "pgSz").map { it.getAttribute("w:w") to it.getAttribute("w:h") }
        assertThat(sizes.first()).isEqualTo("11900" to "16840")
    }

    @Test
    fun the_document_has_one_margin_of_one_inch_on_every_side() {
        Fixtures.elements(body(), Fixtures.W_NS, "pgMar").forEach {
            assertThat(it.getAttribute("w:left")).isEqualTo("1440")
            assertThat(it.getAttribute("w:top")).isEqualTo("1440")
        }
    }

    @Test
    fun a_document_with_one_page_has_only_its_body_section() {
        val page = Fixtures.document().pages[1]
        val written = Fixtures.unzip(DocxWriter.write(OfficeDocument("one", listOf(page), Fixtures.CREATED)))
        val sections = Fixtures.elements(Fixtures.parse(written.getValue("word/document.xml")), Fixtures.W_NS, "sectPr")
        assertThat(sections).hasSize(1)
    }

    @Test
    fun a_list_item_marker_is_not_written_twice() {
        val texts = Fixtures.elements(body(), Fixtures.W_NS, "t").map { it.textContent }
        assertThat(texts.none { it.startsWith("•") }).isTrue()
        assertThat(texts.none { it.startsWith("1.") || it.startsWith("2.") }).isTrue()
    }
}
