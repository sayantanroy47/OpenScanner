// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** The CSV and XLSX writers (M1 1.22-03). */
class OfficeWritersTest {
    // ---- CSV ---------------------------------------------------------------------------------------------------------

    @Test
    fun a_field_with_a_comma_a_quote_or_a_line_break_is_quoted_and_the_quotes_doubled() {
        val text = CsvWriter.text(listOf(listOf("plain", "a,b", "say \"hi\"", "two\nlines", "cr\rhere")))

        assertThat(text).isEqualTo("plain,\"a,b\",\"say \"\"hi\"\"\",\"two\nlines\",\"cr\rhere\"\r\n")
    }

    @Test
    fun records_end_with_crlf_and_ragged_rows_are_padded_to_the_widest() {
        val text = CsvWriter.text(listOf(listOf("a", "b", "c"), listOf("1")))

        assertThat(text).isEqualTo("a,b,c\r\n1,,\r\n")
    }

    @Test
    fun a_value_a_spreadsheet_would_run_as_a_formula_is_written_as_text_and_a_signed_number_is_not() {
        val text = CsvWriter.text(listOf(listOf("=HYPERLINK(\"http://x\")", "+49 30 1234", "-12.50", "@cmd")))

        assertThat(text).isEqualTo("\"'=HYPERLINK(\"\"http://x\"\")\",'+49 30 1234,-12.50,'@cmd\r\n")
    }

    @Test
    fun the_byte_order_mark_is_there_only_when_asked_for() {
        val rows = listOf(listOf("é"))

        assertThat(CsvWriter.bytes(rows)[0]).isNotEqualTo(0xEF.toByte())
        val bom = CsvWriter.bytes(rows, bom = true)
        assertThat(bom.take(3)).containsExactly(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()).inOrder()
        assertThat(String(bom.copyOfRange(3, bom.size), Charsets.UTF_8)).isEqualTo("é\r\n")
    }

    @Test
    fun what_is_written_reads_back_the_same() {
        val rows = listOf(
            listOf("Item", "Qty", "Note"),
            listOf("Widget, large", "3", "says \"new\""),
            listOf("Multi\nline", "", "é€漢"),
            listOf("", "", ""),
        )

        assertThat(CsvReader.parse(CsvWriter.text(rows))).isEqualTo(rows)
        assertThat(CsvReader.parse(String(CsvWriter.bytes(rows, bom = true), Charsets.UTF_8))).isEqualTo(rows)
    }

    @Test
    fun an_empty_table_is_an_empty_file() {
        assertThat(CsvWriter.text(emptyList())).isEmpty()
        assertThat(CsvReader.parse("")).isEmpty()
    }

    // ---- XLSX --------------------------------------------------------------------------------------------------------

    @Test
    fun a_date_cell_is_its_serial_number_in_a_yyyy_mm_dd_format_so_a_spreadsheet_sorts_it_as_a_date() {
        val workbook = listOf(
            Sheet("Ledger", listOf(listOf(Cell.Date(LocalDate.of(2026, 10, 2))), listOf(Cell.Date(LocalDate.of(1970, 1, 1))))),
        )
        val parts = entries(XlsxWriter.write(workbook))

        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertThat(sheet).contains("<c r=\"A1\" s=\"2\"><v>46297</v></c>")
        assertThat(sheet).contains("<c r=\"A2\" s=\"2\"><v>25569</v></c>")
        val styles = parts.getValue("xl/styles.xml")
        assertThat(styles).contains("<numFmt numFmtId=\"164\" formatCode=\"yyyy\\-mm\\-dd\"/>")
        assertThat(styles).contains("<cellXfs count=\"24\">")
        parts.values.forEach { parse(it) }
    }

    @Test
    fun a_date_cell_takes_the_date_style_even_in_a_header_row() {
        val workbook = listOf(
            Sheet("Dates", listOf(listOf(Cell.Date(LocalDate.of(2026, 1, 31))), listOf(Cell.Text("x"))), headerRow = true),
        )
        val sheet = entries(XlsxWriter.write(workbook)).getValue("xl/worksheets/sheet1.xml")

        assertThat(sheet).contains("<c r=\"A1\" s=\"2\"><v>46053</v></c>")
        assertThat(sheet).doesNotContain("r=\"A1\" s=\"1\"")
    }

    private fun entries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out[entry.name] = String(zip.readBytes(), Charsets.UTF_8)
            }
        }
        return out
    }

    private fun parse(xml: String) =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))

    private val sample = listOf(
        Sheet(
            "Receipt",
            listOf(
                listOf(Cell.Text("Item"), Cell.Text("Qty"), Cell.Text("Price")),
                listOf(Cell.Text("Widget & <co>"), Cell.Number(3.0), Cell.Number(4.5)),
                listOf(Cell.Text(" padded "), Cell.Text(""), Cell.Text("é€")),
            ),
            headerRow = true,
        ),
        Sheet("Second", listOf(listOf(Cell.Text("only")))),
    )

    @Test
    fun the_package_has_the_parts_a_spreadsheet_program_looks_for_and_every_part_is_well_formed_xml() {
        val parts = entries(XlsxWriter.write(sample))

        assertThat(parts.keys).containsExactly(
            "[Content_Types].xml",
            "_rels/.rels",
            "xl/workbook.xml",
            "xl/_rels/workbook.xml.rels",
            "xl/styles.xml",
            "xl/sharedStrings.xml",
            "xl/worksheets/sheet1.xml",
            "xl/worksheets/sheet2.xml",
        ).inOrder()
        parts.values.forEach { parse(it) }
        assertThat(parts.getValue("xl/workbook.xml")).contains("name=\"Receipt\"")
        assertThat(parts.getValue("xl/workbook.xml")).contains("name=\"Second\"")
    }

    @Test
    fun text_is_escaped_numbers_are_numbers_and_the_header_is_bold() {
        val parts = entries(XlsxWriter.write(sample))
        val strings = parts.getValue("xl/sharedStrings.xml")
        val sheet = parts.getValue("xl/worksheets/sheet1.xml")

        assertThat(strings).contains("Widget &amp; &lt;co&gt;")
        assertThat(strings).contains("<t xml:space=\"preserve\"> padded </t>")
        assertThat(sheet).contains("<c r=\"B2\"><v>3</v></c>")
        assertThat(sheet).contains("<c r=\"C2\"><v>4.5</v></c>")
        assertThat(sheet).contains("<c r=\"A1\" s=\"1\" t=\"s\">")
        // An empty cell is not written.
        assertThat(sheet).doesNotContain("r=\"B3\"")
    }

    @Test
    fun the_same_workbook_is_the_same_bytes_whenever_and_wherever_it_is_made() {
        val first = XlsxWriter.write(sample)
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Auckland"))
            val second = XlsxWriter.write(sample)
            assertThat(second).isEqualTo(first)
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
        ZipInputStream(ByteArrayInputStream(first)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertThat(entry.extra).isNull()
            }
        }
    }

    @Test
    fun characters_xml_cannot_hold_are_dropped_and_the_rest_survive() {
        val parts = entries(XlsxWriter.write(listOf(Sheet("S", listOf(listOf(Cell.Text("a\u0000b\u0008c\tgood")))))))

        assertThat(parts.getValue("xl/sharedStrings.xml")).contains("abc\tgood")
        parse(parts.getValue("xl/sharedStrings.xml"))
    }

    @Test
    fun a_lone_surrogate_is_dropped_from_cell_text_and_a_pair_of_them_survives() {
        val parts = entries(XlsxWriter.write(listOf(Sheet("S", listOf(listOf(Cell.Text("a\uD800b😀")))))))

        assertThat(parts.getValue("xl/sharedStrings.xml")).contains("<t>ab😀</t>")
        parse(parts.getValue("xl/sharedStrings.xml"))
    }

    @Test
    fun a_sheet_name_drops_the_characters_xml_cannot_hold_and_keeps_an_emoji() {
        val names = XlsxWriter.uniqueNames(listOf("Ta\u0001ble", "Bad￾name", "Smile😀"))

        assertThat(names).containsExactly("Ta ble", "Bad name", "Smile😀").inOrder()
    }

    @Test
    fun a_number_that_is_not_finite_is_written_as_its_words_so_the_workbook_still_opens() {
        val parts = entries(
            XlsxWriter.write(listOf(Sheet("S", listOf(listOf(Cell.Number(Double.NaN), Cell.Number(Double.POSITIVE_INFINITY)))))),
        )

        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertThat(sheet).doesNotContain("<v>NaN</v>")
        parse(sheet)
        assertThat(parts.getValue("xl/sharedStrings.xml")).contains("<t>NaN</t>")
        assertThat(parts.getValue("xl/sharedStrings.xml")).contains("<t>Infinity</t>")
    }

    @Test
    fun cell_references_and_sheet_names_follow_the_rules() {
        assertThat(XlsxWriter.reference(0, 0)).isEqualTo("A1")
        assertThat(XlsxWriter.reference(25, 8)).isEqualTo("Z9")
        assertThat(XlsxWriter.reference(26, 9)).isEqualTo("AA10")
        assertThat(XlsxWriter.reference(701, 0)).isEqualTo("ZZ1")
        assertThat(XlsxWriter.reference(702, 0)).isEqualTo("AAA1")

        val names = XlsxWriter.uniqueNames(listOf("Table 1", "table 1", "A/B:C?", "", "x".repeat(40)))
        assertThat(names[0]).isEqualTo("Table 1")
        assertThat(names[1]).isEqualTo("table 1 (2)")
        assertThat(names[2]).isEqualTo("A B C")
        assertThat(names[3]).isEqualTo("Sheet4")
        assertThat(names[4]).hasLength(31)
        assertThat(names.map { it.lowercase() }.toSet()).hasSize(names.size)
    }

    @Test
    fun only_plain_numbers_become_numbers() {
        assertThat(Cell.infer("42")).isEqualTo(Cell.Number(42.0))
        assertThat(Cell.infer(" -3.50 ")).isEqualTo(Cell.Number(-3.5))
        assertThat(Cell.infer("007")).isEqualTo(Cell.Text("007"))
        assertThat(Cell.infer("1,234")).isEqualTo(Cell.Text("1,234"))
        assertThat(Cell.infer("+44 20")).isEqualTo(Cell.Text("+44 20"))
        assertThat(Cell.infer("12/03")).isEqualTo(Cell.Text("12/03"))
        assertThat(Cell.infer("")).isEqualTo(Cell.Text(""))
        assertThat(Cell.infer("1e5")).isEqualTo(Cell.Text("1e5"))
    }

    @Test
    fun a_number_printed_with_decimals_is_shown_with_them_not_in_the_general_format() {
        // A receipt's "4.50" showed as 4.5 in Excel and LibreOffice: the value is a number, the look is the one on the paper.
        assertThat((Cell.infer("4.50") as Cell.Number).decimals).isEqualTo(2)
        assertThat((Cell.infer("42") as Cell.Number).decimals).isEqualTo(0)
        val workbook = listOf(
            Sheet(
                "S",
                listOf(listOf(Cell.Text("Price")), listOf(Cell.infer("4.50")), listOf(Cell.infer("0.125")), listOf(Cell.infer("7"))),
                headerRow = true,
            ),
        )
        val parts = entries(XlsxWriter.write(workbook))

        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertThat(sheet).contains("<c r=\"A2\" s=\"4\"><v>4.5</v></c>")
        assertThat(sheet).contains("<c r=\"A3\" s=\"5\"><v>0.125</v></c>")
        assertThat(sheet).contains("<c r=\"A4\"><v>7</v></c>")
        val styles = parts.getValue("xl/styles.xml")
        assertThat(styles).contains("<numFmt numFmtId=\"166\" formatCode=\"0.00\"/>")
        assertThat(styles).contains("<xf numFmtId=\"166\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>")
        parts.values.forEach { parse(it) }
    }

    @Test
    fun an_amount_with_thousands_separators_is_a_number_that_adds_up_and_keeps_its_separators() {
        val amount = Cell.infer("1,234.56") as Cell.Number
        assertThat(amount.value).isEqualTo(1234.56)
        assertThat(amount.grouped).isTrue()
        assertThat(amount.decimals).isEqualTo(2)
        assertThat(Cell.infer("1,234,567")).isEqualTo(Cell.Number(1234567.0))
        // One group with no decimals is 1.234 in much of Europe, and a malformed group is not a number at all.
        assertThat(Cell.infer("1,234")).isEqualTo(Cell.Text("1,234"))
        assertThat(Cell.infer("12,34.5")).isEqualTo(Cell.Text("12,34.5"))
        val sheet = entries(XlsxWriter.write(listOf(Sheet("S", listOf(listOf(Cell.infer("1,234.56")), listOf(Cell.infer("-12,000,000")))))))
        assertThat(sheet.getValue("xl/worksheets/sheet1.xml")).contains("<c r=\"A1\" s=\"15\"><v>1234.56</v></c>")
        assertThat(sheet.getValue("xl/worksheets/sheet1.xml")).contains("<c r=\"A2\" s=\"13\"><v>-12000000</v></c>")
        assertThat(sheet.getValue("xl/styles.xml")).contains("<numFmt numFmtId=\"177\" formatCode=\"#,##0.00\"/>")
        sheet.values.forEach { parse(it) }
    }

    @Test
    fun a_number_longer_than_a_spreadsheet_holds_exactly_stays_text() {
        // A card number of 16 digits is stored rounded as a number, so it stays the text the person typed.
        assertThat(Cell.infer("4111111111111111")).isEqualTo(Cell.Text("4111111111111111"))
        assertThat(Cell.infer("-123456789012345.6")).isEqualTo(Cell.Text("-123456789012345.6"))
        // A barcode of 13 digits would be exact, but a spreadsheet shows it as 5.9E+12, so it is an identifier and stays text.
        assertThat(Cell.infer("5901234123457")).isEqualTo(Cell.Text("5901234123457"))
    }

    @Test
    fun merged_ranges_follow_the_sheet_data_and_name_their_corners() {
        val sheet =
            Sheet(
                "T", listOf(listOf(Cell.Text("Price"), Cell.Text("")), listOf(Cell.Number(1.0), Cell.Number(2.0))),
                merges = listOf(Merge(0, 0, 0, 1)),
            )
        val xml = entries(XlsxWriter.write(listOf(sheet))).getValue("xl/worksheets/sheet1.xml")

        parse(xml)
        assertThat(xml).contains("</sheetData><mergeCells count=\"1\">")
        assertThat(xml).contains("<mergeCell ref=\"A1:B1\"/></mergeCells></worksheet>")
    }

    @Test
    fun a_workbook_with_no_sheet_is_refused() {
        val failure = runCatching { XlsxWriter.write(emptyList()) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun a_sheet_name_loses_the_apostrophes_at_its_ends_which_excel_refuses() {
        assertThat(XlsxWriter.uniqueNames(listOf("'Quoted'", "It's fine"))).containsExactly("Quoted", "It's fine").inOrder()
    }

    @Test
    fun a_cell_longer_than_excel_holds_is_cut_to_its_limit() {
        val parts = entries(XlsxWriter.write(listOf(Sheet("S", listOf(listOf(Cell.Text("x".repeat(40_000))))))))

        assertThat(parts.getValue("xl/sharedStrings.xml")).contains("<t>" + "x".repeat(32_767) + "</t>")
    }
}
