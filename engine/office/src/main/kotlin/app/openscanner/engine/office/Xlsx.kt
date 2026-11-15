// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A cell: text, a number a spreadsheet can add up, or a date. */
sealed interface Cell {
    data class Text(val value: String) : Cell

    data class Number(val value: Double) : Cell {
        /**
         * The decimal places the number was written with ("4.50" has 2), so a spreadsheet shows it as it was printed rather than as
         * 4.5; 0 shows it in the General format. Not part of what makes two numbers equal.
         */
        var decimals: Int = 0
            private set

        /** True when the number was written with thousands separators ("1,234.56"), and is shown with them. Not part of equality. */
        var grouped: Boolean = false
            private set

        constructor(value: Double, decimals: Int, grouped: Boolean = false) : this(value) {
            this.decimals = decimals.coerceIn(0, MAX_DECIMALS)
            this.grouped = grouped
        }

        companion object {
            /** The most decimal places a number is shown with: the workbook has a format for each count up to this. */
            const val MAX_DECIMALS = 10
        }
    }

    /**
     * A calendar date, written as a date cell in the `yyyy-mm-dd` format, so a spreadsheet sorts, filters and subtracts it as a date
     * (B11 CROSS-1). Written as text it sorts by its characters and cannot be used in a date formula.
     */
    data class Date(val value: LocalDate) : Cell

    companion object {
        private val PLAIN_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")

        /**
         * A number with thousands separators and a decimal point, or with two or more groups: "1,234.56", "-12,000.00", "1,234,567".
         * One group with no decimal part ("1,234") stays text: in much of Europe it is one point two three four.
         */
        private val GROUPED_NUMBER = Regex("-?[1-9][0-9]{0,2}((,[0-9]{3})+\\.[0-9]+|(,[0-9]{3}){2,})")

        /**
         * The digits a spreadsheet keeps exactly. A number with more is stored rounded to these, so a 16-digit card or stock
         * number would come back changed; such a value stays text.
         */
        private const val MAX_PRECISION_DIGITS = 15

        /**
         * The digits from which a whole number is an identifier rather than a quantity (A5-017). An EAN-13 barcode, an account or a
         * part number of this length is shown as "5.9E+12" once it is a number, and it is not something anyone adds up, so it stays text.
         */
        private const val IDENTIFIER_DIGITS = 12
        private val WHOLE_NUMBER = Regex("[+-]?[0-9]+")

        /**
         * The cell for text read off a page: a plain number becomes a number and anything else stays text.
         *
         * Deliberately narrow: "007", "+44 20", "1,234" and "12/03" stay as they were written, because turning an identifier,
         * a phone number or a date into a number loses the thing a person typed it for. A whole number of [IDENTIFIER_DIGITS] digits
         * or more (a barcode) stays text for the same reason, and so does a number longer than the spreadsheet can hold exactly
         * ("4111111111111111"). An empty string is an empty cell.
         */
        fun infer(text: String): Cell {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return Text("")
            if (PLAIN_NUMBER.matches(trimmed) && trimmed.count { it.isDigit() } <= MAX_PRECISION_DIGITS && !isIdentifier(trimmed)) {
                val decimals = trimmed.substringAfter('.', "").length
                trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return Number(it, decimals) }
            }
            if (GROUPED_NUMBER.matches(trimmed)) {
                val plain = trimmed.replace(",", "")
                if (plain.count { it.isDigit() } <= MAX_PRECISION_DIGITS) {
                    val decimals = plain.substringAfter('.', "").length
                    plain.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return Number(it, decimals, grouped = true) }
                }
            }
            return Text(text)
        }

        /** Whether [text] is a whole number of identifier length, which a spreadsheet would show in exponent form. */
        private fun isIdentifier(text: String): Boolean =
            WHOLE_NUMBER.matches(text) && text.count { it.isDigit() } >= IDENTIFIER_DIGITS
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
 * three looks used (plain, bold for a header row, and a date). Text goes through the shared-strings table, which is what every office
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

    /**
     * Sheet names Excel accepts: at most 31 characters, none of `\ / ? * [ ] :`, none of the characters XML cannot hold (a control
     * character would make the workbook refuse to open), no apostrophe at either end (Excel refuses that name too), not empty, and no
     * two the same.
     */
    internal fun uniqueNames(requested: List<String>): List<String> {
        val taken = HashSet<String>()
        return requested.mapIndexed { index, raw ->
            val cleaned = buildString {
                raw.codePoints().forEach { cp ->
                    val forbidden = cp < 0x80 && cp.toChar() in FORBIDDEN_NAME_CHARS
                    appendCodePoint(if (forbidden || !Xml.isXmlCodePoint(cp)) ' '.code else cp)
                }
            }.trim().trim('\'').trim().take(MAX_NAME)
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
            row.forEachIndexed { c, original ->
                val ref = reference(c, r)
                val style = if (sheet.headerRow && r == 0) " s=\"1\"" else ""
                // A value a spreadsheet cannot hold (NaN, infinity) is written as its words: "NaN" in a <v> makes the file unreadable.
                val cell = if (original is Cell.Number && !original.value.isFinite()) {
                    Cell.Text(original.value.toString())
                } else {
                    original
                }
                when (cell) {
                    is Cell.Number -> {
                        // A number printed with decimals ("4.50") keeps them: the General format would show 4.5.
                        val look = when {
                            style.isNotEmpty() -> style
                            cell.grouped -> " s=\"${GROUPED_STYLE_BASE + cell.decimals}\""
                            cell.decimals > 0 -> " s=\"${DECIMAL_STYLE_BASE + cell.decimals - 1}\""
                            else -> style
                        }
                        data.append("<c r=\"$ref\"$look><v>${number(cell.value)}</v></c>")
                        widths[c] = maxOf(widths[c], number(cell.value).length * 4 / 3, cell.decimals + 2)
                    }

                    is Cell.Date -> {
                        // A date is never a header, so it takes the date style whatever the row is.
                        val serial = cell.value.toEpochDay() + EXCEL_EPOCH_DAYS
                        data.append("<c r=\"$ref\" s=\"$DATE_STYLE\"><v>$serial</v></c>")
                        widths[c] = maxOf(widths[c], DATE_WIDTH)
                    }

                    is Cell.Text -> {
                        if (cell.value.isEmpty()) {
                            if (style.isNotEmpty()) data.append("<c r=\"$ref\"$style/>")
                        } else {
                            // Excel holds at most 32,767 characters in a cell and calls a longer one unreadable content.
                            val value = cell.value.take(MAX_CELL_CHARS)
                            data.append("<c r=\"$ref\"$style t=\"s\"><v>${strings.id(value)}</v></c>")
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
        val clean = xmlSafe(text)
        val edge = clean.isNotEmpty() && (clean.first().isWhitespace() || clean.last().isWhitespace())
        val preserve = if (edge || '\n' in clean) " xml:space=\"preserve\"" else ""
        return "<t$preserve>${escape(clean)}</t>"
    }

    /**
     * The text with the characters XML 1.0 cannot hold removed, by code point: most control characters, U+FFFE and U+FFFF, and a lone
     * surrogate. The same rule the other writers apply through [Xml.text]; a lone surrogate would otherwise become a question mark.
     */
    private fun xmlSafe(text: String): String = buildString {
        text.codePoints().forEach { cp -> if (Xml.isXmlCodePoint(cp)) appendCodePoint(cp) }
    }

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

    /** The most characters an Excel cell holds. */
    private const val MAX_CELL_CHARS = 32_767
    private const val FORBIDDEN_NAME_CHARS = "\\/?*[]:"
    /** The cell format a date is written in: cell format 2 of [STYLES]. */
    private const val DATE_STYLE = 2

    /** The day of the serial date that is 1 January 1970 in the 1900 date system spreadsheets use (serial 25569). */
    private const val EXCEL_EPOCH_DAYS = 25569L
    private const val DATE_WIDTH = 10
    private const val MIN_WIDTH = 8
    private const val MAX_WIDTH = 60

    private const val ROOT_RELS = XML_HEAD +
        "<Relationships xmlns=\"$NS_PACKAGE_RELS\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_BASE/officeDocument\" Target=\"xl/workbook.xml\"/>" +
        "</Relationships>"

    /** Fonts 0 (regular) and 1 (bold); cell formats 0 (plain), 1 (bold, for a header row) and 2 (a date). */
    private const val FONTS = "<fonts count=\"2\">" +
        "<font><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
        "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>"
    private const val FILLS = "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill>" +
        "<fill><patternFill patternType=\"gray125\"/></fill></fills>"
    private const val BORDERS = "<borders count=\"1\">" +
        "<border><left/><right/><top/><bottom/><diagonal/></border></borders>"
    private const val STYLE_XFS = "<cellStyleXfs count=\"1\">" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
    /** The cell format of a number with one decimal place; the one with n places is this plus n - 1 (cell formats 3 to 12). */
    private const val DECIMAL_STYLE_BASE = 3

    /** The cell format of a grouped number with no decimals; with n places it is this plus n (cell formats 13 to 23). */
    private const val GROUPED_STYLE_BASE = 3 + Cell.Number.MAX_DECIMALS

    /** The first custom format of a grouped number, `#,##0`; with n places it is this plus n (formats 175 to 185). */
    private const val GROUPED_FORMAT_BASE = 165 + Cell.Number.MAX_DECIMALS

    /**
     * The date format: custom format 164, `yyyy-mm-dd` (the hyphen escaped as the format grammar wants it). Then 165 to 174: `0.0` to
     * `0.0000000000`, a number with one to ten decimal places.
     */
    private val NUMBER_FORMATS = "<numFmts count=\"${2 + 2 * Cell.Number.MAX_DECIMALS}\">" +
        "<numFmt numFmtId=\"164\" formatCode=\"yyyy\\-mm\\-dd\"/>" +
        (1..Cell.Number.MAX_DECIMALS).joinToString("") { n -> "<numFmt numFmtId=\"${164 + n}\" formatCode=\"0.${"0".repeat(n)}\"/>" } +
        (0..Cell.Number.MAX_DECIMALS).joinToString("") { n ->
            val places = if (n == 0) "" else "." + "0".repeat(n)
            "<numFmt numFmtId=\"${GROUPED_FORMAT_BASE + n}\" formatCode=\"#,##0$places\"/>"
        } +
        "</numFmts>"
    private val CELL_XFS = "<cellXfs count=\"${4 + 2 * Cell.Number.MAX_DECIMALS}\">" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
        "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/>" +
        "<xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>" +
        (1..Cell.Number.MAX_DECIMALS).joinToString("") { n ->
            "<xf numFmtId=\"${164 + n}\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>"
        } +
        (0..Cell.Number.MAX_DECIMALS).joinToString("") { n ->
            "<xf numFmtId=\"${GROUPED_FORMAT_BASE + n}\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>"
        } + "</cellXfs>"
    private const val CELL_STYLES = "<cellStyles count=\"1\">" +
        "<cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>"
    private val STYLES = XML_HEAD + "<styleSheet xmlns=\"$NS_MAIN\">" +
        NUMBER_FORMATS + FONTS + FILLS + BORDERS + STYLE_XFS + CELL_XFS + CELL_STYLES + "</styleSheet>"
}
