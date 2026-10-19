// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.math.abs

/** The structured text as JSON (M5 5.3, FR-CNV-009): the schema, the page and block types, boxes, lines and tables. */
class StructuredJsonTest {
    private val document = Fixtures.document()
    private val root: JsonObject = Json.parseToJsonElement(StructuredJson.write(document)).jsonObject
    private val pages: JsonArray get() = root.getValue("pages").jsonArray
    private val page1Blocks: JsonArray get() = pages[0].jsonObject.getValue("blocks").jsonArray

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.box(key: String): List<Double> = getValue(key).jsonArray.map { it.jsonPrimitive.double }

    private fun close(actual: Double, expected: Double) = abs(actual - expected) < TOLERANCE

    // ---- The document -----------------------------------------------------------------------------------------------

    @Test
    fun the_root_names_its_schema_and_version_and_describes_the_document() {
        assertThat(root.str("schema")).isEqualTo(StructuredJson.SCHEMA)
        assertThat(root.getValue("version").jsonPrimitive.int).isEqualTo(StructuredJson.VERSION)
        assertThat(root.str("title")).isEqualTo(Fixtures.TITLE)
        assertThat(root.str("language")).isEqualTo("en")
        assertThat(root.str("created")).isEqualTo(Fixtures.CREATED)
        assertThat(root.getValue("pageCount").jsonPrimitive.int).isEqualTo(2)
    }

    @Test
    fun the_pages_are_numbered_from_one_in_order_with_their_size_and_columns() {
        assertThat(pages).hasSize(2)
        val first = pages[0].jsonObject
        assertThat(first.getValue("page").jsonPrimitive.int).isEqualTo(1)
        assertThat(first.getValue("width").jsonPrimitive.double).isWithin(0.01).of(Fixtures.PAGE_WIDTH.toDouble())
        assertThat(first.getValue("height").jsonPrimitive.double).isWithin(0.01).of(Fixtures.PAGE_HEIGHT.toDouble())
        assertThat(first.getValue("columns").jsonPrimitive.int).isEqualTo(2)
        assertThat(pages[1].jsonObject.getValue("page").jsonPrimitive.int).isEqualTo(2)
    }

    @Test
    fun the_output_ends_with_a_newline_and_is_pretty_printed() {
        val text = StructuredJson.write(document)
        assertThat(text).endsWith("\n")
        assertThat(text.lines().size).isGreaterThan(20)
    }

    @Test
    fun the_same_document_is_the_same_text_every_time() {
        assertThat(StructuredJson.write(document)).isEqualTo(StructuredJson.write(document))
    }

    // ---- Blocks ----------------------------------------------------------------------------------------------------

    @Test
    fun every_block_of_the_page_is_kept_in_reading_order_with_its_type_headers_and_footers_included() {
        val types = page1Blocks.map { it.jsonObject.str("type") }
        assertThat(types).containsExactly(
            "header", "heading", "paragraph", "heading", "paragraph", "paragraph",
            "list_item", "list_item", "list_item", "list_item", "table", "figure", "footer",
        ).inOrder()
    }

    @Test
    fun a_heading_has_its_level_from_one_to_three() {
        val heading = page1Blocks[1].jsonObject
        assertThat(heading.str("text")).isEqualTo(Fixtures.TITLE)
        assertThat(heading.getValue("level").jsonPrimitive.int).isEqualTo(1)
        assertThat(page1Blocks[3].jsonObject.getValue("level").jsonPrimitive.int).isEqualTo(2)
    }

    @Test
    fun a_list_item_has_its_depth_and_whether_it_is_ordered() {
        val bullet = page1Blocks[6].jsonObject
        assertThat(bullet.getValue("ordered").jsonPrimitive.boolean).isFalse()
        assertThat(bullet.getValue("level").jsonPrimitive.int).isEqualTo(0)
        val numbered = page1Blocks[8].jsonObject
        assertThat(numbered.getValue("ordered").jsonPrimitive.boolean).isTrue()
        assertThat(numbered.getValue("level").jsonPrimitive.int).isEqualTo(1)
    }

    @Test
    fun a_list_item_text_keeps_its_marker_as_it_was_read() {
        assertThat(page1Blocks[6].jsonObject.str("text")).isEqualTo("• first item")
    }

    @Test
    fun a_paragraph_text_joins_its_lines_with_a_space() {
        assertThat(page1Blocks[2].jsonObject.str("text")).isEqualTo("Lead in. Regular body text follows.")
    }

    @Test
    fun each_line_has_its_text_its_bold_flag_and_its_box() {
        val lines = page1Blocks[2].jsonObject.getValue("lines").jsonArray
        assertThat(lines).hasSize(2)
        val lead = lines[0].jsonObject
        assertThat(lead.str("text")).isEqualTo("Lead in.")
        assertThat(lead.getValue("bold").jsonPrimitive.boolean).isTrue()
        assertThat(lines[1].jsonObject.getValue("bold").jsonPrimitive.boolean).isFalse()
        val box = lead.box("bbox")
        assertThat(box).hasSize(4)
        assertThat(close(box[0], 0.1)).isTrue()
        assertThat(close(box[1], 0.14)).isTrue()
        assertThat(close(box[3], 0.16)).isTrue()
    }

    @Test
    fun a_block_has_its_column_and_a_box_as_page_fractions_from_the_top_left() {
        val left = page1Blocks[4].jsonObject
        val right = page1Blocks[5].jsonObject
        assertThat(left.getValue("column").jsonPrimitive.int).isEqualTo(0)
        assertThat(right.getValue("column").jsonPrimitive.int).isEqualTo(1)
        val box = right.box("bbox")
        assertThat(box.all { it in 0.0..1.0 }).isTrue()
        assertThat(box[2]).isGreaterThan(box[0])
        assertThat(box[3]).isGreaterThan(box[1])
    }

    @Test
    fun a_figure_has_its_box_and_its_text_but_no_picture() {
        val figure = page1Blocks[11].jsonObject
        assertThat(figure.str("type")).isEqualTo("figure")
        assertThat(figure.str("text")).isEqualTo("Chart label")
        val box = figure.box("bbox")
        assertThat(close(box[0], 0.1)).isTrue()
        assertThat(close(box[2], 0.5)).isTrue()
        assertThat(figure.containsKey("png")).isFalse()
        assertThat(StructuredJson.write(document)).doesNotContain("base64")
    }

    @Test
    fun a_table_has_its_rows_of_cell_text_and_a_short_row_stays_short() {
        val table = page1Blocks[10].jsonObject
        val rows = table.getValue("rows").jsonArray
        assertThat(rows).hasSize(3)
        val header = rows[0].jsonArray.map { it.jsonPrimitive.content }
        assertThat(header).containsExactly("Item", "Qty", "Price").inOrder()
        assertThat(rows[2].jsonArray.map { it.jsonPrimitive.content }).containsExactly("Gadget", "1").inOrder()
    }

    @Test
    fun a_header_and_a_footer_keep_their_type_so_a_reader_can_skip_them() {
        assertThat(page1Blocks[0].jsonObject.str("type")).isEqualTo("header")
        assertThat(page1Blocks[0].jsonObject.str("text")).isEqualTo("Company report")
        assertThat(page1Blocks[12].jsonObject.str("type")).isEqualTo("footer")
    }

    @Test
    fun a_block_that_has_no_lines_has_an_empty_text() {
        val empty = OfficeDocument(
            "Empty",
            listOf(OfficePage(0, 595f, 842f, PageLayout(0, listOf(Fixtures.block(BlockKind.PARAGRAPH)), 1))),
            Fixtures.CREATED,
        )
        val block = Json.parseToJsonElement(StructuredJson.write(empty)).jsonObject
            .getValue("pages").jsonArray[0].jsonObject.getValue("blocks").jsonArray[0].jsonObject
        assertThat(block.str("text")).isEqualTo("")
        assertThat(block.getValue("lines").jsonArray).isEmpty()
    }

    @Test
    fun an_undetermined_language_is_written_as_und() {
        val undetermined = OfficeDocument("x", document.pages, Fixtures.CREATED)
        val parsed = Json.parseToJsonElement(StructuredJson.write(undetermined)).jsonObject
        assertThat(parsed.str("language")).isEqualTo("und")
    }

    @Test
    fun the_schema_constants_are_the_ones_a_reader_checks() {
        assertThat(StructuredJson.SCHEMA).isEqualTo("openscanner.structured-text")
        assertThat(StructuredJson.VERSION).isEqualTo(1)
        assertThat(JsonPrimitive(StructuredJson.VERSION).int).isEqualTo(1)
    }

    private companion object {
        const val TOLERANCE = 1e-4
    }
}
