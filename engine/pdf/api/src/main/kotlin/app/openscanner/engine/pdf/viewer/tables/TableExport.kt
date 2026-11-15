// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer.tables

import app.openscanner.core.model.CsvCell
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes a [PdfTable] as CSV (RFC 4180) or XLSX (FR-VWR-015, FR-OCR-017).
 *
 * The XLSX file is written here, part by part, as the minimal OOXML a spreadsheet application reads: a workbook with one
 * sheet, inline strings, and a styles part. No library is involved; the zip is the JDK's own. Every cell is text, because a table
 * read from a page is what the page printed: a value such as `007` or `1,5` keeps its characters rather than being guessed at.
 */
object TableExport {
    private const val CSV_LINE_END = "\r\n"
    private const val UTF8_BOM = "\uFEFF"
    private const val SHEET_NAME = "Table"

    /**
     * The table as CSV: a field with a comma, a quote or a line break is quoted, and its quotes doubled. The file starts with the UTF-8
     * byte-order mark, because Excel reads a CSV without one in the system code page, which garbles accented and non-Latin text.
     */
    fun csv(table: PdfTable): ByteArray {
        val out = StringBuilder(UTF8_BOM)
        for (row in table.rows) {
            val width = table.columnCount
            val fields = (0 until width).map { row.getOrElse(it) { "" } }
            out.append(fields.joinToString(",") { csvField(it) })
            out.append(CSV_LINE_END)
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** The table as an XLSX workbook (a zip of OOXML parts), one sheet named [SHEET_NAME]. */
    fun xlsx(table: PdfTable): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entry(zip, "[Content_Types].xml", CONTENT_TYPES)
            entry(zip, "_rels/.rels", ROOT_RELATIONSHIPS)
            entry(zip, "xl/workbook.xml", workbook())
            entry(zip, "xl/_rels/workbook.xml.rels", WORKBOOK_RELATIONSHIPS)
            entry(zip, "xl/styles.xml", STYLES)
            entry(zip, "xl/worksheets/sheet1.xml", sheet(table))
        }
        return bytes.toByteArray()
    }

    /** The spreadsheet column letters for a zero-based index: 0 is `A`, 25 is `Z`, 26 is `AA`. */
    fun columnName(index: Int): String {
        require(index >= 0) { "A column has a non-negative index" }
        val out = StringBuilder()
        var n = index + 1
        while (n > 0) {
            val rest = (n - 1) % 26
            out.insert(0, ('A'.code + rest).toChar())
            n = (n - 1) / 26
        }
        return out.toString()
    }

    /**
     * A CSV field: neutralised against spreadsheet formulas by the app's one rule ([CsvCell.safe], A4a-006: a cell read off a PDF
     * that starts with `=` would run as a formula in Excel), then quoted when it holds a separator, a quote or a line break.
     */
    internal fun csvField(value: String): String {
        val safe = CsvCell.safe(value)
        val needsQuotes = safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    /** XML text: the five predefined escapes, and characters XML cannot carry dropped. */
    internal fun xmlText(value: String): String {
        val out = StringBuilder(value.length)
        for (ch in value) {
            when {
                ch == '&' -> out.append("&amp;")
                ch == '<' -> out.append("&lt;")
                ch == '>' -> out.append("&gt;")
                ch == '"' -> out.append("&quot;")
                ch == '\'' -> out.append("&apos;")
                ch == '\t' || ch == '\n' || ch == '\r' -> out.append(ch)
                ch < ' ' -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    private fun sheet(table: PdfTable): String {
        val out = StringBuilder()
        out.append(XML_HEADER)
        out.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
        val width = table.columnCount
        val height = table.rows.size
        if (width > 0 && height > 0) {
            out.append("<dimension ref=\"A1:").append(columnName(width - 1)).append(height).append("\"/>")
        }
        out.append("<sheetData>")
        table.rows.forEachIndexed { rowIndex, row ->
            out.append("<row r=\"").append(rowIndex + 1).append("\">")
            for (column in 0 until width) {
                val value = row.getOrElse(column) { "" }
                if (value.isEmpty()) continue
                val reference = columnName(column) + (rowIndex + 1)
                out.append("<c r=\"").append(reference).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                out.append(xmlText(value))
                out.append("</t></is></c>")
            }
            out.append("</row>")
        }
        out.append("</sheetData></worksheet>")
        return out.toString()
    }

    private fun workbook(): String =
        XML_HEADER +
            "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" " +
            "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
            "<sheets><sheet name=\"$SHEET_NAME\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"

    private fun entry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private const val XML_HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    private const val CONTENT_TYPES = XML_HEADER +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/xl/workbook.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
        "<Override PartName=\"/xl/worksheets/sheet1.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" +
        "<Override PartName=\"/xl/styles.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
        "</Types>"

    private const val ROOT_RELATIONSHIPS = XML_HEADER +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" " +
        "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" " +
        "Target=\"xl/workbook.xml\"/>" +
        "</Relationships>"

    private const val WORKBOOK_RELATIONSHIPS = XML_HEADER +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" " +
        "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" " +
        "Target=\"worksheets/sheet1.xml\"/>" +
        "<Relationship Id=\"rId2\" " +
        "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" " +
        "Target=\"styles.xml\"/>" +
        "</Relationships>"

    private const val STYLES = XML_HEADER +
        "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
        "<fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
        "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill>" +
        "<fill><patternFill patternType=\"gray125\"/></fill></fills>" +
        "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
        "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
        "<cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs>" +
        "</styleSheet>"
}
