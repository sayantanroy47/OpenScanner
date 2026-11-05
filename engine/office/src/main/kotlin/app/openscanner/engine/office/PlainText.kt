// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind

/**
 * A document as plain text (A5-019): the body in reading order, with headers and footers left out. Each block (a paragraph, a heading, a
 * list item, a figure's text) is one paragraph, and paragraphs are separated by a blank line, the pages too, since plain text has no page
 * break. A table is one line a row, its cells separated by a tab. Pictures are not written, only the text on them.
 *
 * Pure, like the other writers: the same document gives the same text.
 */
object PlainTextWriter {
    fun write(document: OfficeDocument): String {
        val paragraphs = ArrayList<String>()
        for (page in document.pages) {
            for ((_, block) in page.contentBlocks) {
                val text = if (block.kind == BlockKind.TABLE) {
                    block.rows.joinToString("\n") { row -> row.joinToString("\t") { it.trim() } }
                } else {
                    OfficeText.plainText(block)
                }
                if (text.isNotBlank()) paragraphs += text.trim()
            }
        }
        return if (paragraphs.isEmpty()) "" else paragraphs.joinToString("\n\n") + "\n"
    }
}
