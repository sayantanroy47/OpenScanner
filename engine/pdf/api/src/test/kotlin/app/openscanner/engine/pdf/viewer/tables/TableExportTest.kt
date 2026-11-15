// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer.tables

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.junit.Test

class TableExportTest {
    private val table = PdfTable(
        listOf(
            listOf("Item", "Note"),
            listOf("Pens, blue", "say \"hi\""),
            listOf("Total", ""),
        ),
    )

    private fun zipEntries(bytes: ByteArray): Map<String, String> {
        val entries = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return entries
    }

    @Test
    fun csv_starts_with_a_utf8_byte_order_mark_so_spreadsheets_read_non_ascii_text() {
        val bytes = TableExport.csv(PdfTable(listOf(listOf("Zoë", "日本"))))

        assertThat(bytes.take(3)).containsExactly(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()).inOrder()
        assertThat(bytes.drop(3).toByteArray().toString(Charsets.UTF_8)).isEqualTo("Zoë,日本\r\n")
    }

    @Test
    fun csv_rows_end_with_a_crlf_and_fields_are_separated_by_commas() {
        val text = TableExport.csv(table).toString(Charsets.UTF_8).removePrefix("\uFEFF")

        assertThat(text.split("\r\n").filter { it.isNotEmpty() }).containsExactly(
            "Item,Note",
            "\"Pens, blue\",\"say \"\"hi\"\"\"",
            "Total,",
        ).inOrder()
    }

    @Test
    fun a_csv_field_with_a_line_break_is_quoted() {
        assertThat(TableExport.csvField("two\nlines")).isEqualTo("\"two\nlines\"")
    }

    @Test
    fun a_csv_field_with_nothing_special_is_left_as_it_is() {
        assertThat(TableExport.csvField("plain")).isEqualTo("plain")
    }

    @Test
    fun a_short_row_is_padded_with_empty_fields_in_csv() {
        val ragged = PdfTable(listOf(listOf("a", "b", "c"), listOf("x")))

        val lines = TableExport.csv(ragged).toString(Charsets.UTF_8).split("\r\n").filter { it.isNotEmpty() }

        assertThat(lines[1]).isEqualTo("x,,")
    }

    @Test
    fun the_xlsx_file_is_a_zip_with_the_parts_a_spreadsheet_needs() {
        val parts = zipEntries(TableExport.xlsx(table))

        assertThat(parts.keys).containsAtLeast(
            "[Content_Types].xml",
            "_rels/.rels",
            "xl/workbook.xml",
            "xl/_rels/workbook.xml.rels",
            "xl/styles.xml",
            "xl/worksheets/sheet1.xml",
        )
    }

    @Test
    fun the_sheet_holds_each_non_empty_cell_as_inline_text_at_its_reference() {
        val sheet = zipEntries(TableExport.xlsx(table))["xl/worksheets/sheet1.xml"]!!

        assertThat(sheet).contains("<c r=\"A1\" t=\"inlineStr\"><is><t xml:space=\"preserve\">Item</t></is></c>")
        assertThat(sheet).contains("<c r=\"B2\" t=\"inlineStr\"><is><t xml:space=\"preserve\">say &quot;hi&quot;</t></is></c>")
        assertThat(sheet).contains("<c r=\"A3\" t=\"inlineStr\">")
        assertThat(sheet).doesNotContain("r=\"B3\"")
    }

    @Test
    fun the_sheet_states_its_dimension() {
        val sheet = zipEntries(TableExport.xlsx(table))["xl/worksheets/sheet1.xml"]!!

        assertThat(sheet).contains("<dimension ref=\"A1:B3\"/>")
    }

    @Test
    fun xml_special_characters_are_escaped_and_control_characters_dropped() {
        assertThat(TableExport.xmlText("a & b < c > \"d\" 'e'")).isEqualTo("a &amp; b &lt; c &gt; &quot;d&quot; &apos;e&apos;")
        assertThat(TableExport.xmlText("x\u0001y")).isEqualTo("xy")
        assertThat(TableExport.xmlText("line\nbreak\ttab")).isEqualTo("line\nbreak\ttab")
    }

    @Test
    fun column_names_run_a_to_z_then_aa() {
        assertThat(TableExport.columnName(0)).isEqualTo("A")
        assertThat(TableExport.columnName(25)).isEqualTo("Z")
        assertThat(TableExport.columnName(26)).isEqualTo("AA")
        assertThat(TableExport.columnName(27)).isEqualTo("AB")
        assertThat(TableExport.columnName(701)).isEqualTo("ZZ")
        assertThat(TableExport.columnName(702)).isEqualTo("AAA")
    }

    @Test
    fun a_negative_column_index_is_refused() {
        val refused = runCatching { TableExport.columnName(-1) }

        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun an_empty_table_still_makes_a_workbook() {
        val parts = zipEntries(TableExport.xlsx(PdfTable(emptyList())))

        assertThat(parts["xl/worksheets/sheet1.xml"]).contains("<sheetData></sheetData>")
    }

    @Test
    fun a_csv_field_that_a_spreadsheet_would_run_as_a_formula_is_written_as_text() {
        assertThat(TableExport.csvField("=HYPERLINK(\"http://x\")")).isEqualTo("\"'=HYPERLINK(\"\"http://x\"\")\"")
        assertThat(TableExport.csvField("@SUM(A1)")).isEqualTo("'@SUM(A1)")
        // A negative amount stays a number a spreadsheet can add up.
        assertThat(TableExport.csvField("-12.50")).isEqualTo("-12.50")
    }
}
