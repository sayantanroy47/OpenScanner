// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

/**
 * Comma-separated values as RFC 4180 describes them (M1 1.22-03).
 *
 * The rules, because a spreadsheet is picky about exactly these: records end with CRLF; a field that holds a comma, a double
 * quote, a CR or an LF is wrapped in double quotes, and a double quote inside is written twice; every record has as many fields
 * as the widest one. A UTF-8 byte order mark is optional and off by default - Excel on Windows needs it to read accents as
 * UTF-8, almost everything else wants it absent - so the caller says.
 *
 * A value a spreadsheet would run as a formula is written with a leading apostrophe, which is how a spreadsheet itself
 * stores text typed after one, so it opens as text and does not compute.
 */
object CsvWriter {
    /** UTF-8 byte order mark, as bytes. */
    val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /** The CSV text of [rows]. Ragged rows are padded with empty fields to the widest. */
    fun text(rows: List<List<String>>): String {
        val width = rows.maxOfOrNull { it.size } ?: 0
        val out = StringBuilder()
        for (row in rows) {
            for (column in 0 until width) {
                if (column > 0) out.append(',')
                out.append(field(row.getOrElse(column) { "" }))
            }
            out.append("\r\n")
        }
        return out.toString()
    }

    /** The CSV file's bytes: UTF-8, with a byte order mark when [bom]. */
    fun bytes(rows: List<List<String>>, bom: Boolean = false): ByteArray {
        val body = text(rows).toByteArray(Charsets.UTF_8)
        return if (bom) BOM + body else body
    }

    private fun field(value: String): String {
        val safe = if (startsAsFormula(value)) "'$value" else value
        val needsQuotes = safe.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
        return if (needsQuotes) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    /**
     * Whether a spreadsheet would read [value] as a formula: it starts with a character that opens one. A signed number is still a
     * number (a receipt's negative amount), so it is not one.
     */
    private fun startsAsFormula(value: String): Boolean =
        value.isNotEmpty() && value[0] in FORMULA_STARTS && value.toDoubleOrNull() == null

    /** The characters a spreadsheet reads as the start of a formula: `=`, `+`, `-`, `@` and a tab. */
    private const val FORMULA_STARTS = "=+-@\t"
}

/** Reads CSV back; for tests and for anything that wants its own export as rows (it accepts what [CsvWriter] writes). */
object CsvReader {
    fun parse(text: String): List<List<String>> {
        val body = text.removePrefix("﻿")
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0
        var pending = false
        while (index < body.length) {
            val c = body[index]
            when {
                quoted -> {
                    if (c == '"' && index + 1 < body.length && body[index + 1] == '"') {
                        field.append('"')
                        index++
                    } else if (c == '"') {
                        quoted = false
                    } else {
                        field.append(c)
                    }
                }

                c == '"' -> {
                    quoted = true
                    pending = true
                }

                c == ',' -> {
                    row.add(field.toString())
                    field.setLength(0)
                    pending = true
                }

                c == '\r' || c == '\n' -> {
                    if (c == '\r' && index + 1 < body.length && body[index + 1] == '\n') index++
                    row.add(field.toString())
                    field.setLength(0)
                    rows.add(row)
                    row = ArrayList()
                    pending = false
                }

                else -> {
                    field.append(c)
                    pending = true
                }
            }
            index++
        }
        if (pending || field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows
    }
}
