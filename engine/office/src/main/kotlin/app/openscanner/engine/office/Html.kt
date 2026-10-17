// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import java.util.Base64

/** How a page's pictures are linked: inside the page as data URIs, or as files written beside it. */
enum class PictureLink {
    DATA_URI,
    SIDE_FILES,
}

/**
 * An HTML page from a layout (M5 5.3, FR-CNV-009): semantic markup, with headings as `h1` to `h3`, text in `p`, lists as `ul` and `ol`
 * nested by the levels the analyser found, tables as `table`, and figures as `figure` with an `img`.
 *
 * Each page of the document is a `section`, so a reader can find a page; a page with two columns is laid out in two columns with
 * CSS, so the reading order and the look both match the source. Headers and footers are not written.
 *
 * The markup helpers below are shared with the EPUB writer, which writes the same blocks as XHTML.
 */
object HtmlWriter {
    /** The markup of a document, with its pictures linked as [pictures] says. */
    fun write(document: OfficeDocument, pictures: PictureLink = PictureLink.DATA_URI): String {
        val out = StringBuilder()
        out.append("<!DOCTYPE html>\n")
        val lang = if (document.language != OfficeDocument.UNDETERMINED_LANGUAGE) " lang=\"${Xml.text(document.language)}\"" else ""
        out.append("<html$lang>\n<head>\n<meta charset=\"utf-8\">\n")
        out.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        out.append("<meta name=\"generator\" content=\"OpenScanner\">\n")
        out.append("<title>").append(Xml.text(document.title)).append("</title>\n")
        out.append("<style>").append(STYLE).append("</style>\n")
        out.append("</head>\n<body>\n<main>\n")
        document.pages.forEach { page ->
            val columns = page.layout.columns.coerceIn(1, MAX_COLUMNS)
            val style = if (columns > 1) " style=\"column-count: $columns\"" else ""
            out.append("<section class=\"page\" data-page=\"").append(page.index + 1).append("\"").append(style).append(">\n")
            renderPage(page, pictures, out)
            out.append("</section>\n")
        }
        out.append("</main>\n</body>\n</html>\n")
        return out.toString()
    }

    /**
     * The picture files a [PictureLink.SIDE_FILES] page points to, named as the page names them. The files go in the same folder as
     * the page.
     */
    fun sideFiles(document: OfficeDocument): List<OfficeFile> {
        val files = ArrayList<OfficeFile>()
        document.pages.forEach { page ->
            for ((blockIndex, _) in page.contentBlocks) {
                val picture = page.pictures[blockIndex] ?: continue
                files += OfficeFile(
                    name = OfficeText.pictureName(page.index + 1, blockIndex + 1),
                    mimeType = "image/png",
                    bytes = picture.png,
                )
            }
        }
        return files
    }

    private fun renderPage(page: OfficePage, pictures: PictureLink, out: StringBuilder) {
        val blocks = page.contentBlocks
        var index = 0
        while (index < blocks.size) {
            val (blockIndex, block) = blocks[index]
            when (block.kind) {
                BlockKind.HEADING -> {
                    val level = OfficeText.headingLevel(block.level)
                    out.append("<h$level>").append(inline(block)).append("</h$level>\n")
                    index++
                }

                BlockKind.PARAGRAPH -> {
                    out.append("<p>").append(inline(block)).append("</p>\n")
                    index++
                }

                BlockKind.LIST_ITEM -> {
                    var end = index
                    while (end < blocks.size && blocks[end].second.kind == BlockKind.LIST_ITEM) end++
                    renderList(blocks.subList(index, end).map { it.second }, out)
                    index = end
                }

                BlockKind.TABLE -> {
                    renderTable(block.rows, out)
                    index++
                }

                BlockKind.FIGURE -> {
                    val picture = page.pictures[blockIndex]
                    if (picture != null) {
                        val src = when (pictures) {
                            PictureLink.DATA_URI -> "data:image/png;base64," + Base64.getEncoder().encodeToString(picture.png)
                            PictureLink.SIDE_FILES -> OfficeText.pictureName(page.index + 1, blockIndex + 1)
                        }
                        val alt = OfficeText.plainText(block).ifEmpty { "Figure" }
                        out.append("<figure><img src=\"").append(Xml.text(src)).append("\" alt=\"")
                            .append(Xml.text(alt)).append("\"></figure>\n")
                    } else if (block.lines.isNotEmpty()) {
                        // No picture was made, so the words that sat on the figure are kept as a paragraph.
                        out.append("<p>").append(inline(block)).append("</p>\n")
                    }
                    index++
                }

                BlockKind.HEADER, BlockKind.FOOTER -> index++
            }
        }
    }

    /** A block's text as inline markup: bold runs become `strong`. */
    internal fun inline(block: LayoutBlock): String = OfficeText.runs(block).joinToString("") { run ->
        val text = Xml.text(run.text)
        if (run.bold && run.text.isNotBlank()) "<strong>$text</strong>" else text
    }

    /** Consecutive list items as nested lists, by their levels and markers. */
    internal fun renderList(items: List<LayoutBlock>, out: StringBuilder) {
        nestItems(
            items = items,
            level = { OfficeText.listLevel(it.level) },
            ordered = { OfficeText.isOrdered(it) },
            content = { inline(it) },
            out = out,
        )
    }

    /**
     * Items with a depth as nested `ol` or `ul` lists. An item's list opens inside the item before it when the item is deeper, and
     * closes when the next item is shallower; an item of the other kind at the same depth starts a new list. [content] is the item's
     * markup, which is written inside its `li` without a closing tag, so a nested list can follow it.
     */
    internal fun <T> nestItems(
        items: List<T>,
        level: (T) -> Int,
        ordered: (T) -> Boolean,
        content: (T) -> String,
        out: StringBuilder,
    ) {
        class OpenList(val tag: String, val level: Int)

        val stack = ArrayList<OpenList>()
        fun open(tag: String, level: Int) {
            out.append("<").append(tag).append(">")
            stack += OpenList(tag, level)
        }
        for (item in items) {
            val depth = level(item)
            val tag = if (ordered(item)) "ol" else "ul"
            if (stack.isEmpty()) {
                open(tag, depth)
            } else {
                // A shallower item closes every deeper list above it, and the bottom list may close too when the first item was the deepest.
                while (stack.isNotEmpty() && stack.last().level > depth) {
                    out.append("</li></").append(stack.last().tag).append(">")
                    stack.removeAt(stack.lastIndex)
                }
                if (stack.isNotEmpty() && stack.last().level == depth) {
                    if (stack.last().tag != tag) {
                        out.append("</li></").append(stack.last().tag).append(">")
                        stack.removeAt(stack.lastIndex)
                        open(tag, depth)
                    } else {
                        out.append("</li>")
                    }
                } else {
                    open(tag, depth)
                }
            }
            out.append("<li>").append(content(item))
        }
        while (stack.isNotEmpty()) {
            out.append("</li></").append(stack.last().tag).append(">")
            stack.removeAt(stack.lastIndex)
        }
        out.append("\n")
    }

    /** A table's rows as a `table` with one `td` a cell; a short row is padded with empty cells. */
    internal fun renderTable(rows: List<List<String>>, out: StringBuilder) {
        if (rows.isEmpty()) return
        val columns = rows.maxOf { it.size }.coerceAtLeast(1)
        out.append("<table>\n<tbody>\n")
        for (row in rows) {
            out.append("<tr>")
            for (column in 0 until columns) {
                out.append("<td>").append(Xml.text(OfficeText.singleLine(row.getOrElse(column) { "" }))).append("</td>")
            }
            out.append("</tr>\n")
        }
        out.append("</tbody>\n</table>\n")
    }

    private const val MAX_COLUMNS = 4

    private const val STYLE = "body{font-family:system-ui,sans-serif;line-height:1.5;margin:0;padding:1rem;color:#1f2a36;" +
        "background:#fff}main{max-width:48rem;margin:0 auto}" +
        ".page{margin-bottom:2rem;padding-bottom:1rem;border-bottom:1px solid #d9d4c7}" +
        "img{max-width:100%;height:auto}figure{margin:1rem 0}" +
        "table{border-collapse:collapse;margin:1rem 0;width:100%}td{border:1px solid #9aa3ad;padding:.25rem .5rem;vertical-align:top}"
}
