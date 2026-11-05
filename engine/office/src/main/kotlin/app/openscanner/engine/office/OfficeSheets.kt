// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind

/**
 * The sheets of a spreadsheet made from a document (A5-019): one sheet per table the layout found, its cells read as numbers where they
 * are plain numbers (see [Cell.infer]), and one "Text" sheet for the rest of the body, one line of text a row, in reading order.
 *
 * A document with no table has a single "Text" sheet, so every document gives a workbook that opens. Headers and footers are left out, as
 * every other writer leaves them out. A table's cells keep the rows the layout read; a short row is not padded.
 */
internal object OfficeSheets {
    /** The name of the sheet that holds the body text that is not in a table. */
    const val TEXT_SHEET = "Text"

    fun of(document: OfficeDocument): List<Sheet> {
        val tables = ArrayList<Sheet>()
        val text = ArrayList<List<Cell>>()
        for (page in document.pages) {
            var tablesOnPage = 0
            for ((_, block) in page.contentBlocks) {
                if (block.kind == BlockKind.TABLE) {
                    val rows = block.rows.filter { row -> row.any { it.isNotBlank() } }.map { row -> row.map { Cell.infer(it) } }
                    if (rows.isEmpty()) continue
                    tablesOnPage++
                    tables += Sheet("Page ${page.index + 1} table $tablesOnPage", rows)
                } else {
                    val line = OfficeText.plainText(block)
                    if (line.isNotEmpty()) text += listOf(Cell.Text(line))
                }
            }
        }
        if (text.isEmpty() && tables.isNotEmpty()) return tables
        return tables + Sheet(TEXT_SHEET, text.ifEmpty { listOf(listOf(Cell.Text(""))) })
    }
}
