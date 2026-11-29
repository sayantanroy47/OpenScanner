// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.core.model.replaceEach
import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock

/**
 * A Markdown note with YAML frontmatter, for Obsidian (M5 5.3, FR-CNV-009).
 *
 * The frontmatter holds the title, the date the document was made, its source, its language and its tags, which Obsidian reads as note
 * properties. The body keeps the headings, the paragraphs with their bold runs, the lists nested by level, the tables as pipe tables, and
 * the figures as image links to pictures written beside the note. Each page starts with an HTML comment so the page breaks are kept
 * without showing.
 *
 * The pictures are written next to the note under names that begin with [slug], so two exports into one folder never share a file.
 */
object MarkdownWriter {
    /** The note's text, linking its pictures by the names [pictureFiles] gives for the same [slug]. */
    fun write(document: OfficeDocument, slug: String = OfficeText.slug(document.title)): String {
        val out = StringBuilder()
        out.append("---\n")
        out.append("title: ").append(yamlString(document.title)).append('\n')
        out.append("date: ").append(document.created.substringBefore('T')).append('\n')
        out.append("source: ").append(yamlString(document.source)).append('\n')
        if (document.language != OfficeDocument.UNDETERMINED_LANGUAGE) {
            out.append("language: ").append(yamlString(document.language)).append('\n')
        }
        if (document.tags.isEmpty()) {
            out.append("tags: []\n")
        } else {
            out.append("tags:\n")
            document.tags.forEach { out.append("  - ").append(yamlString(it)).append('\n') }
        }
        out.append("---\n\n")
        document.pages.forEach { page ->
            out.append("<!-- page ").append(page.index + 1).append(" -->\n\n")
            val blocks = page.contentBlocks
            for ((position, indexed) in blocks.withIndex()) {
                val (blockIndex, block) = indexed
                when (block.kind) {
                    BlockKind.HEADING -> {
                        val level = OfficeText.headingLevel(block.level)
                        out.append("#".repeat(level)).append(' ').append(inline(block)).append("\n\n")
                    }

                    BlockKind.PARAGRAPH -> {
                        out.append(paragraph(inline(block))).append("\n\n")
                    }

                    BlockKind.LIST_ITEM -> {
                        val level = OfficeText.listLevel(block.level)
                        val marker = if (OfficeText.isOrdered(block)) "1." else "-"
                        // Four spaces a level: a nested item must sit inside its parent's text, and "1. " puts that text three columns in.
                        out.append("    ".repeat(level)).append(marker).append(' ').append(inline(block)).append('\n')
                    }

                    BlockKind.TABLE -> {
                        // A list ends where a table begins, so the table starts on its own line.
                        out.append('\n').append(table(block.rows)).append('\n')
                    }

                    BlockKind.FIGURE -> {
                        val picture = page.pictures[blockIndex]
                        if (picture != null) {
                            val name = OfficeText.pictureName(page.index + 1, blockIndex + 1, slug, picture.extension)
                            val alt = OfficeText.plainText(block).ifEmpty { "Figure" }
                            out.append("![").append(escapeText(alt)).append("](").append(linkTarget(name)).append(")\n\n")
                        } else if (block.lines.isNotEmpty()) {
                            out.append(paragraph(inline(block))).append("\n\n")
                        }
                    }

                    BlockKind.HEADER, BlockKind.FOOTER -> {
                        Unit
                    }
                }
                // A list item is followed by the next block with a blank line, so the list ends cleanly.
                if (block.kind == BlockKind.LIST_ITEM) {
                    val next = blocks.getOrNull(position + 1)?.second
                    if (next == null || next.kind != BlockKind.LIST_ITEM) out.append('\n')
                }
            }
        }
        return out.toString().trimEnd() + "\n"
    }

    /** The picture files a note links, with the names it links them by. */
    fun pictureFiles(document: OfficeDocument, slug: String = OfficeText.slug(document.title)): List<OfficeFile> {
        val files = ArrayList<OfficeFile>()
        document.pages.forEach { page ->
            for ((blockIndex, _) in page.contentBlocks) {
                val picture = page.pictures[blockIndex] ?: continue
                files += OfficeFile(
                    name = OfficeText.pictureName(page.index + 1, blockIndex + 1, slug, picture.extension),
                    mimeType = picture.mimeType,
                    bytes = picture.png,
                )
            }
        }
        return files
    }

    /** A block's text with its bold runs in Markdown emphasis. */
    private fun inline(block: LayoutBlock): String =
        OfficeText.runs(block).joinToString("") { run ->
            val text = escapeText(run.text)
            if (run.bold && run.text.isNotBlank()) "**${text.trim()}**" + (if (run.text.endsWith(" ")) " " else "") else text
        }.trim()

    /**
     * A paragraph line Markdown would read as something else stays text: a heading, quote or bullet start is escaped, and so is a number
     * with a dot or bracket after it ("2019. A year" would otherwise open a numbered list).
     */
    private fun paragraph(text: String): String {
        val first = text.firstOrNull()
        val escaped = if (first != null && (first == '#' || first == '>' || first == '+' || first == '-')) "\\$text" else text
        return ORDERED_START.replaceEach(escaped) { match -> match.groupValues[1] + "\\" + match.groupValues[2] }
    }

    /** A number of up to nine digits, then a dot or a bracket, then a space or the end of the line: the start of an ordered list item. */
    private val ORDERED_START = Regex("""^(\d{1,9})([.)])(?=\s|$)""")

    private fun table(rows: List<List<String>>): String {
        if (rows.isEmpty()) return ""
        val columns = rows.maxOf { it.size }.coerceAtLeast(1)
        val out = StringBuilder()
        rows.forEachIndexed { r, row ->
            out.append('|')
            for (c in 0 until columns) {
                out.append(' ').append(cell(row.getOrElse(c) { "" })).append(" |")
            }
            out.append('\n')
            if (r == 0) {
                out.append('|')
                repeat(columns) { out.append(" --- |") }
                out.append('\n')
            }
        }
        return out.toString()
    }

    private fun cell(value: String): String = escapeText(OfficeText.singleLine(value)).replace("|", "\\|")

    /** Markdown punctuation in running text, escaped with a backslash. */
    private fun escapeText(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            if (c in ESCAPED) out.append('\\')
            out.append(c)
        }
        return out.toString()
    }

    private val ESCAPED = setOf('\\', '`', '*', '_', '[', ']', '<', '>')

    private fun linkTarget(name: String): String = name.replace(" ", "%20")

    /** A YAML double-quoted string: backslashes and quotes escaped, and line breaks turned into spaces. */
    internal fun yamlString(value: String): String {
        // Line breaks, tabs and every other control character become spaces: YAML double-quoted strings hold no control character.
        val flat = value.replace(Regex("[\\x00-\\x1F\\x7F]+"), " ")
        val escaped = flat.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
