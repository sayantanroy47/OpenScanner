// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * The one rule every CSV the app writes follows against spreadsheet formulas (A11b-027, A11c-022, A5-020; OWASP "CSV injection").
 *
 * A title or a field can come from recognised text, and a cell that starts with `=`, `+`, `-` or `@` (or a tab or a carriage return)
 * is run as a formula by Excel, LibreOffice and Google Sheets. Such a cell is written with a leading apostrophe, which every one of
 * them reads as "this is text". A plain number is left alone, so a negative amount in a money export stays a number a spreadsheet can
 * add up. This only neutralises; quoting a cell that holds a comma, a quote or a line break stays the writer's job.
 */
object CsvCell {
    /** [cell], with an apostrophe in front when a spreadsheet would read it as a formula. */
    fun safe(cell: String): String {
        if (cell.isEmpty() || cell[0] !in FORMULA_STARTS) return cell
        if (PLAIN_NUMBER.matches(cell)) return cell
        return "'$cell"
    }

    private val FORMULA_STARTS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    /** A signed number, with an optional decimal part, thousands groups and exponent: `-12.50`, `+3`, `-1,234.56`, `-1.5e3`. */
    private val PLAIN_NUMBER = Regex("""[+-]?(\d+([.,]\d+)*|[.,]\d+)([eE][+-]?\d+)?""")
}
