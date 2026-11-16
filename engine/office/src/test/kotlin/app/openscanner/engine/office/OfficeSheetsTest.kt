// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutSegment
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** The spreadsheet and plain-text formats made from a document (A5-019): tables become sheets, the body is read in order. */
class OfficeSheetsTest {
    /** One page: a heading, a table of three rows with a price in the last column, a header, and a paragraph after the table. */
    private fun tableDocument(): OfficeDocument {
        val table = Fixtures.block(
            BlockKind.TABLE,
            Fixtures.line("Item Qty Price", 0.1f, 0.30f, 0.6f, 0.32f, segments = cells(0.1f, "Item", "Qty", "Price")),
            Fixtures.line("Widget 3 4.50", 0.1f, 0.33f, 0.6f, 0.35f, segments = cells(0.1f, "Widget", "3", "4.50")),
            Fixtures.line("Gadget 12 19.99", 0.1f, 0.36f, 0.6f, 0.38f, segments = cells(0.1f, "Gadget", "12", "19.99")),
        )
        val page = OfficePage(
            index = 0,
            widthPt = Fixtures.PAGE_WIDTH,
            heightPt = Fixtures.PAGE_HEIGHT,
            layout = PageLayout(
                pageIndex = 0,
                blocks = listOf(
                    Fixtures.block(BlockKind.HEADING, Fixtures.line("Receipts", 0.1f, 0.08f, 0.4f, 0.12f), level = 1),
                    table,
                    Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Paid by card.", 0.1f, 0.42f, 0.5f, 0.44f)),
                ),
                columns = 1,
            ),
        )
        return OfficeDocument(title = "Receipts", pages = listOf(page), created = Fixtures.CREATED)
    }

    private fun cells(left: Float, vararg texts: String): List<LayoutSegment> =
        texts.mapIndexed { i, text -> LayoutSegment(left + i * 0.15f, left + (i + 1) * 0.15f, text) }

    private fun parts(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out[entry.name] = String(zip.readBytes(), Charsets.UTF_8)
            }
        }
        return out
    }

    @Test
    fun a_table_is_one_sheet_and_its_plain_numbers_are_numbers() {
        val sheets = OfficeSheets.of(tableDocument())

        assertThat(sheets.map { it.name }).containsExactly("Page 1 table 1", "Text").inOrder()
        val table = sheets.first()
        assertThat(table.rows[1]).containsExactly(Cell.Text("Widget"), Cell.Number(3.0), Cell.Number(4.5)).inOrder()
        assertThat(table.rows[2][2]).isEqualTo(Cell.Number(19.99))
    }

    @Test
    fun the_body_text_outside_the_tables_is_one_column_in_reading_order() {
        val text = sheetOf(OfficeSheets.of(tableDocument()), OfficeSheets.TEXT_SHEET)

        assertThat(text.rows).containsExactly(listOf(Cell.Text("Receipts")), listOf(Cell.Text("Paid by card."))).inOrder()
    }

    @Test
    fun a_document_with_no_table_is_a_single_text_sheet() {
        val withoutTable = OfficeSheets.of(
            Fixtures.document().let { document ->
                // The fixture's first page has a table; the second page has only text.
                OfficeDocument(title = "Appendix", pages = listOf(document.pages[1]), created = Fixtures.CREATED)
            },
        )

        assertThat(withoutTable.map { it.name }).containsExactly(OfficeSheets.TEXT_SHEET)
        assertThat(withoutTable.single().rows).containsExactly(listOf(Cell.Text("Appendix")), listOf(Cell.Text("Appendix text.")))
            .inOrder()
    }

    @Test
    fun the_xlsx_file_holds_one_worksheet_per_sheet_with_the_table_cells_in_it() {
        val files = OfficeExport.files(OfficeFormat.XLSX, tableDocument(), "Receipts")

        val file = files.single()
        assertThat(file.name).isEqualTo("Receipts.xlsx")
        assertThat(file.mimeType).isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        val parts = parts(file.bytes)
        assertThat(parts.getValue("xl/workbook.xml")).contains("name=\"Page 1 table 1\"")
        assertThat(parts.getValue("xl/workbook.xml")).contains("name=\"Text\"")
        // "4.50" was printed with two decimal places, and keeps them (cell format 4 is 0.00).
        assertThat(parts.getValue("xl/worksheets/sheet1.xml")).contains("<c r=\"C2\" s=\"4\"><v>4.5</v></c>")
    }

    @Test
    fun the_plain_text_reads_the_body_in_order_with_a_blank_line_between_blocks_and_tabs_between_cells() {
        val text = PlainTextWriter.write(tableDocument())

        assertThat(text).isEqualTo(
            "Receipts\n\n" +
                "Item\tQty\tPrice\n" +
                "Widget\t3\t4.50\n" +
                "Gadget\t12\t19.99\n\n" +
                "Paid by card.\n",
        )
    }

    @Test
    fun the_plain_text_leaves_the_headers_and_footers_out() {
        val document = Fixtures.document()

        val text = PlainTextWriter.write(document)

        assertThat(text).doesNotContain("Company report")
        assertThat(text.indexOf("Quarterly review")).isLessThan(text.indexOf("Lead in."))
        assertThat(text).contains("Appendix text.")
    }

    @Test
    fun the_txt_file_is_named_from_the_title_and_is_utf8() {
        val file = OfficeExport.files(OfficeFormat.TXT, tableDocument(), "Receipts").single()

        assertThat(file.name).isEqualTo("Receipts.txt")
        assertThat(file.mimeType).isEqualTo("text/plain")
        assertThat(String(file.bytes, Charsets.UTF_8)).startsWith("Receipts\n\n")
    }

    private fun sheetOf(sheets: List<Sheet>, name: String): Sheet = sheets.first { it.name == name }
}
