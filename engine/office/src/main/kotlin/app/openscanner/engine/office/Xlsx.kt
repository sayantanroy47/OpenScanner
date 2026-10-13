// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A cell: text, or a number a spreadsheet can add up. */
sealed interface Cell {
    data class Text(val value: String) : Cell

    data class Number(val value: Double) : Cell

    companion object {
        private val PLAIN_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")

        /**
         * The cell for text read off a page: a plain number becomes a number and anything else stays text.
         *
         * Deliberately narrow: "007", "+44 20", "1,234" and "12/03" stay as they were written, because turning an identifier,
         * a phone number or a date into a number loses the thing a person typed it for. An empty string is an empty cell.
         */
        fun infer(text: String): Cell {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return Text("")
            if (PLAIN_NUMBER.matches(trimmed)) {
                trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return Number(it) }
            }
            return Text(text)
        }
    }
}

/** One sheet of a workbook: a name, its rows, and the ranges written as one merged cell (zero-based, inclusive). */
class Sheet(
    val name: String,
    val rows: List<List<Cell>>,
    val headerRow: Boolean = false,
    val merges: List<Merge> = emptyList(),
)

/** A merged range from ([firstRow], [firstColumn]) to ([lastRow], [lastColumn]), inclusive; its value is its top-left cell's. */
data class Merge(val firstRow: Int, val firstColumn: Int, val lastRow: Int, val lastColumn: Int)

/**
 * Writing a workbook as an `.xlsx` file (M1 1.22-03): SpreadsheetML in a ZIP, pure Kotlin.
 *
 * The package is the smallest one Excel, LibreOffice and Google Sheets all open: the content types, the root and workbook
 * relationships, the workbook with its sheets, one worksheet per sheet, a shared-strings table, and a stylesheet with the
 * two looks used (plain, and bold for a header row). Text goes through the shared-strings table, which is what every office
 * program writes itself and so the form every reader is tested against.
 *
 * ## Deterministic
 *
 * The same sheets give the same bytes, on any machine, in any time zone: the entries are written in a fixed order, every entry's
 * timestamp is the ZIP epoch (1 January 1980, 00:00), the compression is the same level, and nothing in the XML records a
 * date or a name. That is what lets a test compare files byte for byte and lets a signed export be signed again later and match.
 */
object XlsxWriter {
    /**
     * The ZIP epoch plus two seconds. Exactly 00:00:00 on 1 January 1980 is the value the JDK reads as "before 1980" and then
     * records the entry's real modification time (in the machine's time zone) in an extra field, which would make the same
     * workbook different bytes in different zones; the first moment after it is an ordinary DOS time and writes no such field.
     */
    private val EPOCH: LocalDateTime = LocalDateTime.of(1980, 1, 1, 0, 0, 2)

    fun write(sheets: List<Sheet>): ByteArray {
        require(sheets.isNotEmpty()) { "A workbook needs at least one sheet" }
        val names = uniqueNames(sheets.map { it.name })
        val strings = SharedStrings()
        val sheetXml = sheets.map { sheetXml(it, strings) }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            fun entry(name: String, content: String) {
                val e = ZipEntry(name)
                e.timeLocal = EPOCH
                zip.putNextEntry(e)
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("[Content_Types].xml", contentTypes(sheets.size))
            entry("_rels/.rels", ROOT_RELS)
            entry("xl/workbook.xml", workbook(names))
            entry("xl/_rels/workbook.xml.rels", workbookRels(sheets.size))
            entry("xl/styles.xml", STYLES)
            entry("xl/sharedStrings.xml", strings.xml())
            sheetXml.forEachIndexed { i, xml -> entry("xl/worksheets/sheet${i + 1}.xml", xml) }
        }
        return out.toByteArray()
    }

    /** The cell reference for a zero-based [column] and [row]: (0, 0) is `A1`, (26, 9) is `AA10`. */
    fun reference(column: Int, row: Int): String = columnName(column) + (row + 1)

    fun columnName(index: Int): String {
        var n = index
        val out = StringBuilder()
        do {
            out.append('A' + n % 26)
            n = n / 26 - 1
        } while (n >= 0)
        return out.reverse().toString()
    }

    /** Sheet names Excel accepts: at most 31 characters, none of `\ / ? * [ ] :`, not empty, and no two the same. */
    internal fun uniqueNames(requested: List<String>): List<String> {
        val taken = HashSet<String>()
        return requested.mapIndexed { index, raw ->
            val cleaned = raw.map { if (it in "\\/?*[]:") ' ' else it }.joinToString("").trim().take(MAX_NAME)
            val base = cleaned.ifEmpty { "Sheet${index + 1}" }
            var name = base
            var n = 2
            while (!taken.add(name.lowercase())) {
                val suffix = " ($n)"
                name = base.take(MAX_NAME - suffix.length) + suffix
                n++
            }
            name
        }
    }

    private class SharedStrings {
        private val index = LinkedHashMap<String, Int>()
        var references = 0
            private set

        fun id(text: String): Int {
            references++
            return index.getOrPut(text) { index.size }
        }

        fun xml(): String {
            val out = StringBuilder(XML_HEAD)
            out.append("<sst xmlns=\"$NS_MAIN\" count=\"$references\" uniqueCount=\"${index.size}\">")
            for (text in index.keys) out.append("<si>").append(textElement(text)).append("</si>")
            out.append("</sst>")
            return out.toString()
        }
    }

    private fun sheetXml(sheet: Sheet, strings: SharedStrings): String {
        val width = sheet.rows.maxOfOrNull { it.size } ?: 0
        val widths = IntArray(width)
        val out = StringBuilder(XML_HEAD)
        out.append("<worksheet xmlns=\"$NS_MAIN\">")
        val data = StringBuilder()
        sheet.rows.forEachIndexed { r, row ->
            data.append("<row r=\"${r + 1}\">")
            row.forEachIndexed { c, cell ->
                val ref = reference(c, r)
                val style = if (sheet.headerRow && r == 0) " s=\"1\"" else ""
                when (cell) {
                    is Cell.Number -> {
                        data.append("<c r=\"$ref\"$style><v>${number(cell.value)}</v></c>")
                        widths[c] = maxOf(widths[c], number(cell.value).length)
                    }

                    is Cell.Text -> {
                        if (cell.value.isEmpty()) {
                            if (style.isNotEmpty()) data.append("<c r=\"$ref\"$style/>")
                        } else {
                            data.append("<c r=\"$ref\"$style t=\"s\"><v>${strings.id(cell.value)}</v></c>")
                            widths[c] = maxOf(widths[c], cell.value.lines().maxOf { it.length })
                        }
                    }
                }
            }
            data.append("</row>")
        }
        if (width > 0) {
            out.append("<cols>")
            for (c in 0 until width) {
                val chars = (widths[c] + 2).coerceIn(MIN_WIDTH, MAX_WIDTH)
                out.append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"$chars\" customWidth=\"1\"/>")
            }
            out.append("</cols>")
        }
        out.append("<sheetData>").append(data).append("</sheetData>")
        // After sheetData, as the schema orders it; a reader that meets it elsewhere rejects the file.
        if (sheet.merges.isNotEmpty()) {
            out.append("<mergeCells count=\"${sheet.merges.size}\">")
            sheet.merges.forEach { m ->
                val ref = reference(m.firstColumn, m.firstRow) + ":" + reference(m.lastColumn, m.lastRow)
                out.append("<mergeCell ref=\"$ref\"/>")
            }
            out.append("</mergeCells>")
        }
        out.append("</worksheet>")
        return out.toString()
    }

    private fun number(value: Double): String =
        if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()

    private fun textElement(text: String): String {
        val clean = text.filter { isXmlChar(it) }
        val edge = clean.isNotEmpty() && (clean.first().isWhitespace() || clean.last().isWhitespace())
        val preserve = if (edge || '\n' in clean) " xml:space=\"preserve\"" else ""
        return "<t$preserve>${escape(clean)}</t>"
    }

    /** The characters XML 1.0 allows; the rest (most control characters) cannot be written at all. */
    private fun isXmlChar(c: Char): Boolean =
        c == '\t' || c == '\n' || c == '\r' || (c >= ' ' && c != '￾' && c != '￿')

    private fun escape(text: String): String = buildString {
        for (c in text) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }

    private fun contentTypes(sheetCount: Int): String = buildString {
        append(XML_HEAD)
        append("<Types xmlns=\"$NS_TYPES\">")
        append("<Default Extension=\"rels\" ContentType=\"$CT_RELS\"/>")
        append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"$CT_WORKBOOK\"/>")
        for (i in 1..sheetCount) {
            append("<Override PartName=\"/xl/worksheets/sheet$i.xml\" ContentType=\"$CT_WORKSHEET\"/>")
        }
        append("<Override PartName=\"/xl/styles.xml\" ContentType=\"$CT_STYLES\"/>")
        append("<Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"$CT_STRINGS\"/>")
        append("</Types>")
    }

    private fun workbook(names: List<String>): String = buildString {
        append(XML_HEAD)
        append("<workbook xmlns=\"$NS_MAIN\" xmlns:r=\"$NS_REL\"><sheets>")
        names.forEachIndexed { i, name ->
            append("<sheet name=\"${escape(name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>")
        }
        append("</sheets></workbook>")
    }

    private fun workbookRels(sheetCount: Int): String = buildString {
        append(XML_HEAD)
        append("<Relationships xmlns=\"$NS_PACKAGE_RELS\">")
        for (i in 1..sheetCount) {
            append("<Relationship Id=\"rId$i\" Type=\"$REL_BASE/worksheet\" Target=\"worksheets/sheet$i.xml\"/>")
        }
        append("<Relationship Id=\"rId${sheetCount + 1}\" Type=\"$REL_BASE/styles\" Target=\"styles.xml\"/>")
        val strings = sheetCount + 2
        append("<Relationship Id=\"rId$strings\" Type=\"$REL_BASE/sharedStrings\" Target=\"sharedStrings.xml\"/>")
        append("</Relationships>")
    }

    private const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
    private const val NS_MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val NS_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val NS_TYPES = "http://schemas.openxmlformats.org/package/2006/content-types"
    private const val NS_PACKAGE_RELS = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val REL_BASE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val CT_BASE = "application/vnd.openxmlformats-officedocument.spreadsheetml"
    private const val CT_RELS = "application/vnd.openxmlformats-package.relationships+xml"
    private const val CT_WORKBOOK = "$CT_BASE.sheet.main+xml"
    private const val CT_WORKSHEET = "$CT_BASE.worksheet+xml"
    private const val CT_STYLES = "$CT_BASE.styles+xml"
    private const val CT_STRINGS = "$CT_BASE.sharedStrings+xml"
    private const val MAX_NAME = 31
    private const val MIN_WIDTH = 8
    private const val MAX_WIDTH = 60

    private const val ROOT_RELS = XML_HEAD +
        "<Relationships xmlns=\"$NS_PACKAGE_RELS\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_BASE/officeDocument\" Target=\"xl/workbook.xml\"/>" +
        "</Relationships>"

    /** Fonts 0 (regular) and 1 (bold); cell formats 0 (plain) and 1 (bold, for a header row). */
    private const val FONTS = "<fonts count=\"2\">" +
        "<font><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
        "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>"
    private const val FILLS = "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill>" +
        "<fill><patternFill patternType=\"gray125\"/></fill></fills>"
    private const val BORDERS = "<borders count=\"1\">" +
        "<border><left/><right/><top/><bottom/><diagonal/></border></borders>"
    private const val STYLE_XFS = "<cellStyleXfs count=\"1\">" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
    private const val CELL_XFS = "<cellXfs count=\"2\">" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
        "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/></cellXfs>"
    private const val CELL_STYLES = "<cellStyles count=\"1\">" +
        "<cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>"
    private const val STYLES = XML_HEAD + "<styleSheet xmlns=\"$NS_MAIN\">" +
        FONTS + FILLS + BORDERS + STYLE_XFS + CELL_XFS + CELL_STYLES + "</styleSheet>"
}
