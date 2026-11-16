// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import kotlin.math.abs

/** The PPTX writer (M5 5.3, FR-CNV-008): one slide per page, every block where it was on the page. */
class PptxWriterTest {
    private val document = Fixtures.document()
    private val parts: Map<String, ByteArray> = Fixtures.unzip(PptxWriter.write(document))

    private fun xml(name: String) = Fixtures.parse(parts.getValue(name))

    private fun slide(number: Int) = xml("ppt/slides/slide$number.xml")

    /** The text boxes of a slide (`p:sp`), in the order written. */
    private fun shapes(number: Int): List<Element> = Fixtures.elements(slide(number), Fixtures.P_NS, "sp")

    private fun textOf(shape: Element): String =
        Fixtures.elements(shape, Fixtures.A_NS, "t").joinToString("\n") { it.textContent }

    @Test
    fun a_line_that_reads_right_to_left_is_right_aligned_and_marked_so_and_a_latin_line_is_not() {
        val page = OfficePage(
            index = 0,
            widthPt = Fixtures.PAGE_WIDTH,
            heightPt = Fixtures.PAGE_HEIGHT,
            layout = PageLayout(
                0,
                listOf(
                    Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("مرحبا بالعالم", 0.1f, 0.1f, 0.6f, 0.12f)),
                    Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Hello world", 0.1f, 0.2f, 0.6f, 0.22f)),
                ),
                1,
            ),
        )
        val slide = Fixtures.parse(
            Fixtures.unzip(PptxWriter.write(OfficeDocument("RTL", listOf(page), Fixtures.CREATED))).getValue("ppt/slides/slide1.xml"),
        )

        val marked = Fixtures.elements(slide, Fixtures.A_NS, "pPr")
        assertThat(marked).hasSize(1)
        assertThat(marked.single().getAttribute("rtl")).isEqualTo("1")
        assertThat(marked.single().getAttribute("algn")).isEqualTo("r")
    }

    // ---- The package -----------------------------------------------------------------------------------------------

    @Test
    fun every_xml_part_is_well_formed() {
        val xmlParts = parts.filterKeys { it.endsWith(".xml") || it.endsWith(".rels") }
        assertThat(xmlParts).isNotEmpty()
        xmlParts.forEach { (name, bytes) ->
            assertWithMessage(name).that(runCatching { Fixtures.parse(bytes) }.isSuccess).isTrue()
        }
    }

    @Test
    fun the_package_has_every_part_a_presentation_program_looks_for() {
        assertThat(parts.keys).containsAtLeast(
            "[Content_Types].xml",
            "_rels/.rels",
            "docProps/core.xml",
            "docProps/app.xml",
            "ppt/presentation.xml",
            "ppt/_rels/presentation.xml.rels",
            "ppt/presProps.xml",
            "ppt/viewProps.xml",
            "ppt/tableStyles.xml",
            "ppt/slideMasters/slideMaster1.xml",
            "ppt/slideMasters/_rels/slideMaster1.xml.rels",
            "ppt/slideLayouts/slideLayout1.xml",
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
            "ppt/theme/theme1.xml",
            "ppt/slides/slide1.xml",
            "ppt/slides/slide2.xml",
            "ppt/slides/_rels/slide1.xml.rels",
            "ppt/media/image1.png",
        )
    }

    @Test
    fun the_root_relationship_points_at_the_presentation() {
        val relationships = Fixtures.elements(xml("_rels/.rels"), Fixtures.PKG_REL_NS, "Relationship")
        assertThat(relationships.single { it.getAttribute("Id") == "rId1" }.getAttribute("Target"))
            .isEqualTo("ppt/presentation.xml")
    }

    @Test
    fun the_content_types_declare_each_slide_and_the_presentation() {
        val overrides = Fixtures.elements(
            xml("[Content_Types].xml"),
            "http://schemas.openxmlformats.org/package/2006/content-types",
            "Override",
        ).associate { it.getAttribute("PartName") to it.getAttribute("ContentType") }
        assertThat(overrides["/ppt/presentation.xml"]).endsWith("presentationml.presentation.main+xml")
        assertThat(overrides["/ppt/slides/slide1.xml"]).endsWith("presentationml.slide+xml")
        assertThat(overrides["/ppt/slides/slide2.xml"]).endsWith("presentationml.slide+xml")
        assertThat(overrides["/ppt/slideMasters/slideMaster1.xml"]).endsWith("presentationml.slideMaster+xml")
        assertThat(overrides["/ppt/theme/theme1.xml"]).endsWith("theme+xml")
    }

    @Test
    fun the_core_properties_carry_the_title_and_the_creation_date() {
        val core = parts.getValue("docProps/core.xml").toString(Charsets.UTF_8)
        assertThat(core).contains("<dc:title>${Fixtures.TITLE}</dc:title>")
        assertThat(core).contains("<dcterms:created xsi:type=\"dcterms:W3CDTF\">${Fixtures.CREATED}</dcterms:created>")
    }

    @Test
    fun the_same_document_is_the_same_bytes_every_time() {
        assertThat(PptxWriter.write(document).contentEquals(PptxWriter.write(document))).isTrue()
    }

    // ---- Slides ----------------------------------------------------------------------------------------------------

    @Test
    fun there_is_one_slide_per_page_in_order() {
        val slides = Fixtures.elements(xml("ppt/presentation.xml"), Fixtures.P_NS, "sldId")
        assertThat(slides).hasSize(document.pages.size)
        val rels = Fixtures.elements(xml("ppt/_rels/presentation.xml.rels"), Fixtures.PKG_REL_NS, "Relationship")
        val slideTargets = slides.map { id ->
            rels.single { it.getAttribute("Id") == id.getAttribute("r:id") }.getAttribute("Target")
        }
        assertThat(slideTargets).containsExactly("slides/slide1.xml", "slides/slide2.xml").inOrder()
    }

    @Test
    fun each_slide_is_wired_to_the_blank_layout() {
        val rels = Fixtures.elements(xml("ppt/slides/_rels/slide1.xml.rels"), Fixtures.PKG_REL_NS, "Relationship")
        val layout = rels.single { it.getAttribute("Id") == "rId1" }
        assertThat(layout.getAttribute("Target")).isEqualTo("../slideLayouts/slideLayout1.xml")
        assertThat(layout.getAttribute("Type")).endsWith("/slideLayout")
    }

    @Test
    fun the_slide_is_sixteen_by_nine_wide_and_as_tall_as_the_first_page_shape() {
        val size = Fixtures.elements(xml("ppt/presentation.xml"), Fixtures.P_NS, "sldSz").single()
        val width = size.getAttribute("cx").toLong()
        val height = size.getAttribute("cy").toLong()
        assertThat(width).isEqualTo(12192000L)
        // A4 portrait: the slide is taller than it is wide, and close to the page's own shape (842 / 595).
        assertThat(height).isGreaterThan(width)
        assertThat(abs(height - width * 842.0 / 595.0)).isLessThan(1000.0)
    }

    @Test
    fun a_very_tall_page_is_fitted_to_the_tallest_slide_the_writer_allows() {
        val tall = OfficeDocument(
            "tall",
            listOf(
                OfficePage(
                    index = 0,
                    widthPt = 100f,
                    heightPt = 1000f,
                    layout = PageLayout(0, listOf(Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("x", 0.1f, 0.1f, 0.5f, 0.12f))), 1),
                ),
            ),
            Fixtures.CREATED,
        )
        val written = Fixtures.unzip(PptxWriter.write(tall))
        val size = Fixtures.elements(Fixtures.parse(written.getValue("ppt/presentation.xml")), Fixtures.P_NS, "sldSz").single()
        assertThat(size.getAttribute("cy")).isEqualTo("24384000")
    }

    @Test
    fun a_very_wide_page_is_fitted_to_the_flattest_slide_the_writer_allows() {
        val wide = OfficeDocument(
            "wide",
            listOf(
                OfficePage(
                    index = 0,
                    widthPt = 1000f,
                    heightPt = 100f,
                    layout = PageLayout(0, listOf(Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("x", 0.1f, 0.1f, 0.5f, 0.12f))), 1),
                ),
            ),
            Fixtures.CREATED,
        )
        val written = Fixtures.unzip(PptxWriter.write(wide))
        val size = Fixtures.elements(Fixtures.parse(written.getValue("ppt/presentation.xml")), Fixtures.P_NS, "sldSz").single()
        assertThat(size.getAttribute("cy")).isEqualTo("6096000")
    }

    // ---- Text ------------------------------------------------------------------------------------------------------

    @Test
    fun the_text_boxes_follow_the_reading_order_and_leave_out_the_header_and_footer() {
        val texts = shapes(1).map { textOf(it) }
        // Nine blocks are text boxes: two headings, four paragraph blocks and four list items, minus the table and the picture.
        assertThat(texts).hasSize(9)
        assertThat(texts.first()).isEqualTo("Quarterly review")
        assertThat(texts.joinToString("\n")).doesNotContain("Company report")
        assertThat(texts.joinToString("\n")).doesNotContain("Page 1")
    }

    @Test
    fun a_block_is_one_paragraph_whose_lines_join_into_one_sentence() {
        val lead = shapes(1)[1]
        assertThat(Fixtures.elements(lead, Fixtures.A_NS, "p")).hasSize(1)
        assertThat(Fixtures.elements(lead, Fixtures.A_NS, "t").joinToString("") { it.textContent })
            .isEqualTo("Lead in. Regular body text follows.")
    }

    @Test
    fun the_slides_language_is_the_document_language_and_its_script_fonts_are_set() {
        val arabic = OfficeDocument(
            title = "T",
            pages = listOf(
                OfficePage(
                    index = 0,
                    widthPt = 595f,
                    heightPt = 842f,
                    layout = PageLayout(
                        0,
                        listOf(Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("مرحبا بالعالم", 0.1f, 0.1f, 0.9f, 0.13f))),
                        1,
                    ),
                ),
            ),
            created = "2026-10-17T10:00:00Z",
            language = "ar",
        )
        val written = Fixtures.unzip(PptxWriter.write(arabic))
        assertThat(String(written.getValue("ppt/theme/theme1.xml"), Charsets.UTF_8)).contains("<a:cs typeface=\"Arial\"/>")
        assertThat(String(written.getValue("ppt/slides/slide1.xml"), Charsets.UTF_8)).contains("lang=\"ar\"")
    }

    @Test
    fun a_list_marker_is_kept_on_the_slide_as_it_was_written() {
        val texts = shapes(1).map { textOf(it) }
        assertThat(texts).containsAtLeast("• first item", "1. step one")
    }

    @Test
    fun a_bold_line_is_a_bold_run_and_no_other_run_is_bold() {
        val bold = Fixtures.elements(slide(1), Fixtures.A_NS, "rPr").filter { it.getAttribute("b") == "1" }
        assertThat(bold).hasSize(1)
        assertThat(Fixtures.elements(bold.single().parentNode!!, Fixtures.A_NS, "t").single().textContent).isEqualTo("Lead in.")
    }

    @Test
    fun the_text_size_is_within_the_range_a_slide_reads_at() {
        val sizes = Fixtures.elements(slide(1), Fixtures.A_NS, "rPr").map { it.getAttribute("sz").toInt() }
        assertThat(sizes).isNotEmpty()
        assertThat(sizes.all { it in 800..6000 }).isTrue()
    }

    @Test
    fun the_text_boxes_do_not_autofit_and_are_not_filled() {
        val box = shapes(1).first()
        assertThat(Fixtures.elements(box, Fixtures.A_NS, "noAutofit")).hasSize(1)
        assertThat(Fixtures.elements(box, Fixtures.A_NS, "noFill")).hasSize(1)
    }

    @Test
    fun the_second_slide_has_its_own_heading_and_paragraph() {
        val texts = shapes(2).map { textOf(it) }
        assertThat(texts).containsExactly("Appendix", "Appendix text.").inOrder()
    }

    // ---- Tables ----------------------------------------------------------------------------------------------------

    @Test
    fun a_table_is_a_graphic_frame_with_one_column_per_widest_row() {
        val frames = Fixtures.elements(slide(1), Fixtures.P_NS, "graphicFrame")
        assertThat(frames).hasSize(1)
        assertThat(Fixtures.elements(frames.single(), Fixtures.A_NS, "gridCol")).hasSize(3)
        assertThat(Fixtures.elements(frames.single(), Fixtures.A_NS, "tr")).hasSize(3)
    }

    @Test
    fun a_short_row_has_an_empty_last_cell_with_no_text() {
        val rows = Fixtures.elements(slide(1), Fixtures.A_NS, "tr")
        val cells = Fixtures.elements(rows[2], Fixtures.A_NS, "tc")
        assertThat(cells).hasSize(3)
        assertThat(Fixtures.elements(cells[2], Fixtures.A_NS, "t")).isEmpty()
        assertThat(Fixtures.elements(cells[2], Fixtures.A_NS, "endParaRPr")).hasSize(1)
        assertThat(Fixtures.elements(cells[0], Fixtures.A_NS, "t").single().textContent).isEqualTo("Gadget")
    }

    @Test
    fun the_table_cells_read_back_in_order() {
        val rows = Fixtures.elements(slide(1), Fixtures.A_NS, "tr")
        val first = Fixtures.elements(rows[0], Fixtures.A_NS, "t").map { it.textContent }
        assertThat(first).containsExactly("Item", "Qty", "Price").inOrder()
    }

    @Test
    fun a_table_block_with_no_lines_is_not_written() {
        val empty = OfficePage(
            index = 0,
            widthPt = 595f,
            heightPt = 842f,
            layout = PageLayout(0, listOf(Fixtures.block(BlockKind.TABLE)), 1),
        )
        val written = Fixtures.unzip(PptxWriter.write(OfficeDocument("empty", listOf(empty), Fixtures.CREATED)))
        val frames = Fixtures.elements(Fixtures.parse(written.getValue("ppt/slides/slide1.xml")), Fixtures.P_NS, "graphicFrame")
        assertThat(frames).isEmpty()
    }

    // ---- Pictures --------------------------------------------------------------------------------------------------

    @Test
    fun a_figure_is_a_picture_related_to_its_media_part() {
        val pictures = Fixtures.elements(slide(1), Fixtures.P_NS, "pic")
        assertThat(pictures).hasSize(1)
        val embed = Fixtures.elements(pictures.single(), Fixtures.A_NS, "blip").single().getAttribute("r:embed")
        val rels = Fixtures.elements(xml("ppt/slides/_rels/slide1.xml.rels"), Fixtures.PKG_REL_NS, "Relationship")
        val target = rels.single { it.getAttribute("Id") == embed }
        assertThat(target.getAttribute("Target")).isEqualTo("../media/image1.png")
        assertThat(target.getAttribute("Type")).endsWith("/image")
    }

    @Test
    fun the_media_part_is_the_same_bytes_as_the_picture_that_was_given() {
        val picture = document.pages[0].pictures.values.single()
        assertThat(parts.getValue("ppt/media/image1.png").contentEquals(picture.png)).isTrue()
    }

    @Test
    fun a_picture_keeps_its_shape_and_is_as_wide_as_its_box_allows() {
        val extent = Fixtures.elements(Fixtures.elements(slide(1), Fixtures.P_NS, "pic").single(), Fixtures.A_NS, "ext").first()
        val cx = extent.getAttribute("cx").toLong()
        val cy = extent.getAttribute("cy").toLong()
        // The figure's box is 0.4 of the slide's width, and the picture is 4 by 2 pixels, so it is twice as wide as it is tall.
        assertThat(abs(cx - 4876800L)).isLessThan(10L)
        assertThat(abs(cy - cx / 2)).isLessThan(10L)
    }

    @Test
    fun a_figure_with_no_picture_keeps_its_words_in_a_text_box() {
        val withoutPicture = OfficePage(
            index = 0,
            widthPt = 595f,
            heightPt = 842f,
            layout = document.pages[0].layout,
        )
        val written = Fixtures.unzip(PptxWriter.write(OfficeDocument("no pictures", listOf(withoutPicture), Fixtures.CREATED)))
        val slide = Fixtures.parse(written.getValue("ppt/slides/slide1.xml"))
        assertThat(Fixtures.elements(slide, Fixtures.P_NS, "pic")).isEmpty()
        val texts = Fixtures.elements(slide, Fixtures.P_NS, "sp").map { textOf(it) }
        assertThat(texts).contains("Chart label")
        assertThat(texts).hasSize(10)
    }

    @Test
    fun shape_ids_are_unique_on_a_slide() {
        val ids = Fixtures.elements(slide(1), Fixtures.P_NS, "cNvPr")
            .map { it.getAttribute("id") }
            .filter { it.isNotEmpty() && it != "1" }
        assertThat(ids.toSet()).hasSize(ids.size)
    }
}
