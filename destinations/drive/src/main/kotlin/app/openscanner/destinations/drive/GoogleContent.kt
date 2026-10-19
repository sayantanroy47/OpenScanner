// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.engine.office.CsvWriter
import java.security.MessageDigest

/**
 * The HTML a Google Doc is made from (FR-SND-014): the document's title, then each page with a heading and its text.
 *
 * The text is the one the OCR pipeline recorded, in reading order: a blank line starts a new paragraph, and a line break
 * inside a paragraph is kept as a `<br>`. Every piece of text is escaped, so a receipt's "Tom & Jerry <3" stays as written.
 */
internal object GoogleDocBody {
    private const val PARAGRAPH_BREAK = "\n\n"

    /**
     * The document as HTML. [pages] are (page number, text) pairs; a page with no text is left out by the caller, so its
     * heading is not written either. [pageHeading] turns a page number into its heading in the person's language.
     */
    fun html(title: String, pages: List<Pair<Int, String>>, pageHeading: (Int) -> String): String {
        val out = StringBuilder()
        out.append("<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"utf-8\">\n<title>")
        out.append(escape(title))
        out.append("</title>\n</head>\n<body>\n")
        out.append("<h1>").append(escape(title)).append("</h1>\n")
        for ((number, text) in pages) {
            out.append("<h2>").append(escape(pageHeading(number))).append("</h2>\n")
            text.split(PARAGRAPH_BREAK)
                .map { paragraph -> paragraph.lines().map(String::trim).filter(String::isNotEmpty) }
                .filter { lines -> lines.isNotEmpty() }
                .forEach { lines ->
                    out.append("<p>").append(lines.joinToString("<br>") { escape(it) }).append("</p>\n")
                }
        }
        out.append("</body>\n</html>\n")
        return out.toString()
    }

    /** The five characters that mean something in HTML, and nothing else: text in an element, or in a quoted attribute. */
    fun escape(text: String): String {
        val out = StringBuilder(text.length)
        for (character in text) {
            when (character) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(character)
            }
        }
        return out.toString()
    }
}

/**
 * The CSV a Google Sheet is made from (FR-SND-014).
 *
 * A Sheet is one spreadsheet and a CSV is one table, so every table of the document goes into the one sheet, one after
 * another, with a blank row between them: a receipt's items and its totals, or a statement that runs over two pages, are
 * all there. Each table keeps its own rows and columns; the sheet is as wide as the widest table.
 */
internal object GoogleSheetBody {
    /** The tables as RFC 4180 CSV, the way [CsvWriter] writes them (CRLF records, quoted where a field needs it). */
    fun csv(tables: List<List<List<String>>>): String {
        val rows = mutableListOf<List<String>>()
        tables.forEachIndexed { index, grid ->
            if (index > 0) rows.add(emptyList())
            rows.addAll(grid)
        }
        return CsvWriter.text(rows)
    }
}

/** The SHA-256 of [bytes] as lower-case hex: the `os_hash` a generated body is recognised by (NFR-REL-003). */
internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
